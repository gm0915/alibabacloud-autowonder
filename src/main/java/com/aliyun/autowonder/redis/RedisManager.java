package com.aliyun.autowonder.redis;

import com.aliyun.autowonder.util.MessageDigestUtil;
import lombok.Getter;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import redis.clients.jedis.*;
import redis.clients.jedis.exceptions.JedisConnectionException;
import redis.clients.jedis.exceptions.JedisDataException;
import redis.clients.jedis.params.XAddParams;
import redis.clients.jedis.params.XAutoClaimParams;
import redis.clients.jedis.params.XClaimParams;
import redis.clients.jedis.params.XPendingParams;
import redis.clients.jedis.params.XReadGroupParams;
import redis.clients.jedis.params.SetParams;
import redis.clients.jedis.util.SafeEncoder;

import java.io.Serializable;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

public class RedisManager extends AbstractRedisManager {

    private static final Logger LOGGER = LoggerFactory.getLogger(RedisManager.class);

    /**
     * 没有 XAUTOCLAIM 时，单次恢复最多翻过的待确认页数.
     */
    // shortcut: 8 pages of count, raise when idle entries sit past that pending window
    private static final int XAUTO_CLAIM_FALLBACK_MAX_PAGES = 8;

    @Getter
    private JedisPool jedisPool;

    private volatile boolean xautoClaimUnsupported;


    public RedisManager(JedisPool jedisPool, boolean testEnterprise) {
        this.jedisPool = jedisPool;
        if (testEnterprise) {
            LOGGER.info("Redis Enterprise version check start!");
            testEnterprise(jedisPool);
        }
        LOGGER.info("Redis Enterprise version check success!");
    }

    public <T> T get(Serializable key) {
        String strKey = stringifyKey(key);
        try (Jedis jedis = jedisPool.getResource()) {
            byte[] resp = jedis.get(strKey.getBytes(UTF8));
            if (resp == null) {
                return null;
            }
            return (T) deserialize(resp);
        }
    }

    /** Atomically returns and deletes a value encoded by this manager's existing serializer. */
    @SuppressWarnings("unchecked")
    public <T> T getAndDelete(Serializable key) {
        String strKey = stringifyKey(key);
        byte[] script = ("local value = redis.call('get', KEYS[1]); "
                + "if value then redis.call('del', KEYS[1]); end; return value").getBytes(UTF8);
        List<byte[]> keys = List.of(strKey.getBytes(UTF8));
        List<byte[]> args = List.<byte[]>of();
        try (Jedis jedis = jedisPool.getResource()) {
            Object value = jedis.eval(script, keys, args);
            return value instanceof byte[] serialized ? (T) deserialize(serialized) : null;
        }
    }

    /** Compare against the same bytes as set(), preserving a replacement owner's value. */
    public boolean compareAndDelete(Serializable key, Serializable expectedValue) {
        byte[] script = ("if redis.call('get', KEYS[1]) == ARGV[1] then "
                + "return redis.call('del', KEYS[1]) end return 0").getBytes(UTF8);
        try (Jedis jedis = jedisPool.getResource()) {
            Object result = jedis.eval(script, List.of(stringifyKey(key).getBytes(UTF8)),
                    List.of(serialize(expectedValue)));
            return result instanceof Number count && count.longValue() == 1;
        }
    }

    public boolean set(Serializable key, Serializable value, int expireSec) {
        String strKey = stringifyKey(key);
        int maxRetries = 3;
        int retryDelay = 100;

        for (int attempt = 1; attempt <= maxRetries; attempt++) {
            try (Jedis jedis = jedisPool.getResource()) {
                byte[] valueByte = serialize(value);
                LOGGER.debug("redis put key={}, value hash: {}, attempt: {}", key, MessageDigestUtil.getMD5(valueByte), attempt);

                String result;
                if (expireSec == -1) {
                    result = jedis.set(strKey.getBytes(UTF8), valueByte);
                } else {
                    result = jedis.set(strKey.getBytes(UTF8), valueByte, SetParams.setParams().ex(expireSec));
                }

                if (RET_OK.equals(result)) {
                    if (attempt > 1) {
                        LOGGER.info("Redis set succeeded on attempt {}: key={}", attempt, strKey);
                    }
                    return true;
                }
                LOGGER.warn("redis set failed. key={}, result={}, attempt={}", strKey, result, attempt);

            } catch (Exception e) {
                LOGGER.warn("Redis set error on attempt {}: key={}, error: {}", attempt, strKey, e.getMessage());

                if (attempt == maxRetries) {
                    LOGGER.error("Redis set failed after {} attempts: key={}", maxRetries, strKey, e);
                    return false;
                }

                try {
                    Thread.sleep(retryDelay * attempt);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    LOGGER.error("Redis retry interrupted: key={}", strKey);
                    return false;
                }
            }
        }
        return false;
    }

    public int setNx(Serializable key, Serializable value, int expireSec) {
        String strKey = stringifyKey(key);
        String result;
        try (Jedis jedis = jedisPool.getResource()) {
            byte[] valueByte = serialize(value);
            result = jedis.set(strKey.getBytes(UTF8), valueByte, SetParams.setParams().ex(expireSec).nx());

            if (result == null) {
                return ALREADY_EXIST;
            } else if (RET_OK.equals(result)) {
                return SUCCESS;
            }
            LOGGER.error("redis setNx error. key={}, result={}", strKey, result);
            return ERROR;
        }
    }

    public int exSet(Serializable key, Serializable value, int version, int expireSec) {
        String strKey = stringifyKey(key);
        String result;
        try (Jedis jedis = jedisPool.getResource()) {
            ExtendParams params = ExtendParams.extendParams().ex(expireSec);
            if (version <= 0) {
                params.abs(0);
            } else {
                params.ver(version);
            }
            byte[] valueByte = serialize(value);
            byte[] resp = (byte[]) jedis.sendCommand(RedisExtendCommand.EXSET, params.getByteParams(strKey.getBytes(UTF8), valueByte));

            result = SafeEncoder.encode(resp);
            if (RET_OK.equals(result)) {
                return SUCCESS;
            }
            LOGGER.error("redis exSet error. key={}, result={}", strKey, result);
            return ERROR;
        } catch (Exception e) {
            if (e.getMessage().contains("version is stale")) {
                return VER_ERR;
            }
            LOGGER.error("redis exSet error. key={}", strKey, e);
            return ERROR;
        }
    }

    public <T> T exGet(Serializable key) {
        String strKey = stringifyKey(key);
        List<byte[]> resp;
        try (Jedis jedis = jedisPool.getResource()) {
            resp = (List<byte[]>) jedis.sendCommand(RedisExtendCommand.EXGET, strKey.getBytes(UTF8));
            if (null == resp) {
                return null;
            } else if (resp.size() == 2) {
                byte[] value = resp.get(0);
                return (T) deserialize(value);
            }
            LOGGER.error("redis exGet error. key={}, result={}", strKey, resp);
            return null;
        } catch (Exception e) {
            LOGGER.error("redis exGet error. key={}", strKey, e);
            return null;
        }
    }

    public Long del(Serializable key) {
        String strKey = stringifyKey(key);
        try (Jedis jedis = jedisPool.getResource()) {
            return jedis.del(strKey.getBytes(UTF8));
        }
    }

    public boolean set(Serializable key, Serializable value) {
        String strKey = stringifyKey(key);
        try (Jedis jedis = jedisPool.getResource()) {

            byte[] valueByte = serialize(value);
            LOGGER.info("redis put key={}, value hash: {}", key, MessageDigestUtil.getMD5(valueByte));

            String result;
            result = jedis.set(strKey.getBytes(UTF8), valueByte, SetParams.setParams());
            if (RET_OK.equals(result)) {
                return true;
            }
            LOGGER.error("redis set error. key={}, result={}", strKey, result);
            return false;
        } catch (NoSuchAlgorithmException e) {
            throw new RuntimeException(e);
        }
    }

    public boolean hset(String key, String field, String value) {
        try (Jedis jedis = jedisPool.getResource()) {
            Long result = jedis.hset(key, field, value);

            if (1L == result || 0L == result) {
                return true;
            }
            LOGGER.error("redis hset error. key={},field={}, result={}", key, field, result);
            return false;
        }
    }

    public String hget(String key, String field) {
        try (Jedis jedis = jedisPool.getResource()) {
            return jedis.hget(key, field);
        }
    }

    public boolean hdel(String key, String field) {
        try (Jedis jedis = jedisPool.getResource()) {
            Long result = jedis.hdel(key, field);

            if (1L == result || 0L == result) {
                return true;
            }
            LOGGER.error("redis hdel error. key={},field={}, result={}", key, field, result);
            return false;
        }
    }

    public Map<String, String> hgetAll(String key) {
        try (Jedis jedis = jedisPool.getResource()) {
            return jedis.hgetAll(key);
        }
    }

    public boolean exists(String key) {
        try (Jedis jedis = jedisPool.getResource()) {
            return jedis.exists(key);
        }
    }

    public Object eval(String script, List<String> keys, List<String> args) {
        try (Jedis jedis = jedisPool.getResource()) {
            return jedis.eval(script, keys, args);
        }
    }

    private void testEnterprise(JedisPool jedisPool) {
        String testKey = "__testEnterprise__";
        try (Jedis jedis = jedisPool.getResource()) {
            jedis.sendCommand(RedisExtendCommand.EXGET, testKey);
        } catch (Exception e) {
            if (e.getMessage().contains("unknown command")) {
            } else {
                throw new RuntimeException("redis enterprise test fail.", e);
            }
        }
    }

    public void setExpire(String key, long expireSec) {
        try (Jedis jedis = jedisPool.getResource()) {
            jedis.expire(key, expireSec);
        }
    }

    public boolean setIfAbsent(String lockKey, String locked, Long lockExpireTime) {
        try (Jedis jedis = jedisPool.getResource()) {
            String result = jedis.set(lockKey, locked, SetParams.setParams().nx().ex(lockExpireTime));
            return "OK".equals(result);
        }
    }

    /** Acquire a distributed lock using an owner token and a millisecond TTL. */
    public boolean tryAcquireLock(String lockKey, String ownerToken, long ttlMillis) {
        if (lockKey == null || lockKey.isBlank() || ownerToken == null || ownerToken.isBlank() || ttlMillis <= 0) {
            return false;
        }
        try (Jedis jedis = jedisPool.getResource()) {
            String result = jedis.set(lockKey, ownerToken, SetParams.setParams().nx().px(ttlMillis));
            return RET_OK.equals(result);
        }
    }

    /** Release only the lock owned by {@code ownerToken}; stale owners cannot delete a renewed lock. */
    public boolean releaseLock(String lockKey, String ownerToken) {
        if (lockKey == null || ownerToken == null) {
            return false;
        }
        String script = "if redis.call('get', KEYS[1]) == ARGV[1] then "
                + "return redis.call('del', KEYS[1]) else return 0 end";
        try (Jedis jedis = jedisPool.getResource()) {
            Object result = jedis.eval(script, List.of(lockKey), List.of(ownerToken));
            return result instanceof Number && ((Number) result).longValue() == 1L;
        }
    }

    public String getString(String key) {
        try (Jedis jedis = jedisPool.getResource()) {
            return jedis.get(key);
        }
    }

    /**
     * Reads several keys in one round trip. Values come back exactly as stored, so a caller that
     * expects objects must decode each one itself; that keeps a single undecodable value from
     * failing the whole batch and lets the caller degrade just that row.
     */
    public List<byte[]> mget(java.util.Collection<String> keys) {
        if (keys == null || keys.isEmpty()) {
            return List.of();
        }
        byte[][] encoded = new byte[keys.size()][];
        int index = 0;
        for (String key : keys) {
            encoded[index++] = stringifyKey(key).getBytes(UTF8);
        }
        try (Jedis jedis = jedisPool.getResource()) {
            return jedis.mget(encoded);
        }
    }

    public void setString(String key, String value) {
        try (Jedis jedis = jedisPool.getResource()) {
            jedis.set(key, value);
        }
    }

    public long exIncrBy(String key, long increment, long expireSeconds) {
        try (Jedis jedis = jedisPool.getResource()) {
            long val = jedis.incrBy(key, increment);
            if (val == increment) {
                jedis.expire(key, expireSeconds);
            }
            return val;
        }
    }

    public void sadd(String key, String member) {
        try (Jedis jedis = jedisPool.getResource()) {
            jedis.sadd(key, member);
        }
    }

    public void srem(String key, String member) {
        try (Jedis jedis = jedisPool.getResource()) {
            jedis.srem(key, member);
        }
    }

    public java.util.Set<String> smembers(String key) {
        try (Jedis jedis = jedisPool.getResource()) {
            return jedis.smembers(key);
        }
    }

    /** Atomically replaces a set snapshot and its TTL; an empty snapshot removes the key. */
    public void replaceSetWithExpire(String key, java.util.Collection<String> members,
            long expireSeconds) {
        String script = "redis.call('del', KEYS[1]); "
                + "if #ARGV > 1 then "
                + "for i = 2, #ARGV do redis.call('sadd', KEYS[1], ARGV[i]) end; "
                + "redis.call('expire', KEYS[1], ARGV[1]); end; return 1";
        java.util.List<String> args = new java.util.ArrayList<>();
        args.add(String.valueOf(expireSeconds));
        if (members != null) {
            args.addAll(members);
        }
        eval(script, java.util.List.of(key), args);
    }

    public void setWithExpire(String key, String value, long expireSec) {
        try (Jedis jedis = jedisPool.getResource()) {
            jedis.set(key, value, SetParams.setParams().ex(expireSec));
        }
    }

    public void publish(String channel, String message) {
        try (Jedis jedis = jedisPool.getResource()) {
            jedis.publish(channel, message);
        }
    }

    public void lpush(String key, String value) {
        try (Jedis jedis = jedisPool.getResource()) {
            jedis.lpush(key, value);
        }
    }

    public String brpop(String key, int timeoutSec) {
        try (Jedis jedis = jedisPool.getResource()) {
            List<String> result = jedis.brpop(timeoutSec, key);
            return (result != null && result.size() == 2) ? result.get(1) : null;
        }
    }

    public long llen(String key) {
        try (Jedis jedis = jedisPool.getResource()) {
            return jedis.llen(key);
        }
    }

    public StreamEntryID xadd(String stream, Map<String, String> fields, long maxLen) {
        try (Jedis jedis = jedisPool.getResource()) {
            return jedis.xadd(stream, fields,
                    XAddParams.xAddParams().maxLen(maxLen).approximateTrimming());
        }
    }

    // Only acquisition may be retried. Replaying XAUTOCLAIM after a lost
    // response could claim a second batch and leave the first one stranded.
    private Jedis borrowForStreamPoll() {
        try {
            return jedisPool.getResource();
        } catch (JedisConnectionException failure) {
            Throwable cause = failure;
            while (cause != null && !(cause instanceof java.net.SocketTimeoutException)) {
                cause = cause.getCause();
            }
            if (cause == null || Thread.currentThread().isInterrupted()) throw failure;
            LOGGER.error("Redis stream connection timed out before command, borrowing once more", failure);
            return jedisPool.getResource();
        }
    }

    public void ensureConsumerGroup(String stream, String group) {
        try (Jedis jedis = borrowForStreamPoll()) {
            jedis.xgroupCreate(stream, group, StreamEntryID.LAST_ENTRY, true);
        } catch (JedisDataException e) {
            if (e.getMessage() != null && e.getMessage().contains("BUSYGROUP")) {
                return;
            }
            throw e;
        }
    }

    public List<StreamEntry> xreadGroup(String stream, String group, String consumer, int count, int blockMillis) {
        try (Jedis jedis = borrowForStreamPoll()) {
            XReadGroupParams params = XReadGroupParams.xReadGroupParams().count(count);
            if (blockMillis > 0) {
                params.block(blockMillis);
            }
            List<Map.Entry<String, List<StreamEntry>>> result = jedis.xreadGroup(
                    group,
                    consumer,
                    params,
                    Map.of(stream, StreamEntryID.UNRECEIVED_ENTRY));
            return flattenStreamEntries(result);
        }
    }

    public long xack(String stream, String group, String messageId) {
        try (Jedis jedis = jedisPool.getResource()) {
            return jedis.xack(stream, group, new StreamEntryID(messageId));
        }
    }

    /**
     * 领取空闲超过指定时间的未确认消息.
     * Redis 6.2 起用 XAUTOCLAIM；更低版本没有该命令时改用 XPENDING 与 XCLAIM，并在本进程内记住。
     *
     * @param stream 流键
     * @param group 消费组
     * @param consumer 接手的消费者
     * @param minIdleMillis 最小空闲毫秒
     * @param count 最多领取条数
     * @return 领取到的消息；没有时返回空列表
     */
    public List<StreamEntry> xautoClaim(String stream, String group, String consumer,
                                        long minIdleMillis, int count) {
        try (Jedis jedis = borrowForStreamPoll()) {
            if (xautoClaimUnsupported) {
                return claimIdlePending(jedis, stream, group, consumer, minIdleMillis, count);
            }
            try {
                Map.Entry<StreamEntryID, List<StreamEntry>> result = jedis.xautoclaim(
                        stream,
                        group,
                        consumer,
                        minIdleMillis,
                        new StreamEntryID("0-0"),
                        XAutoClaimParams.xAutoClaimParams().count(count));
                return result == null || result.getValue() == null ? List.of() : result.getValue();
            } catch (JedisDataException e) {
                if (!isUnknownXAutoClaim(e)) {
                    throw e;
                }
                xautoClaimUnsupported = true;
                LOGGER.warn("Redis does not support XAUTOCLAIM; recovering idle stream entries with XPENDING and XCLAIM");
                return claimIdlePending(jedis, stream, group, consumer, minIdleMillis, count);
            }
        }
    }

    /**
     * 按待确认列表里的空闲时间领取消息，供没有 XAUTOCLAIM 的 Redis 使用.
     *
     * @param jedis 当前连接
     * @param stream 流键
     * @param group 消费组
     * @param consumer 接手的消费者
     * @param minIdleMillis 最小空闲毫秒
     * @param count 最多领取条数
     * @return 领取到的消息；没有时返回空列表
     */
    private static List<StreamEntry> claimIdlePending(Jedis jedis, String stream, String group, String consumer,
                                                      long minIdleMillis, int count) {
        if (count <= 0) {
            return List.of();
        }
        StreamEntryID start = new StreamEntryID("0-0");
        StreamEntryID end = new StreamEntryID(Long.MAX_VALUE, Long.MAX_VALUE);
        List<StreamEntry> claimed = new ArrayList<>();
        for (int page = 0; page < XAUTO_CLAIM_FALLBACK_MAX_PAGES && claimed.size() < count; page++) {
            List<StreamPendingEntry> pending = jedis.xpending(stream, group, start, end, count, null);
            if (pending == null || pending.isEmpty()) {
                break;
            }
            List<StreamEntryID> idleIds = new ArrayList<>();
            for (StreamPendingEntry entry : pending) {
                if (page > 0 && start.equals(entry.getID())) {
                    continue;
                }
                if (entry.getIdleTime() >= minIdleMillis) {
                    idleIds.add(entry.getID());
                    if (claimed.size() + idleIds.size() >= count) {
                        break;
                    }
                }
            }
            if (!idleIds.isEmpty()) {
                List<StreamEntry> pageClaimed = jedis.xclaim(stream, group, consumer, minIdleMillis,
                        XClaimParams.xClaimParams(), idleIds.toArray(StreamEntryID[]::new));
                if (pageClaimed != null) {
                    claimed.addAll(pageClaimed);
                }
            }
            StreamEntryID last = pending.get(pending.size() - 1).getID();
            if (pending.size() < count || last.equals(start)) {
                break;
            }
            start = last;
        }
        return claimed;
    }

    /**
     * 判断异常是否表示当前 Redis 没有 XAUTOCLAIM 命令.
     *
     * @param e Redis 返回的数据异常
     * @return 消息同时包含 UNKNOWN COMMAND 和 XAUTOCLAIM 时返回 true
     */
    private static boolean isUnknownXAutoClaim(JedisDataException e) {
        String message = e.getMessage();
        if (message == null) {
            return false;
        }
        String upper = message.toUpperCase(java.util.Locale.ROOT);
        return upper.contains("UNKNOWN COMMAND") && upper.contains("XAUTOCLAIM");
    }

    public long xpendingDeliveryCount(String stream, String group, String messageId) {
        try (Jedis jedis = borrowForStreamPoll()) {
            List<StreamPendingEntry> entries = jedis.xpending(
                    stream,
                    group,
                    XPendingParams.xPendingParams()
                            .start(new StreamEntryID(messageId))
                            .end(new StreamEntryID(messageId))
                            .count(1));
            return entries == null || entries.isEmpty() ? 1L : entries.get(0).getDeliveredTimes();
        }
    }

    private static List<StreamEntry> flattenStreamEntries(List<Map.Entry<String, List<StreamEntry>>> streams) {
        if (streams == null || streams.isEmpty()) {
            return List.of();
        }
        List<StreamEntry> entries = new ArrayList<>();
        for (Map.Entry<String, List<StreamEntry>> stream : streams) {
            if (stream != null && stream.getValue() != null) {
                entries.addAll(stream.getValue());
            }
        }
        return entries;
    }
}
