package com.aliyun.autowonder.runtimeinstance;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.aliyun.autowonder.redis.RedisManager;
import com.aliyun.autowonder.websocket.*;

import org.junit.jupiter.api.Test;

class RuntimeManagerPresenceTest {
    @Test
    void managerPresenceNeverUnregistersHealthyWorker() {
        var redis = mock(RedisManager.class);
        var presence = new PresenceManager(redis, mock(NodeIdentity.class));
        presence.recordRuntimeManagerPresence(7, 11, 2);
        verify(redis).set("runtime:presence:7:11", "2", 90);
        assertFalse(presence.runtimeManagerOnline(7, 11));
        verify(redis, never()).del(anyString());
    }

    @Test
    void batchManagerPresenceReadsEveryRuntimeKeyInOneMget() {
        var redis = mock(RedisManager.class);
        var presence = new PresenceManager(redis, mock(NodeIdentity.class));
        when(redis.mget(java.util.List.of("runtime:presence:7:11", "runtime:presence:7:12")))
                .thenReturn(java.util.Arrays.asList(new byte[]{'5'}, null));
        when(redis.mget(java.util.List.of("runtime:presence:7:11")))
                .thenReturn(java.util.List.of(new byte[]{'5'}));

        var result = presence.runtimeManagersOnline(7L, java.util.List.of(11L, 12L, 11L));
        assertEquals(java.util.Map.of(11L, true, 12L, false), result);

        assertEquals(java.util.Map.of(11L, true),
                presence.runtimeManagersOnline(7L, java.util.Arrays.asList(11L, null)));
        assertTrue(presence.runtimeManagersOnline(7L, null).isEmpty());
        assertTrue(presence.runtimeManagersOnline(7L, java.util.List.of()).isEmpty());
        assertTrue(presence.runtimeManagersOnline(7L, java.util.Arrays.asList((Long) null)).isEmpty());
    }

    @Test
    void managerShutdownDeletesOnlyItsExactEpochWithAnAtomicComparison() {
        var redis = mock(RedisManager.class);
        var presence = new PresenceManager(redis, mock(NodeIdentity.class));
        presence.unregisterRuntimeManagerPresence(7,11,2);
        verify(redis).compareAndDelete("runtime:presence:7:11", "2");
        verify(redis,never()).del(anyString());
        assertThrows(IllegalArgumentException.class,()->presence.unregisterRuntimeManagerPresence(7,11,0));
    }
}
