package com.aliyun.autowonder.im;

import com.aliyun.autowonder.common.error.AlreadyLoggedException;
import com.aliyun.autowonder.common.error.BizException;
import com.aliyun.autowonder.common.error.ErrorCode;
import com.aliyun.autowonder.im.dto.GroupChatConfigVO;
import com.aliyun.autowonder.im.dto.ImBotConfigVO;
import com.aliyun.autowonder.im.dto.ImBotUpdate;
import com.aliyun.autowonder.im.dto.ImChannelConfigVO;
import com.aliyun.autowonder.im.dto.ImChannelImpactVO;
import com.aliyun.autowonder.im.dto.PlatformImChannelConfigVO;
import com.aliyun.autowonder.im.dto.PlatformImSelectionVO;
import com.aliyun.autowonder.im.dto.UpdateDingTalkChannelRequest;
import com.aliyun.autowonder.im.dto.UpdateGroupChatConfigRequest;
import com.aliyun.autowonder.im.dto.UpdateImChannelConfigRequest;
import com.aliyun.autowonder.integration.dingtalk.DingtalkRobotBindingDao;
import com.aliyun.autowonder.integration.feishu.FeishuBindingDao;
import com.aliyun.autowonder.integration.wecom.WecomCallbackCrypto;
import com.aliyun.autowonder.security.crypto.SecretCrypto;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.net.URI;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.regex.Pattern;

@Service
public class PlatformImChannelConfigService {
    private static final Logger log = LoggerFactory.getLogger(PlatformImChannelConfigService.class);
    private static final Pattern FEISHU_APP_ID = Pattern.compile("cli_[A-Za-z0-9]+");
    public static final String SUBSCRIPTION_MODE_HTTP = "HTTP";
    public static final String SUBSCRIPTION_MODE_LONG_CONNECTION = "LONG_CONNECTION";
    public static final String ROBOT_MODE_COMBINED = ImEffectiveChannelConfig.MODE_COMBINED;
    public static final String ROBOT_MODE_SPLIT = ImEffectiveChannelConfig.MODE_SPLIT;

    private final PlatformImChannelConfigDao configDao;
    private final SecretCrypto secretCrypto;
    private final ObjectMapper objectMapper;
    private final ImChannelIdentityGuard identityGuard;
    private com.aliyun.autowonder.integration.wecom.WecomBindingDao wecomBindings;
    private UserImIdentityDao userIdentities;
    private ImChannelSettingsDao channelSettingsDao;
    private FeishuBindingDao feishuBindings;
    private DingtalkRobotBindingDao dingtalkBindings;

    public PlatformImChannelConfigService(PlatformImChannelConfigDao configDao,
                                   SecretCrypto secretCrypto) {
        this(configDao, secretCrypto, new ObjectMapper());
    }

    public PlatformImChannelConfigService(PlatformImChannelConfigDao configDao,
                                          SecretCrypto secretCrypto,
                                          ObjectMapper objectMapper) {
        this(configDao, secretCrypto, objectMapper, null);
    }

    @Autowired
    public PlatformImChannelConfigService(PlatformImChannelConfigDao configDao,
                                          SecretCrypto secretCrypto,
                                          ObjectMapper objectMapper,
                                          ImChannelIdentityGuard identityGuard) {
        this.configDao = configDao;
        this.secretCrypto = secretCrypto;
        this.objectMapper = objectMapper;
        this.identityGuard = identityGuard;
    }

    /** A new WeCom Bot ID invalidates the previous bot's identities and group bindings. */
    @Autowired(required = false)
    void setWecomIdentityStore(com.aliyun.autowonder.integration.wecom.WecomBindingDao bindings,
                               UserImIdentityDao identities) {
        this.wecomBindings = bindings;
        this.userIdentities = identities;
    }

    @Autowired(required = false)
    void setChannelSettingsStore(ImChannelSettingsDao channelSettingsDao,
                                 FeishuBindingDao feishuBindings,
                                 DingtalkRobotBindingDao dingtalkBindings) {
        this.channelSettingsDao = channelSettingsDao;
        this.feishuBindings = feishuBindings;
        this.dingtalkBindings = dingtalkBindings;
    }

    public List<PlatformImChannelConfigVO> list(long userId) {
        try {
            List<PlatformImChannelConfigVO> result = new ArrayList<>();
            String selected = selectedProvider();
            List<PlatformImChannelConfigDO> configs =
                    configDao.listByPurpose(ImChannelPurpose.NOTIFY.name());
            for (ImProviderType type : ImProviderType.values()) {
                PlatformImChannelConfigDO config = configs == null ? null
                        : configs.stream()
                                .filter(item -> type.getKey().equals(item.getProvider()))
                                .findFirst().orElse(null);
                if (config == null) {
                    config = new PlatformImChannelConfigDO();
                    config.setProvider(type.getKey());
                    config.setPurpose(ImChannelPurpose.NOTIFY.name());
                    config.setEnabled(0);
                }
                PlatformImChannelConfigVO vo = toVO(config);
                vo.setSelected(selected.equals(type.getKey()));
                result.add(vo);
            }
            return result;
        } catch (AlreadyLoggedException e) {
            throw e;
        } catch (BizException e) {
            if (isExpected(e)) {
                throw e;
            }
            AlreadyLoggedException safe = ImLogSupport.safeThrowable(e);
            log.error("IM notification platform config read failed operatorId={}", userId, safe);
            throw safe;
        } catch (RuntimeException e) {
            AlreadyLoggedException safe = ImLogSupport.safeThrowable(e);
            log.error("IM notification platform config read failed operatorId={}", userId, safe);
            throw safe;
        }
    }

    @Transactional
    public PlatformImChannelConfigVO updateDingTalk(long userId, UpdateDingTalkChannelRequest request) {
        return update(userId, "DINGTALK", request);
    }

    /** The legacy endpoint can rotate the Secret, but cannot change the subscription mode. */
    @Transactional
    public PlatformImChannelConfigVO updateWecom(long userId, UpdateDingTalkChannelRequest request) {
        if (request == null) {
            throw BizException.keyed(ErrorCode.PARAM_INVALID, "im.request_required", new Object[0], "请求不能为空");
        }
        ImBotUpdate bot = new ImBotUpdate();
        bot.setAppKey(request.getAppKey());
        bot.setAppSecret(request.getAppSecret());
        bot.setEnabled(request.isEnabled());
        PlatformImChannelConfigVO vo = toVO(saveWecom(userId, bot, null, null));
        vo.setSelected(true);
        return vo;
    }

    private PlatformImChannelConfigDO saveWecom(long userId, ImBotUpdate request,
                                                 UpdateImChannelConfigRequest channel, Integer rowVersion) {
        String provider = "WECOM";
        try {
            if (request == null) {
                throw BizException.keyed(ErrorCode.PARAM_INVALID, "im.request_required", new Object[0], "请求不能为空");
            }
            String requestedBotId = normalizeLength(request.getAppKey(), 128, "botId");
            configDao.lockSelection();
            PlatformImChannelConfigDO existing = configDao.findByProviderAndPurpose(
                    provider, ImChannelPurpose.NOTIFY.name());
            if (rowVersion != null && existing != null && !rowVersion.equals(existing.getVersion())) {
                throw channelVersionConflict();
            }
            String requestedSubscription = channel == null ? null : trimToNull(channel.getSubscriptionMode());
            String previousSubscription = existing == null
                    ? SUBSCRIPTION_MODE_LONG_CONNECTION : subscriptionMode(existing);
            String subscription = requestedSubscription == null ? previousSubscription
                    : requestedSubscription.toUpperCase(Locale.ROOT);
            boolean callback = SUBSCRIPTION_MODE_HTTP.equals(subscription);
            if (!callback && !SUBSCRIPTION_MODE_LONG_CONNECTION.equals(subscription)) {
                throw BizException.keyed(ErrorCode.PARAM_INVALID, "im.wecom_subscription_invalid",
                        new Object[0], "企业微信订阅方式无效。");
            }
            if (channelSettingsDao != null) {
                channelSettingsDao.insertIfAbsent(provider, ROBOT_MODE_COMBINED, previousSubscription);
                if (channel != null
                        && channel.getExpectedVersion() != settingsVersion(channelSettingsDao.findForUpdate(provider))) {
                    throw channelVersionConflict();
                }
            }
            String storedBotId = existing == null ? null : existing.getAppKey();
            String botId = requestedBotId == null ? storedBotId : requestedBotId;
            if (!callback && !hasText(botId)) {
                throw BizException.keyed(ErrorCode.PARAM_INVALID, "im.wecom_bot_id_required",
                        new Object[0], "请填写企业微信机器人 Bot ID");
            }
            boolean identityChanged = existing != null && !Objects.equals(storedBotId, botId);
            boolean modeChanged = existing != null && !previousSubscription.equals(subscription);
            String credentialRef = wecomCredentialRef(request, existing, callback, modeChanged, identityChanged);
            boolean enabled = request.isEnabled();
            PlatformImChannelConfigDO next = new PlatformImChannelConfigDO();
            next.setProvider(provider);
            next.setPurpose(ImChannelPurpose.NOTIFY.name());
            next.setSubscriptionMode(subscription);
            next.setEnabled(enabled ? 1 : 0);
            next.setRouteVersion(modeChanged ? currentRouteVersion(existing) + 1
                    : nextRouteVersion(existing, enabled, botId, null));
            next.setAppKey(botId);
            next.setCredentialRef(credentialRef);
            next.setCreatorId(userId);
            next.setModifierId(userId);
            configDao.upsert(next);
            PlatformImChannelConfigDO saved = configDao.findByProviderAndPurpose(
                    provider, ImChannelPurpose.NOTIFY.name());
            PlatformImChannelConfigDO effective = saved == null ? next : saved;
            if (identityChanged) {
                // The new bot sees different userids and groups; the old identities cannot be reused.
                if (wecomBindings != null && existing.getId() != null) {
                    wecomBindings.deleteByPlatformConfig(existing.getId());
                }
                if (userIdentities != null) {
                    userIdentities.softDeleteByProvider(provider, userId);
                }
                log.info("WeCom bot identity changed; previous bindings and identities invalidated operatorId={}",
                        userId);
            }
            configDao.disableOthers(provider, ImChannelPurpose.NOTIFY.name(), userId);
            if (channelSettingsDao != null) {
                if (channel == null) {
                    channelSettingsDao.incrementVersion(provider);
                } else {
                    channelSettingsDao.update(provider, ROBOT_MODE_COMBINED, subscription);
                }
            }
            if (!provider.equals(selectedProviderOrNull())) {
                configDao.switchProvider(provider);
            } else {
                configDao.selectProvider(provider);
            }
            log.info("IM notification platform config updated provider={} enabled={} subscription={} operatorId={}",
                    provider, enabled, subscription, userId);
            return effective;
        } catch (AlreadyLoggedException e) {
            throw e;
        } catch (BizException e) {
            if (isExpected(e)) {
                throw e;
            }
            AlreadyLoggedException safe = ImLogSupport.safeThrowable(e);
            log.error("IM notification platform config update failed provider={} operatorId={}",
                    provider, userId, safe);
            throw safe;
        } catch (RuntimeException e) {
            AlreadyLoggedException safe = ImLogSupport.safeThrowable(e);
            log.error("IM notification platform config update failed provider={} operatorId={}",
                    provider, userId, safe);
            throw safe;
        }
    }

    private String wecomCredentialRef(ImBotUpdate request, PlatformImChannelConfigDO existing,
                                      boolean callback, boolean modeChanged, boolean identityChanged) {
        String reference = existing == null ? null : existing.getCredentialRef();
        if (!callback && !modeChanged && !identityChanged && hasText(reference)
                && !hasCredentialInput("WECOM", request)) {
            return reference;
        }
        ImGroupChatCredentials old = identityChanged ? null : decryptNotifyCredentials(existing);
        ImGroupChatCredentials credentials = mergeDraftCredentials("WECOM", request, old, false, identityChanged);
        if (!callback && !hasText(credentials.appSecret())) {
            if (identityChanged) {
                throw BizException.keyed(ErrorCode.PARAM_INVALID, "im.wecom_secret_required",
                        new Object[0], "更换 Bot ID 时必须填写配套 Secret");
            }
            if (request.isEnabled() || modeChanged || !credentials.isEmpty()) {
                throw new BizException(ErrorCode.IM_CHANNEL_NOT_READY);
            }
        }
        if (callback && !hasText(credentials.verificationToken())) {
            throw BizException.keyed(ErrorCode.PARAM_INVALID, "im.wecom_callback_token_required",
                    new Object[0], "请填写企业微信回调 Token。");
        }
        if ((callback || hasText(credentials.encryptKey())) && !isWecomCallbackReady(credentials)) {
            throw BizException.keyed(ErrorCode.PARAM_INVALID, "im.wecom_callback_key_invalid",
                    new Object[0], "请填写有效的 43 位企业微信 EncodingAESKey。");
        }
        if (credentials.isEmpty() || credentials.equals(old)) {
            return reference;
        }
        String plaintext = hasText(credentials.verificationToken()) || hasText(credentials.encryptKey())
                ? credentials.toJson(objectMapper) : credentials.appSecret();
        String encrypted = normalizeCredentialRef(secretCrypto.encrypt(plaintext));
        if (!hasText(encrypted)) {
            throw new BizException(ErrorCode.IM_CHANNEL_NOT_READY);
        }
        return encrypted;
    }

    // ---- Whole-channel robot configuration (unified / split, channel-level subscription) ----

    public ImChannelConfigVO configuration(String provider) {
        String normalized = ImProviderType.normalize(provider);
        return buildChannelConfiguration(normalized, loadChannelSettings(normalized));
    }

    /** Runtime view of the channel: mode, subscription and decrypted per-application credentials. */
    public ImEffectiveChannelConfig resolveEffective(String provider) {
        String normalized = ImProviderType.normalize(provider);
        ImChannelSettingsDO settings = loadChannelSettings(normalized);
        String mode = robotMode(normalized, settings);
        PlatformImChannelConfigDO notifyRow = findNotify(normalized);
        String subscription = "WECOM".equals(normalized) && notifyRow != null
                ? subscriptionMode(notifyRow) : channelSubscriptionMode(normalized, settings);
        PlatformImChannelConfigDO groupRow = "WECOM".equals(normalized) ? null : findGroupChat(normalized);
        ImEffectiveChannelConfig.EffectiveBot notify = toEffectiveBot(normalized,
                ImChannelPurpose.NOTIFY.name(), notifyRow, subscription);
        ImEffectiveChannelConfig.EffectiveBot group = toEffectiveBot(normalized,
                ImChannelPurpose.GROUP_CHAT.name(), groupRow, subscription);
        ImEffectiveChannelConfig.EffectiveBot unified = null;
        if ("WECOM".equals(normalized)) {
            unified = notify;
        } else if (ROBOT_MODE_COMBINED.equals(mode)) {
            PlatformImChannelConfigDO source = groupRow != null ? groupRow : notifyRow;
            unified = toEffectiveBot(normalized, ImEffectiveChannelConfig.PURPOSE_UNIFIED,
                    source, subscription);
        }
        return new ImEffectiveChannelConfig(normalized, mode, subscription,
                settingsVersion(settings), hasLegacyConflict(normalized, notifyRow, groupRow),
                unified, notify, group);
    }

    public ImChannelImpactVO previewImpact(long userId, String provider,
                                           UpdateImChannelConfigRequest request) {
        String normalized = ImProviderType.normalize(provider);
        ImChannelSettingsDO settings = loadChannelSettings(normalized);
        String mode = requestedRobotMode(normalized, request, settings);
        PlatformImChannelConfigDO groupRow = "WECOM".equals(normalized) ? findNotify(normalized)
                : findGroupChat(normalized);
        Identity current = groupRow == null ? null
                : new Identity(groupRow.getAppKey(), groupRow.getRobotCode());
        Identity desired = desiredGroupIdentity(normalized, mode, request, current);
        boolean saved = groupRow != null;
        boolean same = saved && sameIdentity(normalized, current, desired);
        boolean changed = saved && !same;
        int count = groupRow == null ? 0 : sharedBindingCount(normalized, groupRow.getId());
        ImChannelImpactVO vo = new ImChannelImpactVO();
        vo.setProvider(normalized);
        vo.setRobotMode(mode);
        vo.setSavedGroupConfigured(saved);
        vo.setSameIdentity(same);
        vo.setIdentityChanged(changed);
        vo.setGroupBindingCount(count);
        vo.setRequireConfirmation(changed && count > 0);
        if (current != null) {
            vo.setCurrentGroupAppKey(current.appKey());
            vo.setCurrentGroupRobotCode(current.robotCode());
        }
        if (desired != null) {
            vo.setNewGroupAppKey(desired.appKey());
            vo.setNewGroupRobotCode(desired.robotCode());
        }
        return vo;
    }

    @Transactional
    public ImChannelConfigVO updateConfiguration(long userId, String provider,
                                                 UpdateImChannelConfigRequest request) {
        String normalized = ImProviderType.normalize(provider);
        try {
            if (request == null) {
                throw BizException.keyed(ErrorCode.PARAM_INVALID, "im.request_required",
                        new Object[0], "请求不能为空");
            }
            if ("WECOM".equals(normalized)) {
                return updateWecomConfiguration(userId, request);
            }
            configDao.lockSelection();
            ImChannelSettingsDO settings = null;
            if (channelSettingsDao != null) {
                if (request.getExpectedVersion() == null) {
                    throw channelVersionConflict();
                }
                settings = channelSettingsDao.findForUpdate(normalized);
                if (settings == null) {
                    channelSettingsDao.insertIfAbsent(normalized, ROBOT_MODE_SPLIT,
                            inheritedSubscription(normalized));
                    settings = channelSettingsDao.findForUpdate(normalized);
                }
                if (request.getExpectedVersion() != settingsVersion(settings)) {
                    throw channelVersionConflict();
                }
            }
            String previousMode = robotMode(normalized, settings);
            String requestedMode = requestedRobotMode(normalized, request, settings);
            String requestedSubscription = requestedChannelSubscription(normalized, request, settings);
            PlatformImChannelConfigDO notifyRow = configDao.findByProviderAndPurpose(
                    normalized, ImChannelPurpose.NOTIFY.name());
            PlatformImChannelConfigDO groupRow = configDao.findByProviderAndPurpose(
                    normalized, ImChannelPurpose.GROUP_CHAT.name());
            if (ROBOT_MODE_COMBINED.equals(requestedMode)) {
                applyCombined(normalized, userId, request, previousMode, requestedSubscription,
                        notifyRow, groupRow);
            } else {
                applySplit(normalized, userId, request, requestedSubscription, notifyRow, groupRow);
            }
            if (channelSettingsDao != null) {
                channelSettingsDao.update(normalized, requestedMode, requestedSubscription);
            }
            log.info("IM channel configuration updated provider={} mode={} subscription={} operatorId={}",
                    normalized, requestedMode, requestedSubscription, userId);
            return buildChannelConfiguration(normalized, loadChannelSettings(normalized));
        } catch (AlreadyLoggedException e) {
            throw e;
        } catch (BizException e) {
            if (isExpected(e)) {
                throw e;
            }
            AlreadyLoggedException safe = ImLogSupport.safeThrowable(e);
            log.error("IM channel configuration update failed provider={} operatorId={}",
                    normalized, userId, safe);
            throw safe;
        } catch (RuntimeException e) {
            AlreadyLoggedException safe = ImLogSupport.safeThrowable(e);
            log.error("IM channel configuration update failed provider={} operatorId={}",
                    normalized, userId, safe);
            throw safe;
        }
    }

    private ImChannelConfigVO buildChannelConfiguration(String provider,
                                                        ImChannelSettingsDO settings) {
        ImChannelConfigVO vo = new ImChannelConfigVO();
        vo.setProvider(provider);
        vo.setSelected(provider.equals(selectedProvider()));
        String mode = robotMode(provider, settings);
        PlatformImChannelConfigDO notifyRow = findNotify(provider);
        String subscription = "WECOM".equals(provider) && notifyRow != null
                ? subscriptionMode(notifyRow) : channelSubscriptionMode(provider, settings);
        vo.setRobotMode(mode);
        vo.setSubscriptionMode(subscription);
        vo.setVersion(settingsVersion(settings));
        vo.setFixedMode("WECOM".equals(provider));
        PlatformImChannelConfigDO groupRow = "WECOM".equals(provider) ? null : findGroupChat(provider);
        vo.setNotify(toBotConfigVO(provider, ImChannelPurpose.NOTIFY.name(), notifyRow, subscription));
        vo.setGroup(toBotConfigVO(provider, ImChannelPurpose.GROUP_CHAT.name(), groupRow, subscription));
        vo.setSavedGroupConfigured(groupRow != null);
        if ("WECOM".equals(provider)) {
            vo.setUnified(toBotConfigVO(provider, ImEffectiveChannelConfig.PURPOSE_UNIFIED,
                    notifyRow, subscription));
        } else if (ROBOT_MODE_COMBINED.equals(mode)) {
            PlatformImChannelConfigDO source = groupRow != null ? groupRow : notifyRow;
            vo.setUnified(toBotConfigVO(provider, ImEffectiveChannelConfig.PURPOSE_UNIFIED,
                    source, subscription));
        }
        vo.setLegacyConflict(hasLegacyConflict(provider, notifyRow, groupRow));
        return vo;
    }

    private ImBotConfigVO toBotConfigVO(String provider, String purpose,
                                        PlatformImChannelConfigDO config, String subscription) {
        ImBotConfigVO bot = new ImBotConfigVO();
        bot.setPurpose(purpose);
        bot.setConfigured(config != null);
        bot.setConfigId(config == null ? null : config.getId());
        bot.setVersion(config == null ? null : config.getVersion());
        bot.setRouteVersion(currentRouteVersion(config));
        bot.setConnectionStatus("NOT_APPLICABLE");
        if (config == null) {
            return bot;
        }
        bot.setEnabled(Integer.valueOf(1).equals(config.getEnabled()));
        bot.setAppKey(config.getAppKey());
        bot.setRobotCode(config.getRobotCode());
        bot.setBaseUrl(config.getBaseUrl());
        ImGroupChatCredentials credentials = credentialsForPurpose(provider, purpose, config);
        bot.setSecretConfigured("WECOM".equals(provider)
                ? credentials != null && hasText(credentials.appSecret()) : hasText(config.getCredentialRef()));
        if (credentials != null) {
            bot.setVerificationTokenConfigured(hasText(credentials.verificationToken()));
            bot.setEncryptKeyConfigured(hasText(credentials.encryptKey()));
        }
        bot.setReady(bot.isEnabled() && isBotComplete(provider, config, subscription, credentials));
        return bot;
    }

    private ImEffectiveChannelConfig.EffectiveBot toEffectiveBot(String provider, String purpose,
                                                                 PlatformImChannelConfigDO config,
                                                                 String subscription) {
        if (config == null) {
            return null;
        }
        ImGroupChatCredentials credentials = credentialsForPurpose(provider, purpose, config);
        return new ImEffectiveChannelConfig.EffectiveBot(purpose, config.getId(),
                config.getAppKey(), config.getRobotCode(), config.getBaseUrl(),
                Integer.valueOf(1).equals(config.getEnabled()),
                isBotComplete(provider, config, subscription, credentials),
                credentials == null ? null : credentials.appSecret(),
                credentials == null ? null : credentials.verificationToken(),
                credentials == null ? null : credentials.encryptKey(),
                config.getCredentialRef(), config.getVersion(), currentRouteVersion(config));
    }

    private ImGroupChatCredentials credentialsForPurpose(String provider, String purpose,
                                                         PlatformImChannelConfigDO config) {
        if (config == null) {
            return null;
        }
        if (ImChannelPurpose.NOTIFY.name().equals(purpose)) {
            return decryptNotifyCredentialsQuietly(config);
        }
        if (ImEffectiveChannelConfig.PURPOSE_UNIFIED.equals(purpose)
                && !ImChannelPurpose.GROUP_CHAT.name().equals(config.getPurpose())) {
            return decryptNotifyCredentialsQuietly(config);
        }
        return decryptGroupChatCredentialsQuietly(config);
    }

    private boolean isBotComplete(String provider, PlatformImChannelConfigDO config,
                                  String subscription, ImGroupChatCredentials credentials) {
        if ("WECOM".equals(provider) && SUBSCRIPTION_MODE_HTTP.equals(subscription)) {
            return isWecomCallbackReady(credentials);
        }
        if (!hasText(config.getAppKey()) || !hasText(config.getCredentialRef())) {
            return false;
        }
        if ("DINGTALK".equals(provider) && !hasText(config.getRobotCode())) {
            return false;
        }
        if (credentials == null || !hasText(credentials.appSecret())) {
            return false;
        }
        return !"FEISHU".equals(provider)
                || !SUBSCRIPTION_MODE_HTTP.equals(subscription)
                || hasText(credentials.verificationToken());
    }

    private void applyCombined(String provider, long userId, UpdateImChannelConfigRequest request,
                               String previousMode, String subscription,
                               PlatformImChannelConfigDO notifyRow,
                               PlatformImChannelConfigDO groupRow) {
        boolean firstCombined = !ROBOT_MODE_COMBINED.equals(previousMode);
        ImBotUpdate update = request.getUnified();
        PlatformImChannelConfigDO source = groupRow != null ? groupRow : notifyRow;
        ImGroupChatCredentials existing = firstCombined ? null
                : credentialsForPurpose(provider, ImChannelPurpose.GROUP_CHAT.name(), source);
        String appKey = draftAppKey(provider, update,
                firstCombined || source == null ? null : source.getAppKey(), firstCombined);
        String robotCode = "DINGTALK".equals(provider)
                ? draftRobotCode(update, firstCombined || source == null ? null : source.getRobotCode(),
                        firstCombined)
                : null;
        String baseUrl = draftBaseUrl(update,
                firstCombined || source == null ? null : source.getBaseUrl());
        boolean enabled = update == null
                ? source != null && Integer.valueOf(1).equals(source.getEnabled())
                : update.isEnabled();
        Identity savedGroup = groupRow == null ? null
                : new Identity(groupRow.getAppKey(), groupRow.getRobotCode());
        Identity desired = new Identity(appKey, robotCode);
        boolean identityChanged = savedGroup != null && !sameIdentity(provider, savedGroup, desired);
        assertGroupChatIdentityAvailable(provider, appKey, robotCode);
        ImGroupChatCredentials merged = mergeDraftCredentials(provider, update, existing,
                firstCombined, identityChanged);
        if (identityChanged && hasText(appKey) && enabled && !hasProvidedSecret(update)) {
            throw BizException.keyed(ErrorCode.PARAM_INVALID,
                    "im.combined_identity_secret_required", new Object[0],
                    "机器人应用已更换，请填写新应用的 Secret");
        }
        validateBot(provider, subscription, enabled, appKey, robotCode, merged);
        confirmGroupImpact(provider, groupRow, identityChanged && hasText(appKey),
                request.isImpactConfirmed());
        if (identityChanged && groupRow != null) {
            markSharedBindingsNeedingRebind(provider, groupRow.getId(), userId);
        }
        boolean keepCredential = !firstCombined && !identityChanged
                && !hasCredentialInput(provider, update);
        writeBotRow(provider, userId, ImChannelPurpose.NOTIFY.name(), appKey, robotCode, baseUrl,
                enabled, merged, subscription, notifyRow, keepCredential);
        writeBotRow(provider, userId, ImChannelPurpose.GROUP_CHAT.name(), appKey, robotCode, baseUrl,
                enabled, merged, subscription, groupRow, keepCredential);
    }

    private void applySplit(String provider, long userId, UpdateImChannelConfigRequest request,
                            String subscription, PlatformImChannelConfigDO notifyRow,
                            PlatformImChannelConfigDO groupRow) {
        BotPlan notifyPlan = planPurpose(provider, ImChannelPurpose.NOTIFY.name(),
                request.getNotify(), subscription, notifyRow, request.isImpactConfirmed());
        BotPlan groupPlan = planPurpose(provider, ImChannelPurpose.GROUP_CHAT.name(),
                request.getGroup(), subscription, groupRow, request.isImpactConfirmed());
        rejectConflictingSharedIdentity(provider, notifyPlan, groupPlan);
        assertSplitInboundIdentityAvailable(provider, notifyPlan, groupPlan);
        if (groupPlan.identityChanged() && groupRow != null) {
            markSharedBindingsNeedingRebind(provider, groupRow.getId(), userId);
        }
        writeBotRow(provider, userId, ImChannelPurpose.NOTIFY.name(), notifyPlan.appKey(),
                notifyPlan.robotCode(), notifyPlan.baseUrl(), notifyPlan.enabled(),
                notifyPlan.credentials(), subscription, notifyRow, notifyPlan.keepCredential());
        writeBotRow(provider, userId, ImChannelPurpose.GROUP_CHAT.name(), groupPlan.appKey(),
                groupPlan.robotCode(), groupPlan.baseUrl(), groupPlan.enabled(),
                groupPlan.credentials(), subscription, groupRow, groupPlan.keepCredential());
    }

    private BotPlan planPurpose(String provider, String purpose, ImBotUpdate update,
                                String subscription, PlatformImChannelConfigDO existing,
                                boolean impactConfirmed) {
        ImGroupChatCredentials existingCredentials = credentialsForPurpose(provider, purpose, existing);
        String appKey = draftAppKey(provider, update,
                existing == null ? null : existing.getAppKey(), false);
        String robotCode = "DINGTALK".equals(provider)
                ? draftRobotCode(update, existing == null ? null : existing.getRobotCode(), false)
                : null;
        String baseUrl = draftBaseUrl(update, existing == null ? null : existing.getBaseUrl());
        boolean enabled = update == null
                ? existing != null && Integer.valueOf(1).equals(existing.getEnabled())
                : update.isEnabled();
        boolean appChanged = existing != null && hasText(appKey)
                && !Objects.equals(existing.getAppKey(), appKey);
        boolean identityChanged = existing != null && !sameIdentity(provider,
                new Identity(existing.getAppKey(), existing.getRobotCode()),
                new Identity(appKey, robotCode));
        ImGroupChatCredentials merged = mergeDraftCredentials(provider, update,
                existingCredentials, false, identityChanged);
        if (appChanged && enabled && !hasProvidedSecret(update)) {
            throw BizException.keyed(ErrorCode.PARAM_INVALID,
                    "im.bot_identity_secret_required", new Object[0],
                    "应用身份已变更，请填写新应用的 Secret");
        }
        if (appChanged && enabled && "FEISHU".equals(provider)
                && SUBSCRIPTION_MODE_HTTP.equals(subscription)
                && !hasText(merged == null ? null : merged.verificationToken())) {
            throw BizException.keyed(ErrorCode.PARAM_INVALID,
                    "im.bot_identity_token_required", new Object[0],
                    "飞书应用身份已变更，请填写新应用的 Verification Token");
        }
        validateBot(provider, subscription, enabled, appKey, robotCode, merged);
        if (ImChannelPurpose.GROUP_CHAT.name().equals(purpose)) {
            confirmGroupImpact(provider, existing, identityChanged && hasText(appKey),
                    impactConfirmed);
        }
        return new BotPlan(appKey, robotCode, baseUrl, enabled, merged, identityChanged,
                !identityChanged && !hasCredentialInput(provider, update));
    }

    private void assertGroupChatIdentityAvailable(String provider, String appKey, String robotCode) {
        if (identityGuard != null) {
            identityGuard.assertGroupChatIdentityAvailable(provider, appKey, robotCode);
        }
    }

    /** A notification app that consumes events is also an inbound owner and must not reuse a LEGACY identity. */
    private void assertSplitInboundIdentityAvailable(String provider, BotPlan notify, BotPlan group) {
        if (identityGuard == null) {
            return;
        }
        if (group != null) {
            identityGuard.assertGroupChatIdentityAvailable(provider, group.appKey(), group.robotCode());
        }
        if ("FEISHU".equals(provider) && notify != null && notify.enabled()) {
            identityGuard.assertGroupChatIdentityAvailable(
                    provider, notify.appKey(), notify.robotCode());
        }
    }

    private void markSharedBindingsNeedingRebind(String provider, Long platformConfigId, long userId) {
        if ("FEISHU".equals(provider) && feishuBindings != null) {
            feishuBindings.markSharedNeedsRebind(platformConfigId, userId);
        } else if ("DINGTALK".equals(provider) && dingtalkBindings != null) {
            dingtalkBindings.markSharedNeedsRebind(platformConfigId, userId);
        }
    }

    /** The same effective identity must use the same credentials; never silently pick one secret. */
    private void rejectConflictingSharedIdentity(String provider, BotPlan notify, BotPlan group) {
        if (notify == null || group == null || !notify.enabled() || !group.enabled()) {
            return;
        }
        Identity notifyIdentity = new Identity(notify.appKey(), notify.robotCode());
        Identity groupIdentity = new Identity(group.appKey(), group.robotCode());
        if (!sameIdentity(provider, notifyIdentity, groupIdentity)) {
            return;
        }
        ImGroupChatCredentials first = notify.credentials();
        ImGroupChatCredentials second = group.credentials();
        if (first == null || second == null) {
            return;
        }
        if (!Objects.equals(first.appSecret(), second.appSecret())
                || !Objects.equals(first.verificationToken(), second.verificationToken())
                || !Objects.equals(first.encryptKey(), second.encryptKey())) {
            throw BizException.keyed(ErrorCode.PARAM_INVALID,
                    "im.split_shared_identity_conflict", new Object[0],
                    "通知与群聊使用同一应用身份时必须使用一致的凭据");
        }
    }

    private void validateBot(String provider, String subscription, boolean enabled, String appKey,
                             String robotCode, ImGroupChatCredentials credentials) {
        if (!enabled) {
            return;
        }
        if (!hasText(appKey)) {
            throw BizException.keyed(ErrorCode.PARAM_INVALID, "im.bot_app_key_required",
                    new Object[0], "启用机器人前请填写应用标识");
        }
        if ("DINGTALK".equals(provider) && !hasText(robotCode)) {
            throw BizException.keyed(ErrorCode.PARAM_INVALID, "im.bot_robot_code_required",
                    new Object[0], "启用机器人前请填写 RobotCode");
        }
        if (credentials == null || !hasText(credentials.appSecret())) {
            throw BizException.keyed(ErrorCode.PARAM_INVALID, "im.bot_secret_required",
                    new Object[0], "启用或更换应用身份时，请填写新的 Secret");
        }
        if ("FEISHU".equals(provider) && SUBSCRIPTION_MODE_HTTP.equals(subscription)
                && !hasText(credentials.verificationToken())) {
            throw BizException.keyed(ErrorCode.PARAM_INVALID, "im.bot_token_required",
                    new Object[0], "HTTP 模式启用或更换应用时，请填写 Verification Token");
        }
    }

    private void confirmGroupImpact(String provider, PlatformImChannelConfigDO groupRow,
                                    boolean identityChanged, boolean impactConfirmed) {
        if (!identityChanged || groupRow == null) {
            return;
        }
        if (sharedBindingCount(provider, groupRow.getId()) > 0 && !impactConfirmed) {
            throw BizException.keyed(ErrorCode.CONFLICT, "im.impact_confirmation_required",
                    new Object[0], "机器人应用已更换，请先确认群聊绑定影响");
        }
    }

    private void writeBotRow(String provider, long userId, String purpose, String appKey,
                             String robotCode, String baseUrl, boolean enabled,
                             ImGroupChatCredentials credentials, String subscription,
                             PlatformImChannelConfigDO existing, boolean keepCredential) {
        PlatformImChannelConfigDO next = new PlatformImChannelConfigDO();
        next.setProvider(provider);
        next.setPurpose(purpose);
        next.setSubscriptionMode(subscription);
        next.setEnabled(enabled ? 1 : 0);
        next.setRouteVersion(nextRouteVersion(existing, enabled, appKey, robotCode));
        next.setAppKey(appKey);
        next.setRobotCode(robotCode);
        next.setBaseUrl(baseUrl);
        next.setCreatorId(userId);
        next.setModifierId(userId);
        if (keepCredential) {
            next.setCredentialRef(null);
            configDao.upsert(next);
            return;
        }
        next.setCredentialRef(credentials == null || credentials.isEmpty() ? null
                : normalizeCredentialRef(secretCrypto.encrypt(credentials.toJson(objectMapper))));
        configDao.upsertExplicit(next);
    }

    private ImGroupChatCredentials mergeDraftCredentials(String provider, ImBotUpdate update,
                                                         ImGroupChatCredentials existing,
                                                         boolean firstCombined,
                                                         boolean identityChanged) {
        String secret = update == null ? null
                : normalizeLength(update.getAppSecret(), 1024, "appSecret");
        boolean supportsCallback = "FEISHU".equals(provider) || "WECOM".equals(provider);
        String token = supportsCallback && update != null
                ? normalizeLength(update.getVerificationToken(), 512, "verificationToken") : null;
        String encrypt = supportsCallback && update != null
                ? normalizeLength(update.getEncryptKey(), 512, "encryptKey") : null;
        boolean clearEncrypt = update != null && update.isClearEncryptKey();
        if (firstCombined) {
            return new ImGroupChatCredentials(secret, token, encrypt);
        }
        ImGroupChatCredentials base = existing == null
                ? new ImGroupChatCredentials(null, null, null) : existing;
        if (identityChanged) {
            // A different application never inherits the old credentials: a stale secret or token
            // would otherwise let a later enable pass completeness checks.
            return new ImGroupChatCredentials(secret, token,
                    clearEncrypt ? null : encrypt);
        }
        return new ImGroupChatCredentials(
                secret != null ? secret : base.appSecret(),
                token != null ? token : base.verificationToken(),
                clearEncrypt ? null : (encrypt != null ? encrypt : base.encryptKey()));
    }

    private String draftAppKey(String provider, ImBotUpdate update, String existing,
                               boolean firstCombined) {
        if (update == null) {
            return firstCombined ? null : existing;
        }
        String value = trimToNull(update.getAppKey());
        if (value == null) {
            value = trimToNull(update.getAppId());
        }
        if (value == null) {
            return firstCombined ? null : existing;
        }
        value = normalizeLength(value, 128, "appKey");
        if ("FEISHU".equals(provider) && !FEISHU_APP_ID.matcher(value).matches()) {
            throw BizException.keyed(ErrorCode.PARAM_INVALID, "im.feishu_app_id_invalid",
                    new Object[0], "飞书 appId 格式不正确");
        }
        return value;
    }

    private static String draftRobotCode(ImBotUpdate update, String existing, boolean firstCombined) {
        if (update == null) {
            return firstCombined ? null : existing;
        }
        String value = normalizeLength(update.getRobotCode(), 128, "robotCode");
        return value == null ? (firstCombined ? null : existing) : value;
    }

    private static String draftBaseUrl(ImBotUpdate update, String existing) {
        if (update == null || update.getBaseUrl() == null) {
            return existing;
        }
        return normalizeHttpsUrl(update.getBaseUrl());
    }

    private static boolean hasProvidedSecret(ImBotUpdate update) {
        return update != null && hasText(trimToNull(update.getAppSecret()));
    }

    private static boolean hasCredentialInput(String provider, ImBotUpdate update) {
        if (update == null) {
            return false;
        }
        if (hasProvidedSecret(update)) {
            return true;
        }
        return ("FEISHU".equals(provider) || "WECOM".equals(provider))
                && (hasText(trimToNull(update.getVerificationToken()))
                || hasText(trimToNull(update.getEncryptKey())) || update.isClearEncryptKey());
    }

    private Identity desiredGroupIdentity(String provider, String mode,
                                          UpdateImChannelConfigRequest request, Identity current) {
        ImBotUpdate draft = ROBOT_MODE_COMBINED.equals(mode)
                ? (request == null ? null : request.getUnified())
                : (request == null ? null : request.getGroup());
        String appKey = draft == null ? null : trimToNull(draft.getAppKey());
        if (appKey == null && draft != null) {
            appKey = trimToNull(draft.getAppId());
        }
        String robotCode = "DINGTALK".equals(provider) && draft != null
                ? trimToNull(draft.getRobotCode()) : null;
        if (appKey == null && current != null) {
            appKey = current.appKey();
        }
        if ("DINGTALK".equals(provider) && robotCode == null && current != null) {
            robotCode = current.robotCode();
        }
        return new Identity(appKey, robotCode);
    }

    private static boolean sameIdentity(String provider, Identity first, Identity second) {
        if (first == null || second == null) {
            return false;
        }
        if (!Objects.equals(trimToNull(first.appKey()), trimToNull(second.appKey()))) {
            return false;
        }
        return !"DINGTALK".equals(provider)
                || Objects.equals(trimToNull(first.robotCode()), trimToNull(second.robotCode()));
    }

    private boolean hasLegacyConflict(String provider, PlatformImChannelConfigDO notifyRow,
                                      PlatformImChannelConfigDO groupRow) {
        if (notifyRow == null || groupRow == null) {
            return false;
        }
        if (!sameIdentity(provider,
                new Identity(notifyRow.getAppKey(), notifyRow.getRobotCode()),
                new Identity(groupRow.getAppKey(), groupRow.getRobotCode()))) {
            return false;
        }
        ImGroupChatCredentials notify = decryptNotifyCredentialsQuietly(notifyRow);
        ImGroupChatCredentials group = decryptGroupChatCredentialsQuietly(groupRow);
        if (notify == null || group == null) {
            return false;
        }
        return !Objects.equals(notify.appSecret(), group.appSecret())
                || !Objects.equals(notify.verificationToken(), group.verificationToken())
                || !Objects.equals(notify.encryptKey(), group.encryptKey());
    }

    private int sharedBindingCount(String provider, Long platformConfigId) {
        if (platformConfigId == null) {
            return 0;
        }
        long count = 0L;
        if ("FEISHU".equals(provider) && feishuBindings != null) {
            count = feishuBindings.countSharedByConfig(platformConfigId);
        } else if ("DINGTALK".equals(provider) && dingtalkBindings != null) {
            count = dingtalkBindings.countSharedByConfig(platformConfigId);
        }
        return count > Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) count;
    }

    private ImChannelConfigVO updateWecomConfiguration(long userId,
                                                       UpdateImChannelConfigRequest request) {
        String provider = "WECOM";
        if (channelSettingsDao != null && request.getExpectedVersion() == null) {
            throw channelVersionConflict();
        }
        String requestedMode = trimToNull(request.getRobotMode());
        if (requestedMode != null && !ROBOT_MODE_COMBINED.equalsIgnoreCase(requestedMode)) {
            throw BizException.keyed(ErrorCode.PARAM_INVALID, "im.robot_mode_invalid",
                    new Object[0], "企业微信固定为统一机器人模式");
        }
        ImBotUpdate bot = request.getUnified() != null ? request.getUnified() : request.getNotify();
        saveWecom(userId, bot, request, null);
        return buildChannelConfiguration(provider, loadChannelSettings(provider));
    }

    private ImChannelSettingsDO loadChannelSettings(String provider) {
        return channelSettingsDao == null ? null : channelSettingsDao.find(provider);
    }

    private String robotMode(String provider, ImChannelSettingsDO settings) {
        if ("WECOM".equals(provider)) {
            return ROBOT_MODE_COMBINED;
        }
        if (settings != null && ROBOT_MODE_COMBINED.equalsIgnoreCase(settings.getRobotMode())) {
            return ROBOT_MODE_COMBINED;
        }
        return ROBOT_MODE_SPLIT;
    }

    private String channelSubscriptionMode(String provider, ImChannelSettingsDO settings) {
        if ("WECOM".equals(provider)) {
            return settings != null && SUBSCRIPTION_MODE_HTTP.equalsIgnoreCase(settings.getSubscriptionMode())
                    ? SUBSCRIPTION_MODE_HTTP : SUBSCRIPTION_MODE_LONG_CONNECTION;
        }
        if (!"FEISHU".equals(provider)) {
            return SUBSCRIPTION_MODE_HTTP;
        }
        if (settings != null && hasText(settings.getSubscriptionMode())) {
            return SUBSCRIPTION_MODE_LONG_CONNECTION.equalsIgnoreCase(settings.getSubscriptionMode())
                    ? SUBSCRIPTION_MODE_LONG_CONNECTION : SUBSCRIPTION_MODE_HTTP;
        }
        return subscriptionMode(findGroupChat(provider));
    }

    private String inheritedSubscription(String provider) {
        return channelSubscriptionMode(provider, null);
    }

    private String requestedRobotMode(String provider, UpdateImChannelConfigRequest request,
                                      ImChannelSettingsDO settings) {
        if ("WECOM".equals(provider)) {
            return ROBOT_MODE_COMBINED;
        }
        String requested = request == null ? null : trimToNull(request.getRobotMode());
        if (requested == null) {
            return robotMode(provider, settings);
        }
        String mode = requested.toUpperCase(Locale.ROOT);
        if (!ROBOT_MODE_COMBINED.equals(mode) && !ROBOT_MODE_SPLIT.equals(mode)) {
            throw BizException.keyed(ErrorCode.PARAM_INVALID, "im.robot_mode_invalid",
                    new Object[0], "机器人模式取值不合法");
        }
        return mode;
    }

    private String requestedChannelSubscription(String provider, UpdateImChannelConfigRequest request,
                                                ImChannelSettingsDO settings) {
        if (!"FEISHU".equals(provider)) {
            return channelSubscriptionMode(provider, settings);
        }
        String requested = request == null ? null : trimToNull(request.getSubscriptionMode());
        if (requested == null) {
            return channelSubscriptionMode(provider, settings);
        }
        String mode = requested.toUpperCase(Locale.ROOT);
        if (!SUBSCRIPTION_MODE_HTTP.equals(mode)
                && !SUBSCRIPTION_MODE_LONG_CONNECTION.equals(mode)) {
            throw BizException.keyed(ErrorCode.PARAM_INVALID, "im.subscription_mode_invalid",
                    new Object[0], "事件订阅方式取值不合法");
        }
        return mode;
    }

    private static int settingsVersion(ImChannelSettingsDO settings) {
        return settings == null || settings.getVersion() == null ? 0 : settings.getVersion();
    }

    private static BizException channelVersionConflict() {
        return BizException.keyed(ErrorCode.CONFLICT, "im.channel_version_conflict",
                new Object[0], "渠道配置已被修改，请刷新后重试");
    }

    /** A channel saved through the atomic configuration API rejects legacy single-purpose writes. */
    private void assertLegacyWritesAllowed(String provider) {
        if (channelSettingsDao == null || "WECOM".equals(provider)) {
            return;
        }
        ImChannelSettingsDO settings = channelSettingsDao.find(provider);
        if (settings == null) {
            return;
        }
        boolean explicitlySaved = Integer.valueOf(1).equals(settings.getExplicitSaved())
                || ROBOT_MODE_COMBINED.equals(robotMode(provider, settings));
        if (explicitlySaved) {
            throw BizException.keyed(ErrorCode.CONFLICT, "im.channel_new_configuration_required",
                    new Object[0], "该渠道已使用统一机器人配置，请刷新页面后通过新入口保存");
        }
    }

    /** Legacy endpoint writes still advance the channel version so newer drafts conflict. */
    private void recordLegacyChannelWrite(String provider) {
        if (channelSettingsDao == null) {
            return;
        }
        String subscription = "FEISHU".equals(provider) ? subscriptionMode(findGroupChat(provider))
                : SUBSCRIPTION_MODE_HTTP;
        channelSettingsDao.insertIfAbsent(provider, ROBOT_MODE_SPLIT, subscription);
        channelSettingsDao.incrementVersion(provider);
    }

    public String selectedProvider() {
        String selected = configDao.selectedProvider();
        return selected == null ? "DINGTALK" : ImProviderType.normalize(selected);
    }

    public String selectedProviderOrNull() {
        String selected = configDao.selectedProvider();
        return selected == null || selected.isBlank() ? null
                : ImProviderType.normalize(selected);
    }

    public PlatformImSelectionVO selection() {
        ImSelectionDO row = configDao.selection();
        if (row == null) {
            PlatformImSelectionVO vo = new PlatformImSelectionVO();
            vo.setProvider(selectedProvider());
            return vo;
        }
        return toSelectionVO(row);
    }

    public long selectionGeneration() {
        ImSelectionDO row = configDao.selection();
        return row == null || row.getGeneration() == null ? 0 : row.getGeneration();
    }

    public Date selectionActivatedAt() {
        ImSelectionDO row = configDao.selection();
        return row == null ? null : row.getActivatedAt();
    }

    public ImSelectionDO lockSelection() {
        return configDao.lockSelection();
    }

    public void requireSelected(String provider) {
        if (!selectedProvider().equals(ImProviderType.normalize(provider))) {
            throw BizException.keyed(ErrorCode.PARAM_INVALID, "im.channel_selected_required", new Object[0], "请使用平台当前选择的 IM 渠道");
        }
    }

    @Transactional
    public PlatformImChannelConfigVO update(long userId, String provider, UpdateDingTalkChannelRequest request) {
        provider = ImProviderType.normalize(provider);
        if ("WECOM".equals(provider)) {
            return updateWecom(userId, request);
        }
        try {
            if (request == null) {
                throw BizException.keyed(ErrorCode.PARAM_INVALID, "im.request_required", new Object[0], "请求不能为空");
            }
            assertLegacyWritesAllowed(provider);
            String appKey = normalizeLength(request.getAppKey(), 128, "appKey");
            String appSecret = normalizeLength(request.getAppSecret(), 1024, "appSecret");
            String robotCode = normalizeLength(request.getRobotCode(), 128, "robotCode");
            String baseUrl = normalizeHttpsUrl(request.getBaseUrl());
            boolean enabled = request.isEnabled();
            String credentialRef = appSecret == null ? null
                    : normalizeCredentialRef(secretCrypto.encrypt(appSecret));

            configDao.lockSelection();
            PlatformImChannelConfigDO existing = configDao.findByProviderAndPurpose(
                    provider, ImChannelPurpose.NOTIFY.name());

            PlatformImChannelConfigDO next = new PlatformImChannelConfigDO();
            next.setProvider(provider);
            next.setPurpose(ImChannelPurpose.NOTIFY.name());
            next.setEnabled(enabled ? 1 : 0);
            next.setRouteVersion(nextRouteVersion(existing, enabled, appKey, robotCode));
            next.setAppKey(appKey);
            next.setCredentialRef(credentialRef);
            next.setRobotCode(robotCode);
            next.setBaseUrl(baseUrl);
            next.setCreatorId(userId);
            next.setModifierId(userId);
            configDao.upsert(next);
            PlatformImChannelConfigDO saved = configDao.findByProviderAndPurpose(
                    provider, ImChannelPurpose.NOTIFY.name());
            PlatformImChannelConfigDO effective = saved == null ? next : saved;
            if (effective.getEnabled() == 1 && !isNotifyComplete(effective)) {
                throw new BizException(ErrorCode.IM_CHANNEL_NOT_READY);
            }
            configDao.disableOthers(provider, ImChannelPurpose.NOTIFY.name(), userId);
            if (!provider.equals(selectedProviderOrNull())) {
                configDao.switchProvider(provider);
            } else {
                configDao.selectProvider(provider);
            }
            boolean secretConfigured = hasText(effective.getCredentialRef());
            recordLegacyChannelWrite(provider);
            log.info("IM notification platform config updated provider={} enabled={} secretConfigured={} operatorId={}",
                    provider, effective.getEnabled() == 1, secretConfigured, userId);
            PlatformImChannelConfigVO vo = toVO(effective);
            vo.setSelected(true);
            return vo;
        } catch (AlreadyLoggedException e) {
            throw e;
        } catch (BizException e) {
            if (isExpected(e)) {
                throw e;
            }
            AlreadyLoggedException safe = ImLogSupport.safeThrowable(e);
            log.error("IM notification platform config update failed provider={} operatorId={}",
                    provider, userId, safe);
            throw safe;
        } catch (RuntimeException e) {
            AlreadyLoggedException safe = ImLogSupport.safeThrowable(e);
            log.error("IM notification platform config update failed provider={} operatorId={}",
                    provider, userId, safe);
            throw safe;
        }
    }

    @Transactional
    public PlatformImSelectionVO selectProvider(long userId, String provider,
                                                Long expectedGeneration) {
        String normalized = ImProviderType.normalize(provider);
        try {
            ImSelectionDO current = configDao.lockSelection();
            long generation = current == null || current.getGeneration() == null
                    ? 0 : current.getGeneration();
            if (expectedGeneration != null && expectedGeneration != generation) {
                throw BizException.keyed(ErrorCode.CONFLICT,
                        "im.selection_generation_conflict", new Object[0],
                        "IM 渠道选择已被修改，请刷新后重试");
            }
            String currentProvider = current == null ? null : current.getProvider();
            if (!normalized.equals(currentProvider)) {
                configDao.disableOthers(normalized, ImChannelPurpose.NOTIFY.name(), userId);
                configDao.switchProvider(normalized);
                current = configDao.selection();
                log.info("IM channel selection switched provider={} generation={} operatorId={}",
                        normalized, current == null ? null : current.getGeneration(), userId);
            } else {
                configDao.selectProvider(normalized);
            }
            if (current == null) {
                PlatformImSelectionVO vo = new PlatformImSelectionVO();
                vo.setProvider(normalized);
                vo.setGeneration(generation);
                return vo;
            }
            return toSelectionVO(current);
        } catch (AlreadyLoggedException e) {
            throw e;
        } catch (BizException e) {
            if (isExpected(e)) {
                throw e;
            }
            AlreadyLoggedException safe = ImLogSupport.safeThrowable(e);
            log.error("IM channel selection update failed provider={} operatorId={}",
                    normalized, userId, safe);
            throw safe;
        } catch (RuntimeException e) {
            AlreadyLoggedException safe = ImLogSupport.safeThrowable(e);
            log.error("IM channel selection update failed provider={} operatorId={}",
                    normalized, userId, safe);
            throw safe;
        }
    }

    public GroupChatConfigVO groupChat(String provider) {
        String normalized = ImProviderType.normalize(provider);
        try {
            PlatformImChannelConfigDO config = "WECOM".equals(normalized)
                    ? findNotify(normalized) : findGroupChat(normalized);
            GroupChatConfigVO vo = toGroupChatVO(normalized, config);
            vo.setSelected(normalized.equals(selectedProvider()));
            ImSelectionDO selection = configDao.selection();
            vo.setSelectionGeneration(selection == null || selection.getGeneration() == null
                    ? 0 : selection.getGeneration());
            return vo;
        } catch (AlreadyLoggedException e) {
            throw e;
        } catch (BizException e) {
            if (isExpected(e)) {
                throw e;
            }
            AlreadyLoggedException safe = ImLogSupport.safeThrowable(e);
            log.error("IM group-chat platform config read failed provider={}", normalized, safe);
            throw safe;
        } catch (RuntimeException e) {
            AlreadyLoggedException safe = ImLogSupport.safeThrowable(e);
            log.error("IM group-chat platform config read failed provider={}", normalized, safe);
            throw safe;
        }
    }

    @Transactional
    public GroupChatConfigVO updateGroupChat(long userId, String provider,
                                             UpdateGroupChatConfigRequest request) {
        String normalized = ImProviderType.normalize(provider);
        try {
            if (request == null) {
                throw BizException.keyed(ErrorCode.PARAM_INVALID,
                        "im.request_required", new Object[0], "请求不能为空");
            }
            if ("WECOM".equals(normalized)) {
                ImBotUpdate bot = new ImBotUpdate();
                bot.setAppKey(request.getAppKey());
                bot.setAppSecret(request.getAppSecret());
                bot.setEnabled(request.isEnabled());
                PlatformImChannelConfigDO saved = saveWecom(userId, bot, null, request.getVersion());
                GroupChatConfigVO vo = toGroupChatVO(normalized, saved);
                vo.setSelected(true);
                vo.setSelectionGeneration(selectionGeneration());
                return vo;
            }
            assertLegacyWritesAllowed(normalized);
            configDao.lockSelection();
            PlatformImChannelConfigDO existing = configDao.findByProviderAndPurpose(
                    normalized, ImChannelPurpose.GROUP_CHAT.name());
            if (request.getVersion() != null && existing != null
                    && !request.getVersion().equals(existing.getVersion())) {
                throw BizException.keyed(ErrorCode.CONFLICT,
                        "im.channel_version_conflict", new Object[0],
                        "群聊机器人配置已被修改，请刷新后重试");
            }

            Identity identity = resolveIdentity(normalized, request, existing);
            if (identityGuard != null) {
                identityGuard.assertGroupChatIdentityAvailable(
                        normalized, identity.appKey(), identity.robotCode());
            }

            boolean identityChanged = identityDiffers(existing, identity);
            boolean newApplication = identityChanged
                    && !Objects.equals(existing.getAppKey(), identity.appKey());
            String subscriptionMode = normalizeSubscriptionMode(normalized, request, existing);
            String appSecret = normalizeLength(request.getAppSecret(), 1024, "appSecret");
            String verificationToken = normalizeLength(
                    request.getVerificationToken(), 512, "verificationToken");
            String encryptKey = normalizeLength(request.getEncryptKey(), 512, "encryptKey");
            String baseUrl = normalizeHttpsUrl(request.getBaseUrl());
            if (newApplication) {
                // A new application never inherits the previous application's credentials.
                requireNewApplicationCredentials(normalized, subscriptionMode, appSecret,
                        verificationToken);
            }
            // A new application never needs the old bundle: an unreadable old secret must not block
            // replacing the identity, because the request already carries the new credentials.
            ImGroupChatCredentials currentCredentials = existing == null || newApplication
                    ? null : decryptGroupChatCredentials(existing);
            boolean credentialsChanged = appSecret != null || verificationToken != null
                    || encryptKey != null || request.isClearEncryptKey();
            ImGroupChatCredentials merged = newApplication
                    ? new ImGroupChatCredentials(appSecret,
                            "FEISHU".equals(normalized) ? verificationToken : null,
                            "FEISHU".equals(normalized) ? encryptKey : null)
                    : mergeCredentials(currentCredentials, normalized,
                            appSecret, verificationToken, encryptKey, request.isClearEncryptKey());
            String credentialRef = (credentialsChanged || newApplication) && !merged.isEmpty()
                    ? normalizeCredentialRef(secretCrypto.encrypt(merged.toJson(objectMapper)))
                    : null;

            boolean enabled = request.isEnabled();
            PlatformImChannelConfigDO next = new PlatformImChannelConfigDO();
            next.setProvider(normalized);
            next.setPurpose(ImChannelPurpose.GROUP_CHAT.name());
            next.setSubscriptionMode(subscriptionMode);
            next.setEnabled(enabled ? 1 : 0);
            next.setRouteVersion(groupChatRouteVersion(existing, enabled,
                    identity.appKey(), identity.robotCode()));
            next.setAppKey(identity.appKey());
            next.setRobotCode(identity.robotCode());
            next.setBaseUrl(baseUrl);
            next.setCredentialRef(credentialRef);
            next.setCreatorId(userId);
            next.setModifierId(userId);
            configDao.upsert(next);
            PlatformImChannelConfigDO saved = configDao.findByProviderAndPurpose(
                    normalized, ImChannelPurpose.GROUP_CHAT.name());
            PlatformImChannelConfigDO effective = saved == null ? next : saved;
            if (effective.getEnabled() == 1 && !isGroupChatReadyConfig(effective)) {
                throw new BizException(ErrorCode.IM_CHANNEL_NOT_READY);
            }
            log.info("IM group-chat platform config updated provider={} enabled={} operatorId={}",
                    normalized, effective.getEnabled() == 1, userId);
            recordLegacyChannelWrite(normalized);
            if (identityChanged && existing != null) {
                markSharedBindingsNeedingRebind(normalized, existing.getId(), userId);
            }
            GroupChatConfigVO vo = toGroupChatVO(normalized, effective);
            vo.setSelected(normalized.equals(selectedProvider()));
            ImSelectionDO selection = configDao.selection();
            vo.setSelectionGeneration(selection == null || selection.getGeneration() == null
                    ? 0 : selection.getGeneration());
            return vo;
        } catch (AlreadyLoggedException e) {
            throw e;
        } catch (BizException e) {
            if (isExpected(e)) {
                throw e;
            }
            AlreadyLoggedException safe = ImLogSupport.safeThrowable(e);
            log.error("IM group-chat platform config update failed provider={} operatorId={}",
                    normalized, userId, safe);
            throw safe;
        } catch (RuntimeException e) {
            AlreadyLoggedException safe = ImLogSupport.safeThrowable(e);
            log.error("IM group-chat platform config update failed provider={} operatorId={}",
                    normalized, userId, safe);
            throw safe;
        }
    }

    public PlatformImChannelConfigDO findEnabled(String provider) {
        String normalizedProvider = ImProviderType.normalize(provider);
        try {
            if (!selectedProvider().equals(normalizedProvider)) return null;
            PlatformImChannelConfigDO config = configDao.findByProviderAndPurpose(
                    normalizedProvider, ImChannelPurpose.NOTIFY.name());
            return config != null && Integer.valueOf(1).equals(config.getEnabled()) ? config : null;
        } catch (AlreadyLoggedException e) {
            throw e;
        } catch (BizException e) {
            AlreadyLoggedException safe = ImLogSupport.safeThrowable(e);
            log.error("IM notification platform config read failed provider={}",
                    normalizedProvider, safe);
            throw safe;
        } catch (RuntimeException e) {
            AlreadyLoggedException safe = ImLogSupport.safeThrowable(e);
            log.error("IM notification platform config read failed provider={}",
                    normalizedProvider, safe);
            throw safe;
        }
    }

    public PlatformImChannelConfigDO findGroupChat(String provider) {
        return configDao.findByProviderAndPurpose(
                ImProviderType.normalize(provider), ImChannelPurpose.GROUP_CHAT.name());
    }

    /** The notification row; WeCom uses it as the single group-chat and notification credential. */
    public PlatformImChannelConfigDO findNotify(String provider) {
        return configDao.findByProviderAndPurpose(
                ImProviderType.normalize(provider), ImChannelPurpose.NOTIFY.name());
    }

    public PlatformImChannelConfigDO findGroupChatById(Long id) {
        if (id == null) {
            return null;
        }
        PlatformImChannelConfigDO config = configDao.findById(id);
        return config != null && ImChannelPurpose.GROUP_CHAT.name().equals(config.getPurpose())
                ? config : null;
    }

    /**
     * Locking read for the delivery window: the sender keeps this row locked until the external
     * call ends, so a concurrent identity change waits (bounded) instead of splitting the send.
     */
    public PlatformImChannelConfigDO lockGroupChatForDelivery(String provider) {
        return configDao.lockGroupChatConfig(ImProviderType.normalize(provider),
                ImChannelPurpose.GROUP_CHAT.name());
    }

    /** WeCom delivery fences the single shared notification row instead of a group-chat row. */
    public PlatformImChannelConfigDO lockNotifyForDelivery(String provider) {
        return configDao.lockGroupChatConfig(ImProviderType.normalize(provider),
                ImChannelPurpose.NOTIFY.name());
    }

    public boolean isGroupChatEnabled(String provider) {
        PlatformImChannelConfigDO config = "WECOM".equals(ImProviderType.normalize(provider))
                ? findNotify(provider) : findGroupChat(provider);
        return config != null && Integer.valueOf(1).equals(config.getEnabled());
    }

    public boolean isGroupChatReady(String provider) {
        if ("WECOM".equals(ImProviderType.normalize(provider))) {
            PlatformImChannelConfigDO config = findEnabled(provider);
            return config != null && (isLongConnection(config) ? isNotifyComplete(config)
                    : isWecomCallbackReady(decryptNotifyCredentialsQuietly(config)));
        }
        PlatformImChannelConfigDO config = findGroupChat(provider);
        return config != null && Integer.valueOf(1).equals(config.getEnabled())
                && isGroupChatReadyConfig(config);
    }

    public String decryptSecret(PlatformImChannelConfigDO config) {
        if (config == null || !hasText(config.getCredentialRef())) {
            return null;
        }
        String provider = config.getProvider() == null ? "UNKNOWN" : config.getProvider();
        try {
            return secretCrypto.decrypt(config.getCredentialRef());
        } catch (AlreadyLoggedException e) {
            throw e;
        } catch (BizException e) {
            AlreadyLoggedException safe = ImLogSupport.safeThrowable(e);
            log.error("IM notification platform config decrypt failed provider={}",
                    provider, safe);
            throw safe;
        } catch (RuntimeException e) {
            AlreadyLoggedException safe = ImLogSupport.safeThrowable(e);
            log.error("IM notification platform config decrypt failed provider={}",
                    provider, safe);
            throw safe;
        }
    }

    /**
     * Notification credentials can be the historical raw secret or the versioned bundle written by
     * the atomic channel save. Both formats are read through one place; a raw secret simply has no
     * callback token.
     */
    public ImGroupChatCredentials decryptNotifyCredentials(PlatformImChannelConfigDO config) {
        if (config == null || !hasText(config.getCredentialRef())) {
            return null;
        }
        String raw = decryptSecret(config);
        if (raw == null) {
            return null;
        }
        ImGroupChatCredentials bundle = parseCredentialBundle(raw);
        return bundle != null ? bundle : new ImGroupChatCredentials(raw, null, null);
    }

    private ImGroupChatCredentials decryptNotifyCredentialsQuietly(PlatformImChannelConfigDO config) {
        try {
            return decryptNotifyCredentials(config);
        } catch (RuntimeException e) {
            return null;
        }
    }

    private ImGroupChatCredentials parseCredentialBundle(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return ImGroupChatCredentials.parse(objectMapper, raw);
        } catch (RuntimeException e) {
            return null;
        }
    }

    public PlatformImChannelConfigDO findChannelConfigById(Long id) {
        return id == null ? null : configDao.findById(id);
    }

    public ImGroupChatCredentials decryptGroupChatCredentials(PlatformImChannelConfigDO config) {
        if (config == null || !hasText(config.getCredentialRef())) {
            return null;
        }
        String provider = config.getProvider() == null ? "UNKNOWN" : config.getProvider();
        try {
            return ImGroupChatCredentials.parse(
                    objectMapper, secretCrypto.decrypt(config.getCredentialRef()));
        } catch (AlreadyLoggedException e) {
            throw e;
        } catch (BizException e) {
            throw e;
        } catch (RuntimeException e) {
            AlreadyLoggedException safe = ImLogSupport.safeThrowable(e);
            log.error("IM group-chat platform config decrypt failed provider={}",
                    provider, safe);
            throw safe;
        }
    }

    public boolean isReady(String provider) {
        PlatformImChannelConfigDO config = findEnabled(provider);
        return config != null && (!"WECOM".equals(config.getProvider()) || isLongConnection(config))
                && isNotifyComplete(config);
    }

    static boolean isWecomCallbackReady(ImGroupChatCredentials credentials) {
        if (credentials == null || !hasText(credentials.verificationToken()) || !hasText(credentials.encryptKey())) {
            return false;
        }
        try {
            new WecomCallbackCrypto(credentials.verificationToken(), credentials.encryptKey());
            return true;
        } catch (IllegalArgumentException invalid) {
            return false;
        }
    }

    private Identity resolveIdentity(String provider, UpdateGroupChatConfigRequest request,
                                     PlatformImChannelConfigDO existing) {
        String appKey;
        String robotCode;
        if ("FEISHU".equals(provider)) {
            appKey = normalizeLength(request.getAppId(), 128, "appId");
            if (appKey == null) {
                appKey = normalizeLength(request.getAppKey(), 128, "appId");
            }
            if (appKey != null && !FEISHU_APP_ID.matcher(appKey).matches()) {
                throw BizException.keyed(ErrorCode.PARAM_INVALID,
                        "im.feishu_app_id_invalid", new Object[0],
                        "飞书 appId 格式不正确");
            }
            robotCode = null;
        } else {
            appKey = normalizeLength(request.getAppKey(), 128, "appKey");
            robotCode = normalizeLength(request.getRobotCode(), 128, "robotCode");
        }
        if (existing != null) {
            if (appKey == null) {
                appKey = existing.getAppKey();
            }
            if (robotCode == null && "DINGTALK".equals(provider)) {
                robotCode = existing.getRobotCode();
            }
        }
        return new Identity(appKey, robotCode);
    }

    /** True when the stored application identity changes; the caller must treat it as a new app. */
    private static boolean identityDiffers(PlatformImChannelConfigDO existing, Identity identity) {
        if (existing == null) {
            return false;
        }
        return !Objects.equals(existing.getAppKey(), identity.appKey())
                || !Objects.equals(existing.getRobotCode(), identity.robotCode());
    }

    private static void requireNewApplicationCredentials(String provider, String subscriptionMode,
                                                         String appSecret, String verificationToken) {
        if (!hasText(appSecret)) {
            throw BizException.keyed(ErrorCode.PARAM_INVALID,
                    "im.group_chat_new_app_secret_required", new Object[0],
                    "应用身份已变更，请填写新应用的 AppSecret");
        }
        if ("FEISHU".equals(provider) && SUBSCRIPTION_MODE_HTTP.equals(subscriptionMode)
                && !hasText(verificationToken)) {
            throw BizException.keyed(ErrorCode.PARAM_INVALID,
                    "im.group_chat_new_app_token_required", new Object[0],
                    "飞书应用身份已变更，请填写新应用的 Verification Token");
        }
    }

    /**
     * The subscription mode only applies to the Feishu shared group chat. A missing request value
     * keeps the stored mode so an upgraded client never silently changes a running channel.
     */
    private static String normalizeSubscriptionMode(String provider,
                                                    UpdateGroupChatConfigRequest request,
                                                    PlatformImChannelConfigDO existing) {
        if (!"FEISHU".equals(provider)) {
            return subscriptionMode(existing);
        }
        String requested = trimToNull(request.getSubscriptionMode());
        if (requested == null) {
            return subscriptionMode(existing);
        }
        String mode = requested.toUpperCase(Locale.ROOT);
        if (!SUBSCRIPTION_MODE_HTTP.equals(mode) && !SUBSCRIPTION_MODE_LONG_CONNECTION.equals(mode)) {
            throw BizException.keyed(ErrorCode.PARAM_INVALID,
                    "im.subscription_mode_invalid", new Object[0],
                    "事件订阅方式取值不合法");
        }
        return mode;
    }

    /** A missing mode means long connection for legacy WeCom bots and HTTP for other channels. */
    public static String subscriptionMode(PlatformImChannelConfigDO config) {
        String mode = config == null ? null : config.getSubscriptionMode();
        if (config != null && "WECOM".equals(config.getProvider())) {
            return SUBSCRIPTION_MODE_HTTP.equalsIgnoreCase(mode)
                    ? SUBSCRIPTION_MODE_HTTP : SUBSCRIPTION_MODE_LONG_CONNECTION;
        }
        return SUBSCRIPTION_MODE_LONG_CONNECTION.equals(mode)
                ? SUBSCRIPTION_MODE_LONG_CONNECTION : SUBSCRIPTION_MODE_HTTP;
    }

    public static boolean isLongConnection(PlatformImChannelConfigDO config) {
        return config != null
                && ("FEISHU".equals(config.getProvider()) || "WECOM".equals(config.getProvider()))
                && SUBSCRIPTION_MODE_LONG_CONNECTION.equals(subscriptionMode(config));
    }

    private ImGroupChatCredentials mergeCredentials(ImGroupChatCredentials current,
                                                    String provider, String appSecret,
                                                    String verificationToken, String encryptKey,
                                                    boolean clearEncryptKey) {
        ImGroupChatCredentials base = current == null
                ? new ImGroupChatCredentials(null, null, null) : current;
        if ("DINGTALK".equals(provider)) {
            return base.merge(appSecret, null, null, true);
        }
        return base.merge(appSecret, verificationToken, encryptKey, clearEncryptKey);
    }

    private ImGroupChatCredentials decryptGroupChatCredentialsQuietly(
            PlatformImChannelConfigDO config) {
        try {
            return decryptGroupChatCredentials(config);
        } catch (RuntimeException e) {
            log.warn("IM group-chat credentials could not be decoded for merge provider={}",
                    config.getProvider());
            return null;
        }
    }

    private static long nextRouteVersion(PlatformImChannelConfigDO existing, boolean enabled,
                                         String appKey, String robotCode) {
        long current = currentRouteVersion(existing);
        if (existing == null) {
            return current;
        }
        boolean enabledChanged = !Integer.valueOf(enabled ? 1 : 0).equals(existing.getEnabled());
        boolean identityChanged = !Objects.equals(existing.getAppKey(), appKey)
                || !Objects.equals(existing.getRobotCode(), robotCode);
        return enabledChanged || identityChanged ? current + 1 : current;
    }

    private static long groupChatRouteVersion(PlatformImChannelConfigDO existing,
                                              boolean enabled, String appKey, String robotCode) {
        long current = currentRouteVersion(existing);
        if (existing == null) {
            return current;
        }
        boolean enabledChanged = !Integer.valueOf(enabled ? 1 : 0).equals(existing.getEnabled());
        boolean identityChanged = !Objects.equals(existing.getAppKey(), appKey)
                || !Objects.equals(existing.getRobotCode(), robotCode);
        return enabledChanged || identityChanged ? current + 1 : current;
    }

    private static long currentRouteVersion(PlatformImChannelConfigDO config) {
        return config == null || config.getRouteVersion() == null ? 0 : config.getRouteVersion();
    }

    private static boolean isNotifyComplete(PlatformImChannelConfigDO config) {
        return hasText(config.getAppKey())
                && hasText(config.getCredentialRef())
                && (isSingleCredentialProvider(config.getProvider()) || hasText(config.getRobotCode()));
    }

    private static boolean isGroupChatComplete(PlatformImChannelConfigDO config) {
        return hasText(config.getAppKey())
                && hasText(config.getCredentialRef())
                && (isSingleCredentialProvider(config.getProvider()) || hasText(config.getRobotCode()));
    }

    /** Feishu and WeCom authenticate with one application identity and no robot code. */
    private static boolean isSingleCredentialProvider(String provider) {
        return "FEISHU".equals(provider) || "WECOM".equals(provider);
    }

    private boolean isGroupChatReadyConfig(PlatformImChannelConfigDO config) {
        if (!isGroupChatComplete(config)) {
            return false;
        }
        ImGroupChatCredentials credentials = decryptGroupChatCredentials(config);
        if (credentials == null || !hasText(credentials.appSecret())) {
            return false;
        }
        // The persistent connection authenticates with App ID + AppSecret only; the callback-only
        // Verification Token is required again as soon as the channel switches back to HTTP.
        return !"FEISHU".equals(config.getProvider())
                || isLongConnection(config)
                || hasText(credentials.verificationToken());
    }

    private PlatformImChannelConfigVO toVO(PlatformImChannelConfigDO config) {
        PlatformImChannelConfigVO vo = new PlatformImChannelConfigVO();
        vo.setProvider(config.getProvider());
        vo.setPurpose(ImChannelPurpose.NOTIFY.name());
        vo.setRouteVersion(currentRouteVersion(config));
        vo.setVersion(config.getVersion());
        vo.setEnabled(Integer.valueOf(1).equals(config.getEnabled()));
        vo.setAppKey(config.getAppKey());
        vo.setRobotCode(config.getRobotCode());
        vo.setBaseUrl(config.getBaseUrl());
        vo.setSecretConfigured(hasText(config.getCredentialRef()));
        vo.setReady(vo.isEnabled() && isNotifyComplete(config));
        if ("WECOM".equals(config.getProvider())) {
            vo.setSubscriptionMode(subscriptionMode(config));
            if (!isLongConnection(config)) {
                ImGroupChatCredentials credentials = decryptNotifyCredentialsQuietly(config);
                vo.setSecretConfigured(credentials != null && hasText(credentials.appSecret()));
                vo.setReady(vo.isEnabled() && isWecomCallbackReady(credentials));
            }
        }
        vo.setConnectionStatus("NOT_APPLICABLE");
        return vo;
    }

    private GroupChatConfigVO toGroupChatVO(String provider, PlatformImChannelConfigDO config) {
        GroupChatConfigVO vo = new GroupChatConfigVO();
        vo.setProvider(provider);
        boolean wecom = "WECOM".equals(provider);
        vo.setSubscriptionMode(wecom ? SUBSCRIPTION_MODE_LONG_CONNECTION : SUBSCRIPTION_MODE_HTTP);
        vo.setConnectionStatus("NOT_APPLICABLE");
        if (config == null) {
            return vo;
        }
        String mode = subscriptionMode(config);
        vo.setSubscriptionMode(mode);
        vo.setConfigured(true);
        vo.setDesiredEnabled(Integer.valueOf(1).equals(config.getEnabled()));
        vo.setReady(vo.isDesiredEnabled() && isGroupChatComplete(config));
        vo.setAppKey(config.getAppKey());
        vo.setRobotCode(config.getRobotCode());
        vo.setBaseUrl(config.getBaseUrl());
        vo.setSecretConfigured(hasText(config.getCredentialRef()));
        vo.setVersion(config.getVersion());
        vo.setRouteVersion(currentRouteVersion(config));
        ImGroupChatCredentials credentials = wecom
                ? decryptNotifyCredentialsQuietly(config) : decryptGroupChatCredentialsQuietly(config);
        if (wecom && !isLongConnection(config)) {
            vo.setSecretConfigured(credentials != null && hasText(credentials.appSecret()));
            vo.setReady(vo.isDesiredEnabled() && isWecomCallbackReady(credentials));
        }
        if (credentials != null) {
            vo.setVerificationTokenConfigured(hasText(credentials.verificationToken()));
            vo.setEncryptKeyConfigured(hasText(credentials.encryptKey()));
        }
        return vo;
    }

    private static PlatformImSelectionVO toSelectionVO(ImSelectionDO row) {
        PlatformImSelectionVO vo = new PlatformImSelectionVO();
        vo.setProvider(row.getProvider() == null ? null
                : ImProviderType.normalize(row.getProvider()));
        vo.setGeneration(row.getGeneration() == null ? 0 : row.getGeneration());
        vo.setActivatedAt(row.getActivatedAt());
        return vo;
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static String normalizeLength(String value, int maxLength, String field) {
        String normalized = trimToNull(value);
        if (normalized != null && normalized.length() > maxLength) {
            throw BizException.keyed(ErrorCode.PARAM_INVALID, "im.field_too_long", new Object[]{field, maxLength}, field + " 长度不能超过 " + maxLength);
        }
        return normalized;
    }

    private static String normalizeCredentialRef(String reference) {
        // Both purposes store their encrypted credentials in the same MySQL TEXT column.
        if (reference != null && reference.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > 65535) {
            throw BizException.keyed(ErrorCode.PARAM_INVALID,
                    "im.credential_reference_too_long", new Object[0], "加密凭据引用过长");
        }
        return reference;
    }

    private static String normalizeHttpsUrl(String value) {
        String normalized = normalizeLength(value, 512, "baseUrl");
        if (normalized == null) {
            return null;
        }
        try {
            URI uri = URI.create(normalized);
            if (!uri.isAbsolute()
                    || !"https".equalsIgnoreCase(uri.getScheme())
                    || uri.getHost() == null
                    || uri.getUserInfo() != null
                    || uri.getRawQuery() != null
                    || uri.getRawFragment() != null) {
                throw new IllegalArgumentException();
            }
            while (normalized.endsWith("/")) {
                normalized = normalized.substring(0, normalized.length() - 1);
            }
            return normalized;
        } catch (Exception e) {
            throw BizException.keyed(ErrorCode.PARAM_INVALID, "im.base_url_https_required", new Object[0], "baseUrl 必须是绝对 HTTPS URL");
        }
    }

    private static boolean hasText(String value) {
        return value != null && !value.isBlank();
    }

    private static boolean isExpected(BizException error) {
        return ErrorCode.PARAM_INVALID.getCode().equals(error.getCode())
                || ErrorCode.NO_PERMISSION.getCode().equals(error.getCode())
                || ErrorCode.CONFLICT.getCode().equals(error.getCode())
                || ErrorCode.IM_CHANNEL_NOT_READY.getCode().equals(error.getCode());
    }

    private record Identity(String appKey, String robotCode) {
    }

    private record BotPlan(String appKey, String robotCode, String baseUrl, boolean enabled,
            ImGroupChatCredentials credentials, boolean identityChanged, boolean keepCredential) {
    }
}
