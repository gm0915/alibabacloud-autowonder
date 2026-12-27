package com.aliyun.autowonder.integration.wecom;

import com.aliyun.autowonder.redis.RedisManager;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class WecomInboundDeduplicatorTest {

    @Test
    void firstSightingWinsAndRepeatsAreDropped() {
        RedisManager redis = mock(RedisManager.class);
        when(redis.setIfAbsent("wecom:inbound:dedupe:9:m1", "1",
                WecomInboundDeduplicator.TTL_SECONDS)).thenReturn(true, false);
        WecomInboundDeduplicator deduplicator = new WecomInboundDeduplicator(redis);

        assertTrue(deduplicator.firstSeen(9L, "m1"));
        assertFalse(deduplicator.firstSeen(9L, "m1"));
    }

    @Test
    void blankKeysAndRedisFailuresDegradeToProcessing() {
        RedisManager redis = mock(RedisManager.class);
        when(redis.setIfAbsent(anyString(), anyString(), anyLong()))
                .thenThrow(new IllegalStateException("redis down"));
        WecomInboundDeduplicator deduplicator = new WecomInboundDeduplicator(redis);

        assertTrue(deduplicator.firstSeen(null, "m1"));
        assertTrue(deduplicator.firstSeen(9L, " "));
        assertTrue(deduplicator.firstSeen(9L, null));
        assertTrue(deduplicator.firstSeen(9L, "m2"));
    }
}