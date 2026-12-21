import { afterEach, beforeEach, describe, expect, it } from 'vitest';
import { act, cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { http, HttpResponse } from 'msw';
import { message } from 'antd';
import { server } from '@/test/mocks/server';
import { i18n } from '@/shared/i18n';
import { ImChannelSettingsCard } from './ImChannelSettingsCard';
import { DEFAULT_BRANDING, type ImBotConfig, type ImChannelConfiguration } from './brandingApi';

function ok<T>(data: T) {
  return HttpResponse.json({ success: true, code: '0', message: '', traceId: null, data });
}

function bot(overrides: Partial<ImBotConfig> = {}): ImBotConfig {
  return {
    purpose: 'NOTIFY',
    configId: 10,
    configured: true,
    enabled: false,
    appKey: 'cli_notify',
    robotCode: null,
    baseUrl: null,
    secretConfigured: true,
    verificationTokenConfigured: true,
    encryptKeyConfigured: false,
    ready: false,
    connectionStatus: 'NOT_APPLICABLE',
    version: 2,
    routeVersion: 1,
    ...overrides,
  };
}

function configuration(overrides: Partial<ImChannelConfiguration> = {}): ImChannelConfiguration {
  return {
    provider: 'FEISHU',
    selected: true,
    robotMode: 'SPLIT',
    subscriptionMode: 'HTTP',
    version: 4,
    savedGroupConfigured: true,
    legacyConflict: false,
    fixedMode: false,
    unified: null,
    notify: bot({ purpose: 'NOTIFY', configId: 10 }),
    group: bot({ purpose: 'GROUP_CHAT', configId: 20, appKey: 'cli_group' }),
    ...overrides,
  };
}

function wecomConfig(overrides: Partial<ImBotConfig> = {}, subscriptionMode = 'LONG_CONNECTION') {
  return configuration({
    provider: 'WECOM', robotMode: 'COMBINED', fixedMode: true, subscriptionMode,
    savedGroupConfigured: false, group: null, notify: null,
    unified: bot({
      purpose: 'UNIFIED', appKey: null, enabled: true, secretConfigured: false,
      verificationTokenConfigured: false, connectionStatus: 'FAILED', ...overrides,
    }),
  });
}

function renderCard(config: ImChannelConfiguration, provider = 'FEISHU') {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  return render(
    <QueryClientProvider client={client}>
      <ImChannelSettingsCard provider={provider} config={config}
        branding={{ ...DEFAULT_BRANDING, domain: 'https://bot.example.org/' }} />
    </QueryClientProvider>,
  );
}

async function fillCombined(appKey: string, secret: string, token: string) {
  await userEvent.type(screen.getByLabelText('群聊 App ID'), appKey);
  if (secret) {
    await userEvent.type(screen.getByLabelText('群聊 AppSecret'), secret);
  }
  if (token) {
    await userEvent.type(screen.getByLabelText('群聊 Verification Token'), token);
  }
  await userEvent.click(screen.getByRole('switch', { name: /启用统一机器人/ }));
}

beforeEach(async () => {
  await i18n.changeLanguage('zh-CN');
});

afterEach(() => {
  cleanup();
  message.destroy();
});

describe('ImChannelSettingsCard', () => {
  it('renders the unified bot with one channel-level save button', () => {
    renderCard(configuration({
      robotMode: 'COMBINED',
      unified: bot({ purpose: 'UNIFIED', configId: 20, appKey: 'cli_one' }),
    }));

    expect(screen.getByText('统一机器人')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: '保存渠道配置' })).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: '保存通知机器人' })).not.toBeInTheDocument();
    expect(screen.getByText('飞书事件订阅方式（渠道整体）')).toBeInTheDocument();
  });

  it('starts a blank disabled unified draft and restores the split draft when switching back', async () => {
    renderCard(configuration());

    await userEvent.click(screen.getByText('合一 · 同一个机器人'));
    const unifiedAppId = screen.getByLabelText('群聊 App ID');
    expect(unifiedAppId).toHaveValue('');
    expect(screen.getByRole('switch', { name: /启用统一机器人/ })).not.toBeChecked();

    await userEvent.click(screen.getByText('拆分 · 不同机器人'));
    const appIds = screen.getAllByLabelText('群聊 App ID');
    expect(appIds.map((input) => (input as HTMLInputElement).value))
      .toEqual(['cli_notify', 'cli_group']);
  });

  it('hides callback inputs for the persistent connection but keeps the mode for both purposes', async () => {
    renderCard(configuration());

    expect(screen.getAllByLabelText('群聊 Verification Token')).toHaveLength(2);
    await userEvent.click(screen.getByText('使用长连接接收事件'));

    expect(screen.queryAllByLabelText('群聊 Verification Token')).toHaveLength(0);
    expect(screen.getByText('同时应用于通知和群聊。')).toBeInTheDocument();
  });

  it('sends both purposes atomically in split mode', async () => {
    let savedBody: Record<string, unknown> | null = null;
    server.use(
      http.post('/api/platform/im-channels/FEISHU/configuration/impact', () => ok({
        provider: 'FEISHU', robotMode: 'SPLIT', savedGroupConfigured: true, sameIdentity: true,
        identityChanged: false, groupBindingCount: 1, requireConfirmation: false,
        currentGroupAppKey: 'cli_group', currentGroupRobotCode: null,
        newGroupAppKey: 'cli_group', newGroupRobotCode: null,
      })),
      http.put('/api/platform/im-channels/FEISHU/configuration', async ({ request }) => {
        savedBody = (await request.json()) as Record<string, unknown>;
        return ok(configuration({ version: 5 }));
      }),
    );
    renderCard(configuration());

    const appIds = screen.getAllByLabelText('群聊 App ID');
    await userEvent.clear(appIds[0]);
    await userEvent.type(appIds[0], 'cli_notify_new');
    await userEvent.type(screen.getAllByLabelText('群聊 AppSecret')[0], 'notify-secret');
    await userEvent.click(screen.getByRole('button', { name: '保存渠道配置' }));

    await waitFor(() => expect(savedBody).not.toBeNull());
    expect(savedBody).toMatchObject({
      expectedVersion: 4,
      robotMode: 'SPLIT',
      subscriptionMode: 'HTTP',
      notify: { enabled: false, appKey: 'cli_notify_new', appSecret: 'notify-secret' },
      group: { enabled: false, appKey: 'cli_group' },
    });
  });

  it('requires a fresh secret on the first unified enable even for the same App ID', async () => {
    let saved = false;
    server.use(
      http.post('/api/platform/im-channels/FEISHU/configuration/impact', () => ok({
        provider: 'FEISHU', robotMode: 'COMBINED', savedGroupConfigured: true, sameIdentity: true,
        identityChanged: false, groupBindingCount: 0, requireConfirmation: false,
        currentGroupAppKey: 'cli_group', currentGroupRobotCode: null,
        newGroupAppKey: 'cli_group', newGroupRobotCode: null,
      })),
      http.put('/api/platform/im-channels/FEISHU/configuration', () => {
        saved = true;
        return ok(configuration({ robotMode: 'COMBINED' }));
      }),
    );
    renderCard(configuration());

    await userEvent.click(screen.getByText('合一 · 同一个机器人'));
    await userEvent.type(screen.getByLabelText('群聊 App ID'), 'cli_group');
    await userEvent.click(screen.getByRole('switch', { name: /启用统一机器人/ }));
    await userEvent.click(screen.getByRole('button', { name: '保存渠道配置' }));

    expect(await screen.findByText('请输入 AppSecret')).toBeInTheDocument();
    expect(saved).toBe(false);
  });

  it('asks for confirmation before saving a changed identity with bound groups', async () => {
    let savedBody: Record<string, unknown> | null = null;
    server.use(
      http.post('/api/platform/im-channels/FEISHU/configuration/impact', () => ok({
        provider: 'FEISHU', robotMode: 'COMBINED', savedGroupConfigured: true, sameIdentity: false,
        identityChanged: true, groupBindingCount: 2, requireConfirmation: true,
        currentGroupAppKey: 'cli_old', currentGroupRobotCode: null,
        newGroupAppKey: 'cli_new', newGroupRobotCode: null,
      })),
      http.put('/api/platform/im-channels/FEISHU/configuration', async ({ request }) => {
        savedBody = (await request.json()) as Record<string, unknown>;
        return ok(configuration({ robotMode: 'COMBINED', version: 5 }));
      }),
    );
    renderCard(configuration({
      robotMode: 'COMBINED',
      unified: bot({ purpose: 'UNIFIED', configId: 20, appKey: 'cli_old', enabled: true }),
    }));

    const appId = screen.getByLabelText('群聊 App ID');
    await userEvent.clear(appId);
    await userEvent.type(appId, 'cli_new');
    await userEvent.type(screen.getByLabelText('群聊 AppSecret'), 'new-secret');
    await userEvent.type(screen.getByLabelText('群聊 Verification Token'), 'new-token');
    await userEvent.click(screen.getByRole('button', { name: '保存渠道配置' }));

    const dialog = await screen.findByRole('dialog', { name: '确认保存机器人配置' });
    await userEvent.click(within(dialog).getByRole('button', { name: '确认保存' }));

    await waitFor(() => expect(savedBody).not.toBeNull());
    expect(savedBody).toMatchObject({
      impactConfirmed: true,
      unified: { appKey: 'cli_new', appSecret: 'new-secret', verificationToken: 'new-token' },
    });
  });

  it('keeps the draft and shows the version conflict', async () => {
    server.use(
      http.post('/api/platform/im-channels/FEISHU/configuration/impact', () => ok({
        provider: 'FEISHU', robotMode: 'COMBINED', savedGroupConfigured: false, sameIdentity: false,
        identityChanged: false, groupBindingCount: 0, requireConfirmation: false,
        currentGroupAppKey: null, currentGroupRobotCode: null,
        newGroupAppKey: 'cli_new', newGroupRobotCode: null,
      })),
      http.put('/api/platform/im-channels/FEISHU/configuration', () => HttpResponse.json({
        success: false, code: '10409', message: '渠道配置已被修改，请刷新后重试',
        traceId: null, data: null,
      }, { status: 409 })),
    );
    renderCard(configuration({ savedGroupConfigured: false, group: null }));

    await userEvent.click(screen.getByText('合一 · 同一个机器人'));
    await fillCombined('cli_new', 'secret', 'token');
    await userEvent.click(screen.getByRole('button', { name: '保存渠道配置' }));

    expect(await screen.findByText('渠道配置已被修改，请刷新后重试')).toBeInTheDocument();
    expect(screen.getByLabelText('群聊 App ID')).toHaveValue('cli_new');
  });

  it('shows the saved original group identity hint only from persisted configuration', () => {
    renderCard(configuration({
      robotMode: 'COMBINED',
      unified: bot({ purpose: 'UNIFIED', configId: 20, appKey: 'cli_group' }),
    }));

    expect(screen.getByText('填写原群聊机器人信息，可保留各空间已有绑定。')).toBeInTheDocument();
    expect(screen.getByText(/cli_group/)).toBeInTheDocument();
  });

  it('renders WeCom as a single fixed unified bot', () => {
    renderCard(configuration({
      provider: 'WECOM',
      robotMode: 'COMBINED',
      subscriptionMode: 'LONG_CONNECTION',
      fixedMode: true,
      unified: bot({ purpose: 'UNIFIED', configId: 30, appKey: 'bot_001', enabled: true }),
    }), 'WECOM');

    expect(screen.queryByText('机器人配置模式')).not.toBeInTheDocument();
    expect(screen.getByText('通知与群聊共用一个机器人。')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: '保存机器人' })).toBeInTheDocument();
  });

  it('defaults legacy WeCom to long connection and saves a first callback without a bot ID or secret', async () => {
    const user = userEvent.setup();
    const saved: unknown[] = [];
    server.use(http.put('/api/platform/im-channels/WECOM/configuration', async ({ request }) => {
      saved.push(await request.json());
      return ok(wecomConfig({ verificationTokenConfigured: true, encryptKeyConfigured: true }, 'HTTP'));
    }));
    renderCard(wecomConfig({}, ''), 'WECOM');
    expect(screen.getByText(/连接状态：连接失败/)).toBeInTheDocument();
    await user.type(screen.getByLabelText('群聊 AppSecret'), 'unsaved-secret');
    await user.click(screen.getByText('URL 回调'));
    expect(screen.queryByText(/连接状态：/)).not.toBeInTheDocument();
    expect(screen.queryByLabelText('群聊 AppSecret')).not.toBeInTheDocument();
    expect(screen.getByText(/不支持主动发送个人通知/)).toBeInTheDocument();
    const original = Object.getOwnPropertyDescriptor(navigator, 'clipboard');
    let copied = '';
    const clipboard = {
      async writeText(value: string) { copied = value; },
      async readText() { return copied; },
    };
    Object.defineProperty(navigator, 'clipboard', { configurable: true, value: clipboard });
    try {
      await user.click(screen.getByRole('button', { name: '复制回调地址' }));
      expect(await clipboard.readText()).toBe('https://bot.example.org/api/integrations/wecom/callback');
    } finally {
      if (original) Object.defineProperty(navigator, 'clipboard', original);
      else Reflect.deleteProperty(navigator, 'clipboard');
    }

    const save = screen.getByRole('button', { name: '保存机器人' });
    await user.click(save);
    expect(await screen.findByText('请输入 Token')).toBeInTheDocument();
    await user.type(screen.getByLabelText('Token'), 'callback-token');
    await user.type(screen.getByLabelText('EncodingAESKey'), 'short');
    await user.click(save);
    expect(await screen.findByText(/EncodingAESKey 必须为 43/)).toBeInTheDocument();
    expect(saved).toHaveLength(0);
    await user.clear(screen.getByLabelText('EncodingAESKey'));
    await user.type(screen.getByLabelText('EncodingAESKey'), 'a'.repeat(43));
    await user.click(screen.getByText('长连接'));
    expect(screen.getByLabelText('群聊 AppSecret')).toHaveValue('unsaved-secret');
    await user.click(screen.getByText('URL 回调'));
    await user.click(save);
    await waitFor(() => expect(saved).toEqual([{
      expectedVersion: 4, robotMode: 'COMBINED', subscriptionMode: 'HTTP', impactConfirmed: false,
      unified: { enabled: true, verificationToken: 'callback-token', encryptKey: 'a'.repeat(43) },
    }]));
    await waitFor(() => expect(screen.getByLabelText('Token')).toHaveValue(''));
    expect(screen.getByLabelText('EncodingAESKey')).toHaveValue('');
  });

  it('keeps existing WeCom credentials per mode and omits callback drafts when saving a long connection', async () => {
    const config = wecomConfig({
      appKey: 'bot_001', secretConfigured: true, verificationTokenConfigured: true, encryptKeyConfigured: true,
    }, 'HTTP');
    const saved: unknown[] = [];
    server.use(http.put('/api/platform/im-channels/WECOM/configuration', async ({ request }) => {
      saved.push(await request.json());
      return ok(config);
    }));
    renderCard(config, 'WECOM');
    expect(screen.getByLabelText('Token')).toHaveAttribute('placeholder', '留空表示不修改');
    expect(screen.getByLabelText('EncodingAESKey')).toHaveAttribute('placeholder', '留空表示不修改');
    await userEvent.clear(screen.getByLabelText('机器人 Bot ID'));
    await userEvent.click(screen.getByRole('button', { name: '保存机器人' }));
    await waitFor(() => expect(saved[0]).toMatchObject({ subscriptionMode: 'HTTP' }));
    expect(saved[0]).toHaveProperty('unified', { enabled: true });
    await waitFor(() => expect(screen.getByLabelText('机器人 Bot ID')).toHaveValue('bot_001'));
    await userEvent.type(screen.getByLabelText('Token'), 'discard');
    await act(async () => { await i18n.changeLanguage('en-US'); });
    expect(screen.getByText('URL callback')).toBeInTheDocument();
    await userEvent.click(screen.getByText('Long connection'));
    await userEvent.click(screen.getByRole('button', { name: 'Save bot' }));
    await waitFor(() => expect(saved[1]).toHaveProperty('subscriptionMode', 'LONG_CONNECTION'));
    expect(saved[1]).toHaveProperty('unified', { enabled: true, appKey: 'bot_001' });
  });

  it('requires fresh callback credentials and confirmation before changing the saved WeCom identity', async () => {
    const config = wecomConfig({
      appKey: 'bot_001', verificationTokenConfigured: true, encryptKeyConfigured: true,
    }, 'HTTP');
    const saved: unknown[] = [];
    server.use(http.put('/api/platform/im-channels/WECOM/configuration', async ({ request }) => {
      saved.push(await request.json());
      return ok(config);
    }));
    renderCard(config, 'WECOM');
    await userEvent.type(screen.getByLabelText('机器人 Bot ID'), '2');
    const save = screen.getByRole('button', { name: '保存机器人' });
    await userEvent.click(save);
    expect(await screen.findByText('请输入 Token')).toBeInTheDocument();
    await userEvent.type(screen.getByLabelText('Token'), 'new-token');
    await userEvent.click(save);
    expect(await screen.findByText(/EncodingAESKey 必须为 43/)).toBeInTheDocument();
    await userEvent.type(screen.getByLabelText('EncodingAESKey'), 'b'.repeat(43));
    await userEvent.click(save);
    const modal = await screen.findByRole('dialog', { name: '确认保存机器人配置' });
    expect(within(modal).getByText(/群聊绑定和个人身份/)).toBeInTheDocument();
    expect(saved).toHaveLength(0);
    await userEvent.click(within(modal).getByRole('button', { name: '确认保存' }));
    await waitFor(() => expect(saved[0]).toMatchObject({ impactConfirmed: true, unified: { appKey: 'bot_0012' } }));
  });

  it('translates the unified and split channel settings when switching locale', async () => {
    renderCard(configuration({
      robotMode: 'COMBINED',
      unified: bot({ purpose: 'UNIFIED', configId: 20, appKey: 'cli_one' }),
    }));

    try {
      await act(async () => { await i18n.changeLanguage('en-US'); });

      expect(await screen.findByText('Unified bot')).toBeInTheDocument();
      expect(screen.getByText('Bot configuration mode')).toBeInTheDocument();
      expect(screen.getByText('Feishu event subscription (whole channel)')).toBeInTheDocument();
      expect(screen.getByText('Applies to notifications and group conversations.')).toBeInTheDocument();
      expect(screen.getByRole('button', { name: 'Save channel configuration' })).toBeInTheDocument();
      expect(screen.getByText('Enter the original group bot details to retain existing workspace bindings.'))
        .toBeInTheDocument();
      expect(screen.getByText('App ID: cli_group')).toBeInTheDocument();

      await userEvent.click(screen.getByText('Split · Separate bots'));
      expect(screen.getByText('Notification bot')).toBeInTheDocument();
      expect(screen.getByText('Group conversation bot')).toBeInTheDocument();
      expect(screen.getAllByLabelText('Group-chat App ID')).toHaveLength(2);
    } finally {
      await act(async () => { await i18n.changeLanguage('zh-CN'); });
    }

    expect(await screen.findByText('通知机器人')).toBeInTheDocument();
    expect(screen.getByText('群聊机器人')).toBeInTheDocument();
  });

  it('does not show the saved group hint when only notifications are configured', () => {
    renderCard(configuration({
      robotMode: 'COMBINED',
      savedGroupConfigured: false,
      group: null,
      unified: bot({ purpose: 'UNIFIED', configId: 10, appKey: 'cli_notify' }),
    }));

    expect(screen.getByText('统一机器人')).toBeInTheDocument();
    expect(screen.queryByText('填写原群聊机器人信息，可保留各空间已有绑定。')).not.toBeInTheDocument();
    expect(screen.queryByText(/App ID：/)).not.toBeInTheDocument();
  });

  it('does not count an unsaved split group draft as a saved group configuration', async () => {
    renderCard(configuration({ savedGroupConfigured: false, group: null }));

    const appIds = screen.getAllByLabelText('群聊 App ID');
    expect(appIds).toHaveLength(2);
    await userEvent.type(appIds[1], 'cli_unsaved');

    await userEvent.click(screen.getByText('合一 · 同一个机器人'));
    expect(screen.getByLabelText('群聊 App ID')).toHaveValue('');
    expect(screen.queryByText('填写原群聊机器人信息，可保留各空间已有绑定。')).not.toBeInTheDocument();

    await userEvent.click(screen.getByText('拆分 · 不同机器人'));
    expect(screen.getAllByLabelText('群聊 App ID').map((input) => (input as HTMLInputElement).value))
      .toEqual(['cli_notify', 'cli_unsaved']);
  });

  it('keeps saved callback credentials when switching to the persistent connection and back', async () => {
    let savedBody: Record<string, unknown> | null = null;
    server.use(
      http.post('/api/platform/im-channels/FEISHU/configuration/impact', () => ok({
        provider: 'FEISHU', robotMode: 'COMBINED', savedGroupConfigured: true, sameIdentity: true,
        identityChanged: false, groupBindingCount: 0, requireConfirmation: false,
        currentGroupAppKey: 'cli_group', currentGroupRobotCode: null,
        newGroupAppKey: 'cli_group', newGroupRobotCode: null,
      })),
      http.put('/api/platform/im-channels/FEISHU/configuration', async ({ request }) => {
        savedBody = (await request.json()) as Record<string, unknown>;
        return ok(configuration({ robotMode: 'COMBINED', version: 5 }));
      }),
    );
    renderCard(configuration({
      robotMode: 'COMBINED',
      unified: bot({ purpose: 'UNIFIED', configId: 20, appKey: 'cli_one' }),
    }));

    expect(screen.getByLabelText('群聊 Verification Token')).toHaveAttribute('placeholder', '留空表示不修改');

    await userEvent.click(screen.getByText('使用长连接接收事件'));
    expect(screen.queryByLabelText('群聊 Verification Token')).not.toBeInTheDocument();
    expect(screen.getByLabelText('群聊 App ID')).toHaveValue('cli_one');

    await userEvent.click(screen.getByText('将事件发送至开发者服务器（HTTP 回调）'));
    const restoredToken = screen.getByLabelText('群聊 Verification Token');
    expect(restoredToken).toHaveAttribute('placeholder', '留空表示不修改');
    expect(restoredToken).toHaveValue('');
    expect(screen.getByLabelText('群聊 App ID')).toHaveValue('cli_one');

    await userEvent.click(screen.getByRole('switch', { name: /启用统一机器人/ }));
    await userEvent.click(screen.getByRole('button', { name: '保存渠道配置' }));

    await waitFor(() => expect(savedBody).not.toBeNull());
    expect(savedBody).toMatchObject({
      robotMode: 'COMBINED',
      subscriptionMode: 'HTTP',
      unified: { enabled: true, appKey: 'cli_one' },
    });
    expect(savedBody).not.toHaveProperty('unified.verificationToken');
    expect(screen.queryByText('请输入 Verification Token')).not.toBeInTheDocument();
  });

  it('requires a verification token when the HTTP unified bot is first enabled', async () => {
    let saved = false;
    server.use(
      http.put('/api/platform/im-channels/FEISHU/configuration', () => {
        saved = true;
        return ok(configuration({ robotMode: 'COMBINED' }));
      }),
    );
    renderCard(configuration({ savedGroupConfigured: false, group: null }));

    await userEvent.click(screen.getByText('合一 · 同一个机器人'));
    await userEvent.type(screen.getByLabelText('群聊 App ID'), 'cli_new');
    await userEvent.type(screen.getByLabelText('群聊 AppSecret'), 'secret');
    await userEvent.click(screen.getByRole('switch', { name: /启用统一机器人/ }));
    await userEvent.click(screen.getByRole('button', { name: '保存渠道配置' }));

    expect(await screen.findByText('请输入 Verification Token')).toBeInTheDocument();
    expect(saved).toBe(false);
  });

  it('renders a saved long-connection Feishu channel without callback inputs', () => {
    renderCard(configuration({ subscriptionMode: 'LONG_CONNECTION' }));

    expect(screen.queryAllByLabelText('群聊 Verification Token')).toHaveLength(0);
    expect(screen.getByText('同时应用于通知和群聊。')).toBeInTheDocument();
  });

  it('falls back to the notification bot when a WeCom configuration has no unified entry', () => {
    renderCard(configuration({
      provider: 'WECOM',
      robotMode: 'COMBINED',
      subscriptionMode: 'HTTP',
      fixedMode: true,
      savedGroupConfigured: false,
      group: null,
      unified: null,
      notify: bot({ purpose: 'NOTIFY', appKey: 'bot_legacy', enabled: true }),
    }), 'WECOM');

    expect(screen.getByLabelText('机器人 Bot ID')).toHaveValue('bot_legacy');
  });

  it('requires a bot id when enabling a long-connection WeCom bot without a saved one', async () => {
    renderCard(wecomConfig({ appKey: null, enabled: true, secretConfigured: true }, 'LONG_CONNECTION'), 'WECOM');

    await userEvent.click(screen.getByRole('button', { name: '保存机器人' }));

    expect(await screen.findByText('请输入机器人 Bot ID')).toBeInTheDocument();
  });

  it('keeps the saved bot id when the draft clears it but a secret is provided', async () => {
    const config = wecomConfig({ appKey: 'bot_001', secretConfigured: true }, 'LONG_CONNECTION');
    const saved: unknown[] = [];
    server.use(http.put('/api/platform/im-channels/WECOM/configuration', async ({ request }) => {
      saved.push(await request.json());
      return ok(config);
    }));
    renderCard(config, 'WECOM');
    await userEvent.clear(screen.getByLabelText('机器人 Bot ID'));
    await userEvent.type(screen.getByLabelText('群聊 AppSecret'), 'renewed-secret');
    await userEvent.click(screen.getByRole('button', { name: '保存机器人' }));

    await waitFor(() => expect(saved).toHaveLength(1));
    expect(saved[0]).toMatchObject({
      subscriptionMode: 'LONG_CONNECTION',
      unified: { enabled: true, appSecret: 'renewed-secret' },
    });
  });

  it('requires a fresh secret when a disabled WeCom bot identity changes', async () => {
    const config = wecomConfig({ appKey: 'bot_001', enabled: false, secretConfigured: true }, 'LONG_CONNECTION');
    renderCard(config, 'WECOM');
    await userEvent.type(screen.getByLabelText('机器人 Bot ID'), '2');
    await userEvent.click(screen.getByRole('button', { name: '保存机器人' }));

    expect(await screen.findByText('请输入 AppSecret')).toBeInTheDocument();
  });

  it('sends the explicit clear-encryption flag for a Feishu unified bot', async () => {
    let savedBody: Record<string, unknown> | null = null;
    server.use(
      http.post('/api/platform/im-channels/FEISHU/configuration/impact', () => ok({
        provider: 'FEISHU', robotMode: 'COMBINED', savedGroupConfigured: false, sameIdentity: true,
        identityChanged: false, groupBindingCount: 0, requireConfirmation: false,
        currentGroupAppKey: null, currentGroupRobotCode: null,
        newGroupAppKey: 'cli_one', newGroupRobotCode: null,
      })),
      http.put('/api/platform/im-channels/FEISHU/configuration', async ({ request }) => {
        savedBody = (await request.json()) as Record<string, unknown>;
        return ok(configuration({ robotMode: 'COMBINED', version: 5 }));
      }),
    );
    renderCard(configuration({
      robotMode: 'COMBINED',
      savedGroupConfigured: false,
      group: null,
      unified: bot({
        purpose: 'UNIFIED', appKey: 'cli_one', enabled: true,
        verificationTokenConfigured: true, encryptKeyConfigured: true,
      }),
    }));

    await userEvent.click(screen.getByRole('switch', { name: '清除 Encrypt Key（需同时关闭飞书端加密）' }));
    await userEvent.click(screen.getByRole('button', { name: '保存渠道配置' }));

    await waitFor(() => expect(savedBody).not.toBeNull());
    expect(savedBody).toMatchObject({
      subscriptionMode: 'HTTP',
      unified: { enabled: true, appKey: 'cli_one', clearEncryptKey: true },
    });
  });

  it('restores the saved notification bot when a WeCom save returns no unified entry', async () => {
    server.use(http.put('/api/platform/im-channels/WECOM/configuration', () => ok(configuration({
      provider: 'WECOM',
      robotMode: 'COMBINED',
      fixedMode: true,
      subscriptionMode: 'HTTP',
      savedGroupConfigured: false,
      group: null,
      unified: null,
      notify: bot({ purpose: 'NOTIFY', appKey: 'bot_from_notify', enabled: true }),
    }))));
    renderCard(wecomConfig({
      verificationTokenConfigured: true, encryptKeyConfigured: true,
    }, 'HTTP'), 'WECOM');

    await userEvent.click(screen.getByRole('button', { name: '保存机器人' }));

    await waitFor(() => expect(screen.getByLabelText('机器人 Bot ID')).toHaveValue('bot_from_notify'));
  });

  it('requires an AppKey when enabling a non-WeCom bot without a saved App ID', async () => {
    renderCard(configuration({
      robotMode: 'COMBINED',
      savedGroupConfigured: false,
      group: null,
      unified: bot({
        purpose: 'UNIFIED', appKey: null, enabled: true,
        secretConfigured: true, verificationTokenConfigured: true,
      }),
    }));

    await userEvent.click(screen.getByRole('button', { name: '保存渠道配置' }));

    expect(await screen.findByText('请输入 AppKey')).toBeInTheDocument();
  });

  it('reports a failed copy of the WeCom callback URL', async () => {
    const clipboardDescriptor = Object.getOwnPropertyDescriptor(navigator, 'clipboard');
    const execDescriptor = Object.getOwnPropertyDescriptor(document, 'execCommand');
    Object.defineProperty(navigator, 'clipboard', {
      configurable: true,
      value: { writeText: () => Promise.reject(new Error('denied')) },
    });
    Object.defineProperty(document, 'execCommand', { configurable: true, value: () => false });
    try {
      renderCard(wecomConfig({}, 'HTTP'), 'WECOM');
      fireEvent.click(screen.getByRole('button', { name: '复制回调地址' }));
      expect(await screen.findByText('复制失败，请手动复制回调地址。')).toBeInTheDocument();
    } finally {
      if (clipboardDescriptor) Object.defineProperty(navigator, 'clipboard', clipboardDescriptor);
      else Object.defineProperty(navigator, 'clipboard', { configurable: true, value: undefined });
      if (execDescriptor) Object.defineProperty(document, 'execCommand', execDescriptor);
      else Object.defineProperty(document, 'execCommand', { configurable: true, value: undefined });
    }
  });
});
