package com.aliyun.autowonder.integration.feishu;

import com.aliyun.autowonder.im.ImChannelAdmissionService;
import com.aliyun.autowonder.im.ImChannelPurpose;
import com.aliyun.autowonder.im.ImEffectiveChannelConfig;
import com.aliyun.autowonder.im.ImGroupChatCredentials;
import com.aliyun.autowonder.im.PlatformImChannelConfigDO;
import com.aliyun.autowonder.im.PlatformImChannelConfigService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Owns the persistent connections of the platform Feishu applications. Split mode may need two
 * connections; the same effective identity always reuses one. Every connection re-checks the
 * persisted channel mode, subscription and identity before dispatching so disabled, switched, HTTP
 * or stale-identity connections cannot keep receiving new business messages.
 */
@Component
public class FeishuLongConnectionClientManager {
    private static final Logger log = LoggerFactory.getLogger(FeishuLongConnectionClientManager.class);
    private static final String FEISHU = "FEISHU";
    private static final String MESSAGE_EVENT = "im.message.receive_v1";

    private final PlatformImChannelConfigService imConfigs;
    private final FeishuInbox inbox;
    private final FeishuBindingService bindings;
    private final FeishuApiClient api;
    private final ImChannelAdmissionService admission;
    private final ObjectMapper json;
    private final FeishuLongConnectionStatusStore statusStore;
    private final FeishuLongConnectionProperties properties;
    private final FeishuLongConnectionClientFactory clientFactory;
    private final FeishuGroupMessageHandler groupHandler;
    private final Map<String, Started> clientsByAppKey = new ConcurrentHashMap<>();

    @Autowired
    public FeishuLongConnectionClientManager(PlatformImChannelConfigService imConfigs,
                                             FeishuInbox inbox, FeishuBindingService bindings,
                                             FeishuApiClient api,
                                             ImChannelAdmissionService admission,
                                             ObjectMapper json,
                                             FeishuLongConnectionStatusStore statusStore,
                                             FeishuLongConnectionProperties properties,
                                             FeishuLongConnectionClientFactory clientFactory) {
        this.imConfigs = imConfigs;
        this.inbox = inbox;
        this.bindings = bindings;
        this.api = api;
        this.admission = admission;
        this.json = json;
        this.statusStore = statusStore;
        this.properties = properties;
        this.clientFactory = clientFactory;
        this.groupHandler = new FeishuGroupMessageHandler(bindings, inbox, json, api, admission);
    }

    /** Starts or restarts the connection only when the persisted config still wants one. */
    public synchronized void start(PlatformImChannelConfigDO config) {
        if (!isEnabledLongConnection(config)) {
            return;
        }
        String appKey = config.getAppKey();
        Snapshot snapshot = Snapshot.from(config);
        Started existing = clientsByAppKey.get(appKey);
        if (existing != null && existing.snapshot().equals(snapshot)) {
            return;
        }
        if (existing != null) {
            log.info("restarting Feishu persistent connection configId={} appKey={}",
                    config.getId(), appKey);
            stopClient(appKey, existing);
        }
        log.info("starting Feishu persistent connection configId={} appKey={}",
                config.getId(), appKey);
        statusStore.markConnecting(config);
        try {
            String secret = sharedSecret(config);
            FeishuLongConnectionClient client = clientFactory.create(config, secret,
                    payload -> dispatch(config.getId(), appKey, payload),
                    () -> statusStore.markConnecting(config),
                    () -> statusStore.markConnected(config));
            client.start(properties.getHandshakeTimeoutMs());
            clientsByAppKey.put(appKey, new Started(client, snapshot, config.getId(),
                    Set.of(ImChannelPurpose.GROUP_CHAT.name())));
            statusStore.markConnected(config);
            log.info("Feishu persistent connection connected configId={} appKey={}",
                    config.getId(), appKey);
        } catch (Exception e) {
            statusStore.markFailed(config);
            throw new IllegalStateException(
                    "failed to start Feishu persistent connection configId=" + config.getId(), e);
        }
    }

    public synchronized void stop(PlatformImChannelConfigDO config) {
        if (config == null || config.getAppKey() == null) {
            return;
        }
        Started started = clientsByAppKey.get(config.getAppKey());
        if (started == null || !Objects.equals(started.configId(), config.getId())) {
            return;
        }
        stopClient(config.getAppKey(), started);
    }

    public synchronized void stopAll() {
        for (Map.Entry<String, Started> entry : List.copyOf(clientsByAppKey.entrySet())) {
            stopClient(entry.getKey(), entry.getValue());
        }
    }

    /** Keeps exactly the desired application connected; a {@code null} config stops everything. */
    public synchronized void reconcile(PlatformImChannelConfigDO desired) {
        if (!isEnabledLongConnection(desired)) {
            stopAll();
            return;
        }
        for (Map.Entry<String, Started> entry : List.copyOf(clientsByAppKey.entrySet())) {
            if (!entry.getKey().equals(desired.getAppKey())) {
                log.info("stopping stale Feishu persistent connection appKey={}", entry.getKey());
                stopClient(entry.getKey(), entry.getValue());
            }
        }
        start(desired);
    }

    /** One desired persistent connection; the same application may serve one or both purposes. */
    public record EffectiveApplication(String appKey, String appSecret, Long configId,
            String credentialRef, Set<String> purposes) {
    }

    /**
     * Keeps exactly the desired applications connected. Two purposes with the same effective
     * identity share one connection; stale applications are stopped.
     */
    public synchronized void reconcileApplications(List<EffectiveApplication> desired) {
        Map<String, EffectiveApplication> desiredByAppKey = new LinkedHashMap<>();
        if (desired != null) {
            for (EffectiveApplication application : desired) {
                if (application == null || !hasText(application.appKey())
                        || !hasText(application.appSecret())) {
                    continue;
                }
                EffectiveApplication previous = desiredByAppKey.putIfAbsent(
                        application.appKey(), application);
                if (previous == null) {
                    continue;
                }
                if (!Objects.equals(previous.appSecret(), application.appSecret())) {
                    log.warn("Feishu persistent connection shares appKey={} with conflicting secrets; "
                            + "keeping the first desired application", application.appKey());
                    continue;
                }
                Set<String> purposes = new LinkedHashSet<>(previous.purposes());
                purposes.addAll(application.purposes());
                desiredByAppKey.put(application.appKey(), new EffectiveApplication(
                        previous.appKey(), previous.appSecret(),
                        previous.configId() != null ? previous.configId() : application.configId(),
                        previous.credentialRef() != null
                                ? previous.credentialRef() : application.credentialRef(),
                        purposes));
            }
        }
        for (Map.Entry<String, Started> entry : List.copyOf(clientsByAppKey.entrySet())) {
            if (!desiredByAppKey.containsKey(entry.getKey())) {
                log.info("stopping stale Feishu persistent connection appKey={}", entry.getKey());
                stopClient(entry.getKey(), entry.getValue());
            }
        }
        List<RuntimeException> failures = new ArrayList<>();
        for (EffectiveApplication application : desiredByAppKey.values()) {
            try {
                startApplication(application);
            } catch (RuntimeException e) {
                // One failed handshake must not prevent the other application from connecting.
                failures.add(e);
            }
        }
        if (!failures.isEmpty()) {
            throw failures.get(0);
        }
    }

    private void startApplication(EffectiveApplication application) {
        Snapshot snapshot = Snapshot.from(application);
        Started existing = clientsByAppKey.get(application.appKey());
        if (existing != null && existing.snapshot().equals(snapshot)) {
            return;
        }
        if (existing != null) {
            stopClient(application.appKey(), existing);
        }
        PlatformImChannelConfigDO synthetic = syntheticConfig(application);
        statusStore.markConnecting(synthetic);
        try {
            FeishuLongConnectionClient client = clientFactory.create(synthetic,
                    application.appSecret(),
                    payload -> dispatchApplication(application, payload),
                    () -> statusStore.markConnecting(synthetic),
                    () -> statusStore.markConnected(synthetic));
            client.start(properties.getHandshakeTimeoutMs());
            clientsByAppKey.put(application.appKey(), new Started(client, snapshot,
                    application.configId(), application.purposes()));
            statusStore.markConnected(synthetic);
        } catch (Exception e) {
            statusStore.markFailed(synthetic);
            throw new IllegalStateException(
                    "failed to start Feishu persistent connection appKey="
                            + application.appKey(), e);
        }
    }

    private static PlatformImChannelConfigDO syntheticConfig(EffectiveApplication application) {
        PlatformImChannelConfigDO config = new PlatformImChannelConfigDO();
        config.setId(application.configId());
        config.setProvider(FEISHU);
        config.setAppKey(application.appKey());
        config.setCredentialRef(application.credentialRef());
        config.setEnabled(1);
        config.setSubscriptionMode(PlatformImChannelConfigService.SUBSCRIPTION_MODE_LONG_CONNECTION);
        return config;
    }

    /**
     * Notification-only connections have no business handler, so their events are ignored. Group
     * events are re-checked against the current effective configuration before dispatch.
     */
    void dispatchApplication(EffectiveApplication application, byte[] payload) {
        if (application == null || application.purposes() == null
                || !application.purposes().contains(ImChannelPurpose.GROUP_CHAT.name())) {
            return;
        }
        JsonNode event;
        try {
            event = json.readTree(payload);
        } catch (Exception e) {
            log.warn("Feishu persistent connection event is not valid JSON appKey={}",
                    application.appKey());
            return;
        }
        if (!Objects.equals(application.appKey(),
                event.path("header").path("app_id").asText())
                || !MESSAGE_EVENT.equals(event.path("header").path("event_type").asText())) {
            return;
        }
        JsonNode message = event.path("event");
        if (!"group".equals(message.path("message").path("chat_type").asText())) {
            return;
        }
        ImEffectiveChannelConfig effective;
        try {
            effective = imConfigs.resolveEffective(FEISHU);
        } catch (RuntimeException e) {
            log.warn("Feishu persistent connection effective config read failed appKey={}",
                    application.appKey());
            throw e;
        }
        if (effective == null
                || !PlatformImChannelConfigService.SUBSCRIPTION_MODE_LONG_CONNECTION
                        .equals(effective.subscriptionMode())) {
            return;
        }
        ImEffectiveChannelConfig.EffectiveBot group = effective.groupBot();
        if (group == null || !group.enabled()
                || !Objects.equals(group.appKey(), application.appKey())) {
            return;
        }
        PlatformImChannelConfigDO current;
        try {
            current = imConfigs.findGroupChatById(group.configId());
        } catch (RuntimeException e) {
            log.warn("Feishu persistent connection config read failed configId={}",
                    group.configId());
            throw e;
        }
        if (!isEnabledLongConnection(current)
                || !Objects.equals(current.getAppKey(), application.appKey())) {
            return;
        }
        groupHandler.handle(current, message);
    }

    private void stopClient(String appKey, Started started) {
        clientsByAppKey.remove(appKey);
        try {
            started.client().close();
            log.info("Feishu persistent connection stopped configId={} appKey={}",
                    started.configId(), appKey);
        } catch (RuntimeException e) {
            log.warn("failed to stop Feishu persistent connection configId={} appKey={}",
                    started.configId(), appKey);
        }
        PlatformImChannelConfigDO stopped = new PlatformImChannelConfigDO();
        stopped.setId(started.configId());
        statusStore.markNotConnected(stopped);
    }

    void dispatch(Long configId, String appKey, byte[] payload) {
        PlatformImChannelConfigDO current;
        try {
            current = imConfigs.findGroupChatById(configId);
        } catch (RuntimeException e) {
            // A transient read failure must stay retryable, so the SDK reports a failed ack.
            log.warn("Feishu persistent connection config read failed configId={}", configId);
            throw e;
        }
        if (!isEnabledLongConnection(current)
                || !Objects.equals(current.getAppKey(), appKey)) {
            log.info("Feishu persistent connection event ignored configId={}", configId);
            return;
        }
        JsonNode event;
        try {
            event = json.readTree(payload);
        } catch (Exception e) {
            log.warn("Feishu persistent connection event is not valid JSON configId={}", configId);
            return;
        }
        if (!Objects.equals(appKey, event.path("header").path("app_id").asText())
                || !MESSAGE_EVENT.equals(event.path("header").path("event_type").asText())) {
            log.info("Feishu persistent connection event ignored configId={} reason=event_header",
                    configId);
            return;
        }
        JsonNode message = event.path("event");
        if (!"group".equals(message.path("message").path("chat_type").asText())) {
            return;
        }
        groupHandler.handle(current, message);
    }

    private String sharedSecret(PlatformImChannelConfigDO config) {
        ImGroupChatCredentials credentials = imConfigs.decryptGroupChatCredentials(config);
        if (credentials == null || credentials.appSecret() == null
                || credentials.appSecret().isBlank()) {
            throw new IllegalStateException("shared group chat app secret is unavailable");
        }
        return credentials.appSecret();
    }

    static boolean isEnabledLongConnection(PlatformImChannelConfigDO config) {
        return config != null
                && FEISHU.equals(config.getProvider())
                && Integer.valueOf(1).equals(config.getEnabled())
                && PlatformImChannelConfigService.isLongConnection(config)
                && config.getAppKey() != null && !config.getAppKey().isBlank()
                && config.getCredentialRef() != null && !config.getCredentialRef().isBlank();
    }

    private static boolean hasText(String value) {
        return value != null && !value.isBlank();
    }

    private record Started(FeishuLongConnectionClient client, Snapshot snapshot, Long configId,
                           Set<String> purposes) {
    }

    private record Snapshot(Long configId, String appKey, String credentialRef, String baseUrl,
            Set<String> purposes) {
        static Snapshot from(PlatformImChannelConfigDO config) {
            return new Snapshot(config.getId(), config.getAppKey(), config.getCredentialRef(),
                    config.getBaseUrl(), Set.of(ImChannelPurpose.GROUP_CHAT.name()));
        }

        static Snapshot from(EffectiveApplication application) {
            return new Snapshot(application.configId(), application.appKey(),
                    application.credentialRef(), null, application.purposes());
        }
    }
}