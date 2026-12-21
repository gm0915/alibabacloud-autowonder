import { beforeEach, describe, expect, it, vi } from 'vitest';
import { render, screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { i18n } from '@/shared/i18n';
import * as api from './enterpriseDirectoryApi';
import { DirectoryEventCredentialsPanel } from './DirectoryEventCredentialsPanel';
beforeEach(async () => {
  vi.restoreAllMocks();
  await i18n.changeLanguage('zh-CN');
});
describe('directory event credential handoff', () => {
  it('writes encrypted-only event credentials through the dedicated endpoint and clears the form', async () => {
    const save = vi
      .spyOn(api, 'saveDirectoryEventCredentials')
      .mockResolvedValue({ configured: true, version: 3 });
    const config = vi.spyOn(api, 'saveDirectoryConfiguration');
    const changed = vi.fn().mockResolvedValue(undefined);
    render(
      <DirectoryEventCredentialsPanel
        sourceId={9}
        version={2}
        callbackUrl="https://platform.example/api/directory/events/9"
        configured={false}
        onChanged={changed}
      />,
    );
    await userEvent.click(screen.getByText('目录事件回调'));
    await userEvent.type(screen.getByLabelText('事件验证令牌'), 'test-token');
    await userEvent.type(
      screen.getByLabelText('事件加密密钥'),
      'test-encryption-key',
    );
    await userEvent.click(screen.getByRole('button', { name: '保存配置' }));
    await waitFor(() =>
      expect(save).toHaveBeenCalledWith(9, {
        expectedVersion: 2,
        token: 'test-token',
        encryptKey: 'test-encryption-key',
      }),
    );
    expect(config).not.toHaveBeenCalled();
    await waitFor(() => expect(changed).toHaveBeenCalledOnce());
    expect(screen.getByLabelText('事件验证令牌')).toHaveValue('');
    expect(screen.getByLabelText('事件加密密钥')).toHaveValue('');
  });

  it('revokes configured event credentials through the dedicated endpoint', async () => {
    const save = vi
      .spyOn(api, 'saveDirectoryEventCredentials')
      .mockResolvedValue({ configured: false, version: 4 });
    const changed = vi.fn().mockResolvedValue(undefined);
    render(
      <DirectoryEventCredentialsPanel
        sourceId={9}
        version={3}
        callbackUrl="https://platform.example/api/directory/events/9"
        configured
        onChanged={changed}
      />,
    );
    await userEvent.click(screen.getByText('目录事件回调'));
    await userEvent.click(
      screen.getByRole('button', { name: '撤销事件凭据' }),
    );
    const title = await screen.findByText(
      '确认撤销此来源的事件验证与解密凭据？',
    );
    const popup = title.closest('.ant-popconfirm') as HTMLElement;
    expect(popup).not.toBeNull();
    const buttons = popup.querySelectorAll('.ant-popconfirm-buttons button');
    await userEvent.click(buttons[buttons.length - 1] as HTMLButtonElement);
    await waitFor(() =>
      expect(save).toHaveBeenCalledWith(9, {
        expectedVersion: 3,
        clear: true,
      }),
    );
    await waitFor(() => expect(changed).toHaveBeenCalledOnce());
  });
});
