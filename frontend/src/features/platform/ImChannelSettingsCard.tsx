import { useEffect, useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { Button, Card, Input, Modal, Segmented, Switch, Tag, message } from 'antd';
import { useQueryClient } from '@tanstack/react-query';
import { useDisplayMode } from '@/shared/layout/DisplayModeProvider';
import { copyTextToClipboard } from '@/shared/lib/clipboard';
import { resolvePlatformBaseUrl } from './platformBaseUrl';
import { NoticeTip } from '@/shared/ui/NoticeTip';
import {
  IM_SELECTION_QUERY_KEY,
  PLATFORM_IM_CHANNELS_QUERY_KEY,
  imChannelConfigurationQueryKey,
  previewImChannelImpact,
  updateImChannelConfiguration,
  type FeishuSubscriptionMode,
  type ImBotConfig,
  type ImBotDraft,
  type ImChannelConfiguration,
  type ImChannelImpact,
  type ImRobotMode,
  type PlatformBranding,
  type UpdateImChannelConfigurationParams,
} from './brandingApi';
import './messageChannel.css';

const FEISHU_PROVIDER = 'FEISHU';
const DINGTALK_PROVIDER = 'DINGTALK';
const WECOM_PROVIDER = 'WECOM';
const SUBSCRIPTION_HTTP: FeishuSubscriptionMode = 'HTTP';
const SUBSCRIPTION_LONG_CONNECTION: FeishuSubscriptionMode = 'LONG_CONNECTION';
const FEISHU_DEFAULT_BASE_URL = 'https://open.feishu.cn/open-apis';

type BotKind = 'unified' | 'notify' | 'group';
const BOT_UNIFIED: BotKind = 'unified';
const BOT_NOTIFY: BotKind = 'notify';
const BOT_GROUP: BotKind = 'group';
const MODE_COMBINED: ImRobotMode = 'COMBINED';
const MODE_SPLIT: ImRobotMode = 'SPLIT';
const STATUS_CONNECTED = 'CONNECTED';
const STATUS_CONNECTING = 'CONNECTING';
const STATUS_FAILED = 'FAILED';
const STATUS_DISABLED = 'DISABLED';
const STATUS_UNKNOWN = 'UNKNOWN';

type ConnectionLabelKey =
  | 'groupChatConnectionConnected'
  | 'groupChatConnectionConnecting'
  | 'groupChatConnectionFailed'
  | 'groupChatConnectionUnknown'
  | 'groupChatConnectionNotConnected';

const CONNECTION_LABEL_KEYS: ReadonlyMap<string, ConnectionLabelKey> = new Map([
  [STATUS_CONNECTED, 'groupChatConnectionConnected'],
  [STATUS_CONNECTING, 'groupChatConnectionConnecting'],
  [STATUS_FAILED, 'groupChatConnectionFailed'],
  [STATUS_DISABLED, 'groupChatConnectionNotConnected'],
  [STATUS_UNKNOWN, 'groupChatConnectionUnknown'],
]);

export interface BotDraftState {
  enabled: boolean;
  appKey: string;
  robotCode: string;
  baseUrl: string;
  appSecret: string;
  verificationToken: string;
  encryptKey: string;
  clearEncryptKey: boolean;
}

function emptyBot(enabled = false): BotDraftState {
  return {
    enabled,
    appKey: '',
    robotCode: '',
    baseUrl: '',
    appSecret: '',
    verificationToken: '',
    encryptKey: '',
    clearEncryptKey: false,
  };
}

function fromBot(bot: ImBotConfig | null | undefined): BotDraftState {
  if (!bot) {
    return emptyBot(false);
  }
  return {
    enabled: bot.enabled,
    appKey: bot.appKey ?? '',
    robotCode: bot.robotCode ?? '',
    baseUrl: bot.baseUrl ?? '',
    appSecret: '',
    verificationToken: '',
    encryptKey: '',
    clearEncryptKey: false,
  };
}

interface Props {
  provider: string;
  config: ImChannelConfiguration;
  branding?: PlatformBranding;
  disabled?: boolean;
  onSaved?: (config: ImChannelConfiguration) => void;
  onDirtyChange?: (dirty: boolean) => void;
}

function subscriptionFor(config: ImChannelConfiguration): FeishuSubscriptionMode {
  if (config.provider === WECOM_PROVIDER && config.subscriptionMode !== SUBSCRIPTION_HTTP) {
    return SUBSCRIPTION_LONG_CONNECTION;
  }
  return config.subscriptionMode === SUBSCRIPTION_LONG_CONNECTION
    ? SUBSCRIPTION_LONG_CONNECTION : SUBSCRIPTION_HTTP;
}

export function ImChannelSettingsCard({ provider, config, branding, disabled = false, onSaved, onDirtyChange }: Props) {
  const { t } = useTranslation('platform');
  const { isMobile } = useDisplayMode();
  const queryClient = useQueryClient();
  const isFeishu = provider === FEISHU_PROVIDER;
  const isDingTalk = provider === DINGTALK_PROVIDER;
  const isWecom = provider === WECOM_PROVIDER;

  const initialMode: ImRobotMode = isWecom || config.fixedMode || config.robotMode === MODE_COMBINED
    ? MODE_COMBINED : MODE_SPLIT;
  const initialSubscription = subscriptionFor(config);
  const originalUnified = config.unified ?? (isWecom ? config.notify : null);

  const [mode, setMode] = useState<ImRobotMode>(initialMode);
  const [subscription, setSubscription] = useState<FeishuSubscriptionMode>(initialSubscription);
  const wecomHttp = isWecom && subscription === SUBSCRIPTION_HTTP;
  const [unified, setUnified] = useState<BotDraftState>(() => fromBot(originalUnified));
  const [notify, setNotify] = useState<BotDraftState>(() => fromBot(config.notify));
  const [group, setGroup] = useState<BotDraftState>(() => fromBot(config.group));
  const [dirty, setDirty] = useState(false);
  const [saving, setSaving] = useState(false);
  const [saveError, setSaveError] = useState<string | null>(null);
  const [confirmOpen, setConfirmOpen] = useState(false);
  const [impact, setImpact] = useState<ImChannelImpact | null>(null);
  const pendingParams = useRef<UpdateImChannelConfigurationParams | null>(null);
  const splitSnapshot = useRef<{ notify: BotDraftState; group: BotDraftState } | null>(null);

  useEffect(() => {
    setMode(initialMode);
    setSubscription(initialSubscription);
    setUnified(fromBot(originalUnified));
    setNotify(fromBot(config.notify));
    setGroup(fromBot(config.group));
    setDirty(false);
    setSaveError(null);
    splitSnapshot.current = null;
    onDirtyChange?.(false);
    // Re-seed only when the persisted channel version or provider changes.
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [config.provider, config.version]);

  const markDirty = () => {
    setDirty(true);
    setSaveError(null);
    onDirtyChange?.(true);
  };

  const switchMode = (next: ImRobotMode) => {
    if (disabled || next === mode) {
      return;
    }
    if (next === MODE_COMBINED) {
      splitSnapshot.current = { notify, group };
      // A first switch to combined starts from a blank, disabled draft: old identities,
      // secrets and callback credentials are never carried over.
      setUnified(emptyBot(false));
    } else if (splitSnapshot.current) {
      setNotify(splitSnapshot.current.notify);
      setGroup(splitSnapshot.current.group);
    }
    setMode(next);
    markDirty();
  };

  const switchSubscription = (next: FeishuSubscriptionMode) => {
    if (disabled || next === subscription) {
      return;
    }
    setSubscription(next);
    if (isFeishu && next === SUBSCRIPTION_LONG_CONNECTION) {
      const clearCallback = (draft: BotDraftState): BotDraftState => ({
        ...draft,
        verificationToken: '',
        encryptKey: '',
        clearEncryptKey: false,
      });
      setUnified(clearCallback);
      setNotify(clearCallback);
      setGroup(clearCallback);
    }
    markDirty();
  };

  const identityChanged = (draft: BotDraftState, original: ImBotConfig | null): boolean =>
    isWecom
      ? Boolean(original?.configured && draft.appKey.trim() && draft.appKey.trim() !== original.appKey)
      : Boolean(original?.appKey && draft.appKey.trim() !== original.appKey);

  const validateBot = (
    draft: BotDraftState,
    original: ImBotConfig | null,
  ): string | null => {
    const changed = identityChanged(draft, original);
    if (wecomHttp) {
      if (!draft.verificationToken.trim() && (changed || !original?.verificationTokenConfigured)) {
        return t('wecomTokenRequired');
      }
      const key = draft.encryptKey.trim();
      if ((key || changed || !original?.encryptKeyConfigured) && !/^[A-Za-z0-9+/]{43}$/.test(key)) {
        return t('wecomKeyInvalid');
      }
      return null;
    }
    if (!draft.enabled && !(isWecom && changed)) {
      return null;
    }
    if (!draft.appKey.trim() && !(isWecom && original?.appKey)) {
      return isWecom ? t('wecomBotIdRequired') : t('appKeyRequired');
    }
    if (isDingTalk && !draft.robotCode.trim()) {
      return t('robotCodeRequired');
    }
    if (!draft.appSecret.trim() && (changed || !original?.secretConfigured)) {
      return t('appSecretRequired');
    }
    if (isFeishu && subscription === SUBSCRIPTION_HTTP) {
      if (!draft.verificationToken && (changed || !original?.verificationTokenConfigured)) {
        return t('requiredToken');
      }
    }
    return null;
  };

  const validate = (): string | null => {
    if (mode === MODE_COMBINED || isWecom) {
      return validateBot(unified, originalUnified);
    }
    return validateBot(notify, config.notify) ?? validateBot(group, config.group);
  };

  const toPayload = (draft: BotDraftState): ImBotDraft => {
    const payload: ImBotDraft = { enabled: draft.enabled };
    if (draft.appKey.trim()) {
      payload.appKey = draft.appKey.trim();
    }
    if (isDingTalk && draft.robotCode.trim()) {
      payload.robotCode = draft.robotCode.trim();
    }
    if (isFeishu) {
      payload.baseUrl = draft.baseUrl.trim();
    }
    if (!wecomHttp && draft.appSecret) {
      payload.appSecret = draft.appSecret;
    }
    if ((isFeishu || isWecom) && subscription === SUBSCRIPTION_HTTP) {
      const token = isWecom ? draft.verificationToken.trim() : draft.verificationToken;
      const key = isWecom ? draft.encryptKey.trim() : draft.encryptKey;
      if (token) {
        payload.verificationToken = token;
      }
      if (key) {
        payload.encryptKey = key;
      }
      if (isFeishu && draft.clearEncryptKey) {
        payload.clearEncryptKey = true;
      }
    }
    return payload;
  };

  const buildParams = (impactConfirmed: boolean): UpdateImChannelConfigurationParams => {
    const params: UpdateImChannelConfigurationParams = {
      expectedVersion: config.version,
      robotMode: mode,
      impactConfirmed,
    };
    if (isFeishu || isWecom) {
      params.subscriptionMode = subscription;
    }
    if (mode === MODE_COMBINED || isWecom) {
      params.unified = toPayload(unified);
    } else {
      params.notify = toPayload(notify);
      params.group = toPayload(group);
    }
    return params;
  };

  const applySaved = (saved: ImChannelConfiguration) => {
    setUnified(fromBot(saved.unified ?? (isWecom ? saved.notify : null)));
    setNotify(fromBot(saved.notify));
    setGroup(fromBot(saved.group));
    setMode(isWecom || saved.fixedMode || saved.robotMode === MODE_COMBINED ? MODE_COMBINED : MODE_SPLIT);
    setSubscription(subscriptionFor(saved));
    setDirty(false);
    setSaveError(null);
    splitSnapshot.current = null;
    onDirtyChange?.(false);
    onSaved?.(saved);
  };

  const refreshQueries = async (targetProvider: string) => {
    await Promise.all([
      queryClient.invalidateQueries({ queryKey: imChannelConfigurationQueryKey(targetProvider) }),
      queryClient.invalidateQueries({ queryKey: PLATFORM_IM_CHANNELS_QUERY_KEY }),
      queryClient.invalidateQueries({ queryKey: IM_SELECTION_QUERY_KEY }),
      queryClient.invalidateQueries({ queryKey: ['user-im-identities'] }),
    ]);
  };

  const save = async (params: UpdateImChannelConfigurationParams) => {
    setSaving(true);
    setSaveError(null);
    try {
      const saved = await updateImChannelConfiguration(provider, params);
      applySaved(saved);
      await refreshQueries(provider);
      message.success(t('channelConfigSaved'));
    } catch (error) {
      setSaveError(error instanceof Error ? error.message : t('channelConfigSaveFailed'));
    } finally {
      setSaving(false);
      setConfirmOpen(false);
      pendingParams.current = null;
    }
  };

  const submit = async () => {
    if (disabled || saving) {
      return;
    }
    const error = validate();
    if (error) {
      setSaveError(error);
      return;
    }
    const params = buildParams(false);
    if (isWecom) {
      if (identityChanged(unified, originalUnified)) {
        pendingParams.current = params;
        setConfirmOpen(true);
        return;
      }
      await save(params);
      return;
    }
    setSaving(true);
    setSaveError(null);
    try {
      const preview = await previewImChannelImpact(provider, params);
      if (preview.requireConfirmation) {
        pendingParams.current = params;
        setImpact(preview);
        setConfirmOpen(true);
        setSaving(false);
        return;
      }
    } catch (error) {
      setSaveError(error instanceof Error ? error.message : t('channelConfigSaveFailed'));
      setSaving(false);
      return;
    }
    setSaving(false);
    await save(params);
  };

  const confirmSave = () => {
    const pending = pendingParams.current;
    if (!pending) {
      return;
    }
    void save({ ...pending, impactConfirmed: true });
  };

  const botTitle = (kind: BotKind) => {
    if (isWecom) {
      return t('wecomRobot');
    }
    if (kind === BOT_UNIFIED) {
      return t('unifiedBot');
    }
    return kind === BOT_NOTIFY ? t('notificationBot') : t('groupConversationBot');
  };

  const connectionTag = (bot: ImBotConfig | null) => {
    if (!bot) {
      return null;
    }
    if (subscription !== SUBSCRIPTION_LONG_CONNECTION || (isWecom && initialSubscription === SUBSCRIPTION_HTTP)) {
      return null;
    }
    if (!isFeishu && !isWecom) {
      return null;
    }
    const labelKey = CONNECTION_LABEL_KEYS.get(bot.connectionStatus ?? '')
      ?? 'groupChatConnectionNotConnected';
    const color = bot.connectionStatus === STATUS_CONNECTED ? 'green'
      : bot.connectionStatus === STATUS_FAILED ? 'red' : undefined;
    return (
      <Tag color={color}>
        {t('connectionStatusWithValue', { status: t(labelKey) })}
      </Tag>
    );
  };

  const renderBot = (kind: BotKind, draft: BotDraftState,
    setDraft: (next: BotDraftState) => void, original: ImBotConfig | null) => {
    const changed = identityChanged(draft, original);
    const tokenLabel = isWecom ? t('wecomToken') : t('groupChatVerificationTokenLabel');
    const keyLabel = isWecom ? t('wecomEncodingKey') : t('encryptOptionalLabel');
    const tokenSaved = original?.verificationTokenConfigured && !changed;
    const keySaved = original?.encryptKeyConfigured && !changed;
    return (
      <section className="aw-platform-bot-card" aria-label={botTitle(kind)}>
        <div className="aw-config-card-title">
          <span>{botTitle(kind)}</span>
          <Tag color={original?.enabled ? 'green' : undefined}
            className={original?.enabled ? undefined : 'aw-tag-gray'}>
            {original?.enabled ? t('savedEnabled') : t('savedDisabled')}
          </Tag>
          {wecomHttp ? (
            <Tag color={tokenSaved && keySaved ? 'green' : 'orange'}>
              {tokenSaved && keySaved ? t('wecomCallbackConfigured') : t('wecomCallbackMissing')}
            </Tag>
          ) : (
            <Tag color={original?.secretConfigured ? 'green' : 'orange'}>
              {original?.secretConfigured ? t('secretConfigured') : t('secretMissing')}
            </Tag>
          )}
          {connectionTag(original)}
        </div>
        <div className="aw-config-check-row">
          <label className="aw-config-check">
            <Switch size="small" aria-label={t('enableBotDraft', { bot: botTitle(kind) })}
              checked={draft.enabled} disabled={disabled}
              onChange={(checked) => { setDraft({ ...draft, enabled: checked }); markDirty(); }} />
            <span>{t('enableBotDraft', { bot: botTitle(kind) })}</span>
          </label>
          <p className="aw-config-help">{t('saveToApplyHint')}</p>
        </div>
        <div className="aw-platform-message-fields">
          <label className="aw-field">
            <span>{isWecom ? t('wecomBotIdLabel')
              : isFeishu ? t('groupChatAppIdLabel') : t('groupChatAppKeyLabel')}</span>
            <Input aria-label={isWecom ? t('wecomBotIdLabel')
              : isFeishu ? t('groupChatAppIdLabel') : t('groupChatAppKeyLabel')}
              disabled={disabled} value={draft.appKey}
              placeholder={isWecom ? t('wecomBotIdPlaceholder')
                : isFeishu ? t('appIdPlaceholder') : t('appKeyPlaceholder')}
              onChange={(event) => { setDraft({ ...draft, appKey: event.target.value }); markDirty(); }} />
            {wecomHttp && <span className="hint">{t('wecomBotIdHint')}</span>}
          </label>
          {isDingTalk && (
            <label className="aw-field">
              <span>{t('groupChatRobotCodeLabel')}</span>
              <Input aria-label={t('groupChatRobotCodeLabel')} disabled={disabled}
                value={draft.robotCode} placeholder={t('robotCodePlaceholder')}
                onChange={(event) => { setDraft({ ...draft, robotCode: event.target.value }); markDirty(); }} />
            </label>
          )}
          {!wecomHttp && <label className="aw-field">
            <span>{t('groupChatAppSecretLabel')}</span>
            <Input.Password aria-label={t('groupChatAppSecretLabel')} autoComplete="new-password"
              disabled={disabled} value={draft.appSecret}
              placeholder={original?.secretConfigured && !changed ? t('keepSecret') : t('secretPlaceholder')}
              onChange={(event) => { setDraft({ ...draft, appSecret: event.target.value }); markDirty(); }} />
            <span className="hint">{changed ? t('secretKeepHint')
              : original?.secretConfigured ? t('secretKeepHint') : t('secretRequiredHint')}</span>
          </label>}
          {isFeishu && (
            <label className="aw-field">
              <span>{t('feishuBaseUrlLabel')}</span>
              <Input aria-label={t('feishuBaseUrlLabel')} disabled={disabled} value={draft.baseUrl}
                placeholder={FEISHU_DEFAULT_BASE_URL}
                onChange={(event) => { setDraft({ ...draft, baseUrl: event.target.value }); markDirty(); }} />
              <span className="hint">{t('feishuBaseUrlHint')}</span>
            </label>
          )}
          {(isFeishu || isWecom) && subscription === SUBSCRIPTION_HTTP && (
            <>
              <label className="aw-field">
                <span>{tokenLabel}</span>
                <Input.Password aria-label={tokenLabel}
                  autoComplete="new-password" disabled={disabled} value={draft.verificationToken}
                  placeholder={tokenSaved ? t('keepSecret') : isWecom ? tokenLabel : t('verificationToken')}
                  onChange={(event) => {
                    setDraft({ ...draft, verificationToken: event.target.value });
                    markDirty();
                  }} />
                <span className="hint">{tokenSaved ? t('tokenKeepHint') : t('tokenRequiredHint')}</span>
              </label>
              <label className="aw-field">
                <span>{keyLabel}</span>
                <Input.Password aria-label={keyLabel} autoComplete="new-password"
                  disabled={disabled} value={draft.encryptKey}
                  placeholder={keySaved ? t('keepSecret') : isWecom ? t('wecomEncodingHint') : t('encryptKey')}
                  onChange={(event) => { setDraft({ ...draft, encryptKey: event.target.value }); markDirty(); }} />
                <span className="hint">{keySaved
                  ? t('encryptKeepHint') : isWecom ? t('tokenRequiredHint') : t('encryptOptionalHint')}</span>
              </label>
              {isFeishu && original?.encryptKeyConfigured && (
                <label className="aw-config-check">
                  <Switch size="small" aria-label={t('clearEncryption')} disabled={disabled}
                    checked={draft.clearEncryptKey}
                    onChange={(checked) => {
                      setDraft({ ...draft, clearEncryptKey: checked });
                      markDirty();
                    }} />
                  <span>{t('clearEncryptKeyLabel')}</span>
                </label>
              )}
            </>
          )}
        </div>
      </section>
    );
  };

  const callbackUrl = wecomHttp ? resolvePlatformBaseUrl(branding) + '/api/integrations/wecom/callback' : '';
  const subscriptionLabel = isWecom ? t('wecomSubscriptionLabel') : t('feishuChannelSubscriptionLabel');
  const currentTags = (
    <div className="aw-config-tags" aria-live="polite">
      <Tag color={dirty ? 'orange' : undefined} className={dirty ? undefined : 'aw-tag-gray'}>
        {dirty ? t('unsavedChangesLabel') : t('savedStateLabel')}
      </Tag>
      {!isWecom && mode === MODE_COMBINED && config.robotMode !== MODE_COMBINED && (
        <Tag color="orange">{t('unifiedConfigPendingSave')}</Tag>
      )}
      {config.legacyConflict && <Tag color="orange">{t('legacyConfigurationConflict')}</Tag>}
    </div>
  );

  return (
    <Card
      className={isWecom ? 'aw-platform-message-card aw-wecom-settings' : 'aw-platform-message-card'}
      title={<div className="aw-config-card-title">
        <span>{t('channelSettings')}</span>
        {currentTags}
      </div>}
      extra={(
        <Button type="primary" aria-label={isWecom ? t('saveRobot') : t('saveChannelConfiguration')}
          loading={saving} disabled={disabled} onClick={() => { void submit(); }}>
          {isWecom ? t('saveRobot') : t('saveChannelConfiguration')}
        </Button>
      )}
    >
      <div className="aw-channel-section">
        {!isWecom && (
          <div>
            <span className="aw-setting-label">{t('robotModeLabel')}</span>
            <Segmented
              aria-label={t('robotModeLabel')}
              value={mode}
              disabled={disabled}
              onChange={(value) => switchMode(value as ImRobotMode)}
              options={[
                { label: t('robotModeCombined'), value: MODE_COMBINED },
                { label: t('robotModeSplit'), value: MODE_SPLIT },
              ]}
            />
            <p className="aw-config-help" role="note">
              {mode === MODE_COMBINED ? t('robotModeCombinedHint') : t('robotModeSplitHint')}
            </p>
          </div>
        )}
        {(isFeishu || isWecom) && (
          <div>
            <span className="aw-setting-label">{subscriptionLabel}</span>
            <Segmented
              aria-label={subscriptionLabel}
              block={isWecom && isMobile}
              value={subscription}
              disabled={disabled}
              onChange={(value) => switchSubscription(value as FeishuSubscriptionMode)}
              options={isWecom ? [
                { label: t('wecomSubscriptionLong'), value: SUBSCRIPTION_LONG_CONNECTION },
                { label: t('wecomSubscriptionHttp'), value: SUBSCRIPTION_HTTP },
              ] : [
                { label: t('feishuSubscriptionHttp'), value: SUBSCRIPTION_HTTP },
                { label: t('feishuSubscriptionLong'), value: SUBSCRIPTION_LONG_CONNECTION },
              ]}
            />
            <p className="aw-config-help" role="note">
              {isWecom ? wecomHttp ? t('wecomCallbackScope') : t('wecomSharedRobotHint') : t('feishuChannelSubscriptionHint')}
            </p>
          </div>
        )}
        {wecomHttp && (
          <div className="aw-wecom-callback">
            <span>{t('wecomCallbackUrl')}</span>
            <div>
              <code>{callbackUrl}</code>
              <Button onClick={async () => {
                if (await copyTextToClipboard(callbackUrl)) message.success(t('wecomCallbackCopied'));
                else message.error(t('wecomCallbackCopyFailed'));
              }}>{t('wecomCopyCallback')}</Button>
            </div>
            <span className="hint">{t('wecomCallbackSetup')}</span>
          </div>
        )}
        {config.legacyConflict && (
          <NoticeTip kind="warning" title={t('legacyConfigurationConflictHint')} />
        )}
        {saveError != null && <NoticeTip kind="error" title={saveError} />}
        {mode === MODE_COMBINED && config.savedGroupConfigured && config.group?.appKey && (
          <NoticeTip
            kind="info"
            title={t('existingGroupHint')}
            detail={isDingTalk
              ? t('existingGroupIdentityDingTalk', {
                appKey: config.group.appKey, robotCode: config.group.robotCode ?? '',
              })
              : t('existingGroupIdentityFeishu', { id: config.group.appKey })}
          />
        )}
        {mode === MODE_COMBINED || isWecom
          ? renderBot(BOT_UNIFIED, unified, setUnified, originalUnified)
          : (
            <>
              {renderBot(BOT_NOTIFY, notify, setNotify, config.notify)}
              {renderBot(BOT_GROUP, group, setGroup, config.group)}
            </>
          )}
      </div>
      <Modal
        open={confirmOpen}
        title={t('impactChangeTitle')}
        okText={t('impactConfirmSave')}
        cancelText={t('cancel')}
        confirmLoading={saving}
        onOk={confirmSave}
        onCancel={() => { if (!saving) { setConfirmOpen(false); pendingParams.current = null; } }}
        destroyOnClose
      >
        <p>{isWecom ? t('wecomIdentityChange') : impact?.identityChanged ? t('impactChangeBody') : t('impactKeepBindings')}</p>
        {impact != null && impact.groupBindingCount > 0 && (
          <p>{t('impactBindingCount', { items: impact.groupBindingCount })}</p>
        )}
      </Modal>
    </Card>
  );
}
