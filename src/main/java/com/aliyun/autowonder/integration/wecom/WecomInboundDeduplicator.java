package com.aliyun.autowonder.integration.wecom;

import com.aliyun.autowonder.redis.RedisManager;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.concurrent.TimeUnit;

/**
 * Message-id deduplication for inbound frames. Business messages are also deduplicated by the
 * durable inbox, but command replies ("群信息", "我的ID") never enter that inbox, so a repeated
 * callback would otherwise answer twice.
 */
@Component
public class WecomInboundDeduplicator {
    private static final Logger log = LoggerFactory.getLogger(WecomInboundDeduplicator.class);
    static final long TTL_SECONDS = TimeUnit.HOURS.toSeconds(1);

    private final RedisManager redis;

    public WecomInboundDeduplicator(RedisManager redis) {
        this.redis = redis;
    }

    /** Returns true for the first sighting; Redis failures degrade to processing the frame. */
    public boolean firstSeen(Long configId, String msgId) {
        if (configId == null || msgId == null || msgId.isBlank()) {
            return true;
        }
        try {
            return redis.setIfAbsent(key(configId, msgId), "1", TTL_SECONDS);
        } catch (RuntimeException e) {
            log.warn("WeCom inbound dedupe unavailable configId={} errorType={}", configId,
                    e.getClass().getSimpleName());
            return true;
        }
    }

    static String key(Long configId, String msgId) {
        return "wecom:inbound:dedupe:" + configId + ":" + msgId;
    }
}