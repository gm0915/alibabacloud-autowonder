package com.aliyun.autowonder.integration.feishu;

import com.aliyun.autowonder.im.PlatformImChannelConfigDO;
import com.aliyun.autowonder.redis.RedisManager;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class FeishuLongConnectionStatusStoreTest {

    private final RedisManager redis = mock(RedisManager.class);
    private final FeishuLongConnectionStatusStore store = new FeishuLongConnectionStatusStore(redis);

    @Test
    void readsMissingBlankAndInvalidStatusesAsNotConnected() {
        assertEquals(FeishuLongConnectionStatusStore.Status.NOT_CONNECTED, store.get(null));

        when(redis.getString(FeishuLongConnectionStatusStore.key(50L))).thenReturn(null);
        assertEquals(FeishuLongConnectionStatusStore.Status.NOT_CONNECTED, store.get(50L));

        when(redis.getString(FeishuLongConnectionStatusStore.key(50L))).thenReturn("  ");
        assertEquals(FeishuLongConnectionStatusStore.Status.NOT_CONNECTED, store.get(50L));

        when(redis.getString(FeishuLongConnectionStatusStore.key(50L))).thenReturn("UNKNOWN_VALUE");
        assertEquals(FeishuLongConnectionStatusStore.Status.NOT_CONNECTED, store.get(50L));

        when(redis.getString(FeishuLongConnectionStatusStore.key(50L)))
                .thenThrow(new IllegalStateException("redis down"));
        assertEquals(FeishuLongConnectionStatusStore.Status.NOT_CONNECTED, store.get(50L));
    }

    @Test
    void readsThePersistedState() {
        when(redis.getString(FeishuLongConnectionStatusStore.key(50L)))
                .thenReturn(" CONNECTED ");

        assertEquals(FeishuLongConnectionStatusStore.Status.CONNECTED, store.get(50L));
    }

    @Test
    void writesEveryTransitionUnderTheConfigKey() {
        PlatformImChannelConfigDO config = new PlatformImChannelConfigDO();
        config.setId(50L);

        store.markConnecting(config);
        store.markConnected(config);
        store.markFailed(config);
        store.markNotConnected(config);

        String key = FeishuLongConnectionStatusStore.key(50L);
        verify(redis).setWithExpire(key, "CONNECTING", 7 * 24 * 3600L);
        verify(redis).setWithExpire(key, "CONNECTED", 7 * 24 * 3600L);
        verify(redis).setWithExpire(key, "FAILED", 7 * 24 * 3600L);
        verify(redis).setWithExpire(key, "NOT_CONNECTED", 7 * 24 * 3600L);
    }

    @Test
    void writeFailuresAndMissingConfigsAreIgnored() {
        PlatformImChannelConfigDO noId = new PlatformImChannelConfigDO();
        store.markConnected(noId);
        store.markConnected(null);
        verifyNoInteractions(redis);

        PlatformImChannelConfigDO config = new PlatformImChannelConfigDO();
        config.setId(50L);
        doThrow(new IllegalStateException("redis down")).when(redis)
                .setWithExpire(anyString(), anyString(), anyLong());
        store.markConnected(config);
        verify(redis).setWithExpire(eq(FeishuLongConnectionStatusStore.key(50L)), eq("CONNECTED"),
                eq(7 * 24 * 3600L));
    }
}