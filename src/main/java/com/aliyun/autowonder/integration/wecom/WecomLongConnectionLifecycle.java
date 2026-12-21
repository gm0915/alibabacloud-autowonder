package com.aliyun.autowonder.integration.wecom;

import com.aliyun.autowonder.im.PlatformImChannelConfigDO;
import com.aliyun.autowonder.im.PlatformImChannelConfigService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.SmartLifecycle;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Reconciles the single WeCom connection with the persisted notification row on startup and
 * periodically, so saves, switches, disablement and restarts converge without a message bus.
 *
 * <p>The tick is deliberately short: the manager renews the ownership lease, refreshes the shared
 * status TTL, sends heartbeats and retries lost connections with its own backoff gate.</p>
 */
@Component
public class WecomLongConnectionLifecycle implements SmartLifecycle {
    private static final Logger log = LoggerFactory.getLogger(WecomLongConnectionLifecycle.class);

    private final WecomLongConnectionClientManager manager;
    private final PlatformImChannelConfigService imConfigs;
    private final boolean enabled;
    private volatile boolean running;

    public WecomLongConnectionLifecycle(WecomLongConnectionClientManager manager) {
        this(manager, null, true);
    }

    @Autowired
    public WecomLongConnectionLifecycle(WecomLongConnectionClientManager manager,
                                        PlatformImChannelConfigService imConfigs,
                                        @Value("${autowonder.wecom.long-connection.enabled:true}")
                                        boolean enabled) {
        this.manager = manager;
        this.imConfigs = imConfigs;
        this.enabled = enabled;
    }

    @Override
    public void start() {
        running = true;
        if (enabled) {
            reconcile();
        }
    }

    @Scheduled(fixedDelayString = "${autowonder.wecom.long-connection.reconcile-fixed-delay-ms:5000}")
    public void reconcile() {
        if (!running || !enabled) {
            return;
        }
        try {
            manager.reconcile(desiredConfig());
        } catch (RuntimeException e) {
            log.warn("failed to reconcile WeCom persistent connection");
        }
    }

    private PlatformImChannelConfigDO desiredConfig() {
        if (imConfigs == null) {
            return null;
        }
        try {
            if (!"WECOM".equals(imConfigs.selectedProvider())) {
                return null;
            }
            return imConfigs.findNotify("WECOM");
        } catch (RuntimeException e) {
            log.warn("failed to read WeCom notification config");
            return null;
        }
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