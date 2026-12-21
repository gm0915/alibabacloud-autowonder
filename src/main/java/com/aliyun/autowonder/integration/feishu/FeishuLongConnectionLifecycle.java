package com.aliyun.autowonder.integration.feishu;

import com.aliyun.autowonder.im.ImChannelPurpose;
import com.aliyun.autowonder.im.ImEffectiveChannelConfig;
import com.aliyun.autowonder.im.PlatformImChannelConfigService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.SmartLifecycle;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * Reconciles the Feishu persistent connections with the persisted channel configuration on startup
 * and periodically, so saves, channel switches, disablement, mode changes and restarts converge
 * without a dedicated message bus.
 */
@Component
public class FeishuLongConnectionLifecycle implements SmartLifecycle {

    private static final Logger log = LoggerFactory.getLogger(FeishuLongConnectionLifecycle.class);
    private static final String FEISHU = "FEISHU";

    private final FeishuLongConnectionProperties properties;
    private final FeishuLongConnectionClientManager manager;
    private final PlatformImChannelConfigService imConfigs;
    private volatile boolean running;

    public FeishuLongConnectionLifecycle(FeishuLongConnectionProperties properties,
                                         FeishuLongConnectionClientManager manager) {
        this(properties, manager, null);
    }

    @Autowired
    public FeishuLongConnectionLifecycle(FeishuLongConnectionProperties properties,
                                         FeishuLongConnectionClientManager manager,
                                         PlatformImChannelConfigService imConfigs) {
        this.properties = properties;
        this.manager = manager;
        this.imConfigs = imConfigs;
    }

    @Override
    public void start() {
        running = true;
        if (!properties.isEnabled()) {
            return;
        }
        reconcile();
    }

    @Scheduled(fixedDelayString = "${autowonder.feishu.long-connection.reconcile-fixed-delay-ms:30000}")
    public void reconcile() {
        if (!running || !properties.isEnabled()) {
            return;
        }
        try {
            manager.reconcileApplications(desiredApplications());
        } catch (RuntimeException e) {
            log.warn("failed to reconcile Feishu persistent connections");
        }
    }

    private List<FeishuLongConnectionClientManager.EffectiveApplication> desiredApplications() {
        if (imConfigs == null) {
            return List.of();
        }
        try {
            if (!FEISHU.equals(imConfigs.selectedProvider())) {
                return List.of();
            }
            ImEffectiveChannelConfig effective = imConfigs.resolveEffective(FEISHU);
            if (effective == null || !PlatformImChannelConfigService
                    .SUBSCRIPTION_MODE_LONG_CONNECTION.equals(effective.subscriptionMode())) {
                return List.of();
            }
            if (ImEffectiveChannelConfig.MODE_COMBINED.equals(effective.robotMode())) {
                ImEffectiveChannelConfig.EffectiveBot unified = effective.unified();
                if (!connectable(unified)) {
                    return List.of();
                }
                return List.of(application(unified,
                        Set.of(ImChannelPurpose.NOTIFY.name(),
                                ImChannelPurpose.GROUP_CHAT.name())));
            }
            ImEffectiveChannelConfig.EffectiveBot group = effective.groupBot();
            ImEffectiveChannelConfig.EffectiveBot notify = effective.notifyBot();
            boolean groupConnectable = connectable(group);
            boolean notifyConnectable = connectable(notify);
            if (groupConnectable && notifyConnectable
                    && Objects.equals(group.appKey(), notify.appKey())) {
                if (Objects.equals(group.appSecret(), notify.appSecret())) {
                    return List.of(application(group,
                            Set.of(ImChannelPurpose.NOTIFY.name(),
                                    ImChannelPurpose.GROUP_CHAT.name())));
                }
                log.warn("Feishu split mode shares app identity with different credentials; "
                        + "keeping the group connection only");
                return List.of(application(group,
                        Set.of(ImChannelPurpose.GROUP_CHAT.name())));
            }
            List<FeishuLongConnectionClientManager.EffectiveApplication> applications =
                    new ArrayList<>();
            if (groupConnectable) {
                applications.add(application(group,
                        Set.of(ImChannelPurpose.GROUP_CHAT.name())));
            }
            if (notifyConnectable) {
                applications.add(application(notify,
                        Set.of(ImChannelPurpose.NOTIFY.name())));
            }
            return applications;
        } catch (RuntimeException e) {
            log.warn("failed to read Feishu channel configuration");
            return List.of();
        }
    }

    private static boolean connectable(ImEffectiveChannelConfig.EffectiveBot bot) {
        return bot != null && bot.enabled() && bot.ready()
                && hasText(bot.appKey()) && hasText(bot.appSecret());
    }

    private static FeishuLongConnectionClientManager.EffectiveApplication application(
            ImEffectiveChannelConfig.EffectiveBot bot, Set<String> purposes) {
        return new FeishuLongConnectionClientManager.EffectiveApplication(
                bot.appKey(), bot.appSecret(), bot.configId(), bot.credentialRef(), purposes);
    }

    private static boolean hasText(String value) {
        return value != null && !value.isBlank();
    }

    @Override
    public void stop() {
        manager.stopAll();
        running = false;
    }

    @Override
    public boolean isRunning() {
        return running;
    }
}