package com.aliyun.autowonder.integration.feishu;

import com.aliyun.autowonder.im.PlatformImChannelConfigDO;
import com.aliyun.autowonder.redis.RedisManager;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Runtime connection status of the platform Feishu persistent connection. Only a coarse state is
 * persisted; raw SDK errors stay in logs so the API can never leak credentials or endpoints.
 */
@Component
public class FeishuLongConnectionStatusStore {

    public enum Status {
        CONNECTING, CONNECTED, FAILED, NOT_CONNECTED
    }

    private static final long TTL_SECONDS = 7 * 24 * 3600L;
    private static final Logger log = LoggerFactory.getLogger(FeishuLongConnectionStatusStore.class);

    private final RedisManager redisManager;

    public FeishuLongConnectionStatusStore(RedisManager redisManager) {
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
            log.warn("failed to read Feishu persistent connection status key={}", key);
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
            log.warn("failed to write Feishu persistent connection status configId={}",
                    config.getId());
        }
    }

    static String key(Long configId) {
        return "feishu:long-connection:status:" + configId;
    }
}