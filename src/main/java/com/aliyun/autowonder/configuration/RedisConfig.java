package com.aliyun.autowonder.configuration;

import com.aliyun.autowonder.redis.RedisManager;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.cache.annotation.EnableCaching;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import redis.clients.jedis.JedisPool;
import redis.clients.jedis.JedisPoolConfig;
import redis.clients.jedis.Protocol;

@EnableCaching
@Configuration
public class RedisConfig {

    private static final int POLLING_CONNECTIONS = 3;

    @Bean("redisManager")
    public RedisManager redisManager(@Value("${spring.redis-meta.host:localhost}") String hostName,
                                     @Value("${spring.redis-meta.port:6379}") int port,
                                     @Value("${spring.redis-meta.password:123456}") String password,
                                     @Value("${spring.redis-meta.connectTimeoutMs:2000}") int connectTimeoutMs,
                                     @Value("${spring.redis-meta.socketTimeoutMs:5000}") int socketTimeoutMs,
                                     @Value("${spring.redis-meta.poolMaxTotal}") int poolMaxTotal,
                                     @Value("${spring.redis-meta.poolMaxIdle:100}") int poolMaxIdle,
                                     @Value("${spring.redis-meta.poolMinIdle:8}") int poolMinIdle,
                                     @Value("${spring.redis-meta.poolMaxWaitMs:2000}") long poolMaxWaitMs,
                                     @Value("${application.env:daily}") String env) {

        JedisPool pool = newPool(hostName, port, password, connectTimeoutMs, socketTimeoutMs,
                poolMaxTotal, poolMaxIdle, poolMinIdle, poolMaxWaitMs);
        return new RedisManager(pool, !"daily".equals(env));
    }

    // A distinct bean type keeps every existing RedisManager injection on the online pool.
    public record PollingRedis(RedisManager manager) implements AutoCloseable {
        @Override
        public void close() {
            manager.getJedisPool().close();
        }
    }

    @Bean
    public PollingRedis pollingRedis(@Value("${spring.redis-meta.host:localhost}") String hostName,
                                     @Value("${spring.redis-meta.port:6379}") int port,
                                     @Value("${spring.redis-meta.password:123456}") String password,
                                     @Value("${spring.redis-meta.connectTimeoutMs:2000}") int connectTimeoutMs,
                                     @Value("${spring.redis-meta.socketTimeoutMs:5000}") int socketTimeoutMs,
                                     @Value("${spring.redis-meta.pollSocketTimeoutMs:0}") int pollSocketTimeoutMs,
                                     @Value("${spring.redis-meta.poolMaxWaitMs:2000}") long poolMaxWaitMs) {
        // One slot per background loop (scheduled start, new messages, stale claims).
        // Keep those sockets reusable when the three loops wake up together.
        JedisPool pool = newPool(hostName, port, password, connectTimeoutMs,
                pollingTimeoutMs(socketTimeoutMs, pollSocketTimeoutMs),
                POLLING_CONNECTIONS, POLLING_CONNECTIONS, 0, poolMaxWaitMs);
        return new PollingRedis(new RedisManager(pool, false));
    }

    static int pollingTimeoutMs(int socketTimeoutMs, int overrideMs) {
        return overrideMs > 0 ? overrideMs : Math.max(2000, socketTimeoutMs);
    }

    private static JedisPool newPool(String hostName, int port, String password, int connectTimeoutMs,
                                     int socketTimeoutMs, int poolMaxTotal, int poolMaxIdle,
                                     int poolMinIdle, long poolMaxWaitMs) {
        JedisPoolConfig poolConfig = new JedisPoolConfig();
        poolConfig.setMaxTotal(poolMaxTotal);
        // Keep low-load instances small; cap idle settings when maxTotal is overridden.
        int maxIdle = Math.max(0, Math.min(poolMaxIdle, poolMaxTotal));
        poolConfig.setMaxIdle(maxIdle);
        poolConfig.setMinIdle(Math.max(0, Math.min(poolMinIdle, maxIdle)));
        // Fail fast when the pool is drained: a long borrow wait turns one Redis hiccup into
        // every-caller pile-up and exhausts the pool (35min worker stall incident).
        poolConfig.setMaxWaitMillis(poolMaxWaitMs > 0 ? poolMaxWaitMs : 2000L);
        poolConfig.setTestOnBorrow(true);
        // Borrow validation still rejects stale sockets. Avoid another synchronous PING
        // on every return: a heartbeat borrows/returns connections several times.
        poolConfig.setTestOnReturn(false);
        poolConfig.setTestWhileIdle(true);
        poolConfig.setTimeBetweenEvictionRunsMillis(30000);
        poolConfig.setMinEvictableIdleTimeMillis(60000);

        return new JedisPool(poolConfig, hostName, port, connectTimeoutMs, socketTimeoutMs, optionalPassword(password),
                Protocol.DEFAULT_DATABASE, null);
    }

    static String optionalPassword(String password) {
        return password == null || password.isBlank() ? null : password;
    }
}
