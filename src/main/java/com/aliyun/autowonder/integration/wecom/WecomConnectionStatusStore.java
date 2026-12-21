package com.aliyun.autowonder.integration.wecom;

import com.aliyun.autowonder.im.PlatformImChannelConfigDO;
import com.aliyun.autowonder.redis.RedisManager;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Runtime state of the single WeCom bot connection. Only a coarse state is persisted; protocol
 * errors stay in logs so the API can never leak credentials. The TTL is short because the owner
 * refreshes it on every lease tick: a crashed owner stops looking "connected" within a minute
 * instead of a week.
 */
@Component
public class WecomConnectionStatusStore {

    public enum Status {
        CONNECTING, CONNECTED, FAILED, NOT_CONNECTED
    }

    static final long TTL_SECONDS = 90L;
    private static final Logger log = LoggerFactory.getLogger(WecomConnectionStatusStore.class);

    private final RedisManager redisManager;

    public WecomConnectionStatusStore(RedisManager redisManager) {
        this.redisManager = redisManager;
    }

    public void markConnecting(PlatformImChannelConfigDO config) {
        write(config, Status.CONNECTING);
    }

    public void markConnected(PlatformImChannelConfigDO config) {
        write(config, Status.CONNECTED);
    }

    public void markFailed(PlatformImChannelConfigDO config) {
        write(config, Status.FAILED);
    }

    public void markNotConnected(PlatformImChannelConfigDO config) {
        write(config, Status.NOT_CONNECTED);
    }

    public Status get(Long configId) {
        if (configId == null) {
            return Status.NOT_CONNECTED;
        }
        String key = key(configId);
        try {
            String raw = redisManager.getString(key);
            if (raw == null || raw.isBlank()) {
                return Status.NOT_CONNECTED;
            }
            return Status.valueOf(raw.trim());
        } catch (RuntimeException e) {
            log.warn("failed to read WeCom connection status key={}", key);
            return Status.NOT_CONNECTED;
        }
    }

    private void write(PlatformImChannelConfigDO config, Status status) {
        if (config == null || config.getId() == null) {
            return;
        }
        try {
            redisManager.setWithExpire(key(config.getId()), status.name(), TTL_SECONDS);
        } catch (RuntimeException e) {
            log.warn("failed to write WeCom connection status configId={}", config.getId());
        }
    }

    static String key(Long configId) {
        return "wecom:long-connection:status:" + configId;
    }
}