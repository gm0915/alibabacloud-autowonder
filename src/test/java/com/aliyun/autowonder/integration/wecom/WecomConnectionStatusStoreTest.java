package com.aliyun.autowonder.integration.wecom;

import com.aliyun.autowonder.im.PlatformImChannelConfigDO;
import com.aliyun.autowonder.redis.RedisManager;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class WecomConnectionStatusStoreTest {

    private static PlatformImChannelConfigDO config() {
        PlatformImChannelConfigDO config = new PlatformImChannelConfigDO();
        config.setId(9L);
        return config;
    }

    @Test
    void readsAndWritesTheCoarseConnectionState() {
        RedisManager redis = mock(RedisManager.class);
        WecomConnectionStatusStore store = new WecomConnectionStatusStore(redis);

        store.markConnecting(config());
        verify(redis).setWithExpire("wecom:long-connection:status:9", "CONNECTING",
                WecomConnectionStatusStore.TTL_SECONDS);

        when(redis.getString("wecom:long-connection:status:9")).thenReturn("CONNECTED");
        assertEquals(WecomConnectionStatusStore.Status.CONNECTED, store.get(9L));
    }

    @Test
    void unknownOrFailedReadsFallBackToNotConnected() {
        RedisManager redis = mock(RedisManager.class);
        WecomConnectionStatusStore store = new WecomConnectionStatusStore(redis);

        assertEquals(WecomConnectionStatusStore.Status.NOT_CONNECTED, store.get(null));
        assertEquals(WecomConnectionStatusStore.Status.NOT_CONNECTED, store.get(9L));
        when(redis.getString(anyString())).thenThrow(new IllegalStateException("redis down"));
        assertEquals(WecomConnectionStatusStore.Status.NOT_CONNECTED, store.get(9L));
        store.markFailed(config());
    }

    @Test
    void allStatesAreWritableAndRedisFailuresAreSwallowed() {
        RedisManager redis = mock(RedisManager.class);
        WecomConnectionStatusStore store = new WecomConnectionStatusStore(redis);

        store.markConnected(config());
        store.markNotConnected(config());
        store.markConnecting(null);
        org.mockito.Mockito.doThrow(new IllegalStateException("redis down"))
                .when(redis).setWithExpire(anyString(), anyString(), anyLong());
        store.markFailed(config());

        verify(redis).setWithExpire("wecom:long-connection:status:9", "CONNECTED",
                WecomConnectionStatusStore.TTL_SECONDS);
        verify(redis).setWithExpire("wecom:long-connection:status:9", "NOT_CONNECTED",
                WecomConnectionStatusStore.TTL_SECONDS);
    }

    @Test
    void blankStoredValueAndNullConfigsAreHandled() {
        RedisManager redis = mock(RedisManager.class);
        WecomConnectionStatusStore store = new WecomConnectionStatusStore(redis);
        when(redis.getString("wecom:long-connection:status:9")).thenReturn("  ");

        assertEquals(WecomConnectionStatusStore.Status.NOT_CONNECTED, store.get(9L));
        PlatformImChannelConfigDO noId = config();
        noId.setId(null);
        store.markConnected(noId);
        verify(redis, org.mockito.Mockito.never()).setWithExpire(anyString(), anyString(), anyLong());
    }
}
