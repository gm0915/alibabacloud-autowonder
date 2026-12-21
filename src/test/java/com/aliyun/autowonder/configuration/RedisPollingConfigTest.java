package com.aliyun.autowonder.configuration;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class RedisPollingConfigTest {
    @Test
    void defaultCoversShortStallsWithoutShorteningAnExistingLongTimeout() {
        assertEquals(2000, RedisConfig.pollingTimeoutMs(1000, 0));
        assertEquals(5000, RedisConfig.pollingTimeoutMs(5000, 0));
        assertEquals(2000, RedisConfig.pollingTimeoutMs(1000, -1));
        assertEquals(3500, RedisConfig.pollingTimeoutMs(1000, 3500));
    }

    @Test
    void closingThePollingPoolDoesNotCloseOnlineConnections() {
        var config = new RedisConfig();
        var online = config.redisManager("127.0.0.1", 1, null, 500, 1000, 1, 1, 0, 500, "daily");
        try (var mainPool = online.getJedisPool()) {
            var polling = config.pollingRedis("127.0.0.1", 1, null, 500, 1000, 0, 500);
            var pool = polling.manager().getJedisPool();
            try (polling) {
                assertNotSame(mainPool, pool);
                assertEquals(0, pool.getNumIdle());
                assertEquals(0, pool.getNumActive());
            }
            assertTrue(pool.isClosed());
            assertFalse(mainPool.isClosed());
        }
    }
}
