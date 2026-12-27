package com.aliyun.autowonder.integration.wecom;

import com.aliyun.autowonder.redis.RedisManager;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class WecomConnectionLeaseStoreTest {

    @Test
    void acquiresOrRenewsTheLeaseWithAMonotonicToken() {
        RedisManager redis = mock(RedisManager.class);
        when(redis.eval(anyString(), anyList(), anyList())).thenReturn("node-a|7|3");
        WecomConnectionLeaseStore store = new WecomConnectionLeaseStore(redis, "node-a", 30000L);

        WecomConnectionLeaseStore.Lease lease = store.acquireOrRenew(9L, 3L);

        assertEquals(9L, lease.configId());
        assertEquals("node-a", lease.owner());
        assertEquals(7L, lease.token());
        assertEquals(3L, lease.routeVersion());
        assertEquals("node-a|7|3", lease.value());
        verify(redis).eval(anyString(), anyList(), anyList());
        assertEquals("node-a", store.instanceId());
    }

    @Test
    void anotherOwnerYieldsNoLease() {
        RedisManager redis = mock(RedisManager.class);
        when(redis.eval(anyString(), anyList(), anyList())).thenReturn(null);
        WecomConnectionLeaseStore store = new WecomConnectionLeaseStore(redis, "node-b", 30000L);

        assertNull(store.acquireOrRenew(9L, 1L));
        assertNull(store.acquireOrRenew(null, 1L));
    }

    @Test
    void byteArrayAndMalformedValuesAreHandled() {
        RedisManager redis = mock(RedisManager.class);
        when(redis.eval(anyString(), anyList(), anyList()))
                .thenReturn("node-a|2|4".getBytes(StandardCharsets.UTF_8))
                .thenReturn("garbage");
        WecomConnectionLeaseStore store = new WecomConnectionLeaseStore(redis, "node-a", 1000L);

        assertEquals(2L, store.acquireOrRenew(9L, 4L).token());
        assertNull(store.acquireOrRenew(9L, 4L));

        assertNull(WecomConnectionLeaseStore.parse(9L, "a|b|c"));
        assertNull(store.acquireOrRenew(9L, 4L));
    }

    @Test
    void currencyIsCheckedAgainstTheExactLeaseValue() {
        RedisManager redis = mock(RedisManager.class);
        WecomConnectionLeaseStore.Lease lease = new WecomConnectionLeaseStore.Lease(9L, "node-a",
                3L, 1L, "node-a|3|1");
        when(redis.eval(anyString(), anyList(), anyList())).thenReturn(1L, 0L);
        WecomConnectionLeaseStore store = new WecomConnectionLeaseStore(redis, "node-a", 1000L);

        assertTrue(store.isCurrent(lease));
        assertFalse(store.isCurrent(lease));
        assertFalse(store.isCurrent(null));
    }

    @Test
    void redisFailuresDegradeInsteadOfBlockingEverySend() {
        RedisManager redis = mock(RedisManager.class);
        when(redis.eval(anyString(), anyList(), anyList()))
                .thenThrow(new IllegalStateException("redis down"));
        WecomConnectionLeaseStore store = new WecomConnectionLeaseStore(redis, "node-a", 1000L);
        WecomConnectionLeaseStore.Lease lease = new WecomConnectionLeaseStore.Lease(9L, "node-a",
                3L, 1L, "node-a|3|1");

        assertTrue(store.isCurrent(lease));
        store.release(lease);
        store.release(null);
    }

    @Test
    void releaseUsesTheLeaseValueAsTheOwnerToken() {
        RedisManager redis = mock(RedisManager.class);
        WecomConnectionLeaseStore store = new WecomConnectionLeaseStore(redis, "node-a", 1000L);
        WecomConnectionLeaseStore.Lease lease = new WecomConnectionLeaseStore.Lease(9L, "node-a",
                3L, 1L, "node-a|3|1");

        store.release(lease);

        verify(redis).releaseLock(WecomConnectionLeaseStore.ownerKey(9L), "node-a|3|1");
    }

    @Test
    void keysAreNamespacedPerConfig() {
        assertEquals("wecom:long-connection:owner:9", WecomConnectionLeaseStore.ownerKey(9L));
        assertEquals("wecom:long-connection:epoch:9", WecomConnectionLeaseStore.epochKey(9L));
        assertTrue(List.of("wecom:long-connection:owner:9").contains(
                WecomConnectionLeaseStore.ownerKey(9L)));
    }
}