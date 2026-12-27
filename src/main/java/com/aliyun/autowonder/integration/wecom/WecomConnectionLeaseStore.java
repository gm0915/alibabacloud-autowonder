package com.aliyun.autowonder.integration.wecom;

import com.aliyun.autowonder.redis.RedisManager;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.lang.management.ManagementFactory;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;

/**
 * Cross-instance ownership of the one WeCom bot connection. A Redis lease with a monotonically
 * increasing fencing token decides which instance may keep the WebSocket open: every callback and
 * send re-checks the token so a paused or stale owner can never act after another instance took
 * over.
 */
@Component
public class WecomConnectionLeaseStore {
    private static final Logger log = LoggerFactory.getLogger(WecomConnectionLeaseStore.class);
    static final String OWNER_KEY_PREFIX = "wecom:long-connection:owner:";
    static final String EPOCH_KEY_PREFIX = "wecom:long-connection:epoch:";

    /**
     * Acquires the lease or renews the lease already owned by this instance. The token is taken
     * from a dedicated counter so it only grows across owners. The route version is refreshed on
     * renewal: a bot identity change keeps the owner but forces the snapshot comparison to rebuild
     * the connection.
     */
    private static final String ACQUIRE_SCRIPT = String.join(" ",
            "local current = redis.call('get', KEYS[1])",
            "if current then",
            "  local sep = string.find(current, '|', 1, true)",
            "  if sep and string.sub(current, 1, sep - 1) == ARGV[1] then",
            "    local rest = string.sub(current, sep + 1)",
            "    local sep2 = string.find(rest, '|', 1, true)",
            "    local token = sep2 and string.sub(rest, 1, sep2 - 1) or rest",
            "    local value = ARGV[1] .. '|' .. token .. '|' .. ARGV[2]",
            "    redis.call('set', KEYS[1], value, 'PX', ARGV[3])",
            "    return value",
            "  end",
            "  return false",
            "end",
            "local token = redis.call('incr', KEYS[2])",
            "local value = ARGV[1] .. '|' .. token .. '|' .. ARGV[2]",
            "redis.call('set', KEYS[1], value, 'PX', ARGV[3])",
            "return value");

    private static final String CURRENT_SCRIPT = String.join(" ",
            "local current = redis.call('get', KEYS[1])",
            "if current == ARGV[1] then return 1 else return 0 end");

    private final RedisManager redis;
    private final String instanceId;
    private final long ttlMillis;

    @Autowired
    public WecomConnectionLeaseStore(RedisManager redis,
                                     @Value("${autowonder.wecom.long-connection.lease-ttl-ms:30000}")
                                     long ttlMillis) {
        this(redis, defaultInstanceId(), ttlMillis);
    }

    WecomConnectionLeaseStore(RedisManager redis, String instanceId, long ttlMillis) {
        this.redis = redis;
        this.instanceId = instanceId;
        this.ttlMillis = ttlMillis;
    }

    /**
     * Returns the lease held by this instance, or {@code null} when another instance owns the
     * connection. Redis failures propagate so the caller can keep an existing connection instead of
     * opening a second subscription.
     */
    public Lease acquireOrRenew(Long configId, long routeVersion) {
        if (configId == null) {
            return null;
        }
        Object raw = redis.eval(ACQUIRE_SCRIPT,
                List.of(ownerKey(configId), epochKey(configId)),
                List.of(instanceId, Long.toString(routeVersion), Long.toString(ttlMillis)));
        String value = stringValue(raw);
        if (value == null) {
            return null;
        }
        return parse(configId, value);
    }

    /** Fencing check used before every frame callback and before every send. */
    public boolean isCurrent(Lease lease) {
        if (lease == null) {
            return false;
        }
        try {
            Object raw = redis.eval(CURRENT_SCRIPT, List.of(ownerKey(lease.configId())),
                    List.of(lease.value()));
            return raw instanceof Number number && number.longValue() == 1L;
        } catch (RuntimeException e) {
            // A Redis outage must not take every outbound message down with it; the next renewal
            // restores strict fencing as soon as the lease store is reachable again.
            log.warn("WeCom lease check failed configId={} errorType={}", lease.configId(),
                    e.getClass().getSimpleName());
            return true;
        }
    }

    public void release(Lease lease) {
        if (lease == null) {
            return;
        }
        try {
            redis.releaseLock(ownerKey(lease.configId()), lease.value());
        } catch (RuntimeException e) {
            log.warn("WeCom lease release failed configId={} errorType={}", lease.configId(),
                    e.getClass().getSimpleName());
        }
    }

    public String instanceId() {
        return instanceId;
    }

    static Lease parse(Long configId, String value) {
        String[] parts = value.split("\\|", -1);
        if (parts.length < 3) {
            return null;
        }
        try {
            return new Lease(configId, parts[0], Long.parseLong(parts[1]),
                    Long.parseLong(parts[2]), value);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static String stringValue(Object raw) {
        if (raw instanceof byte[] bytes) {
            return new String(bytes, StandardCharsets.UTF_8);
        }
        return raw instanceof String text ? text : null;
    }

    static String ownerKey(Long configId) {
        return OWNER_KEY_PREFIX + configId;
    }

    static String epochKey(Long configId) {
        return EPOCH_KEY_PREFIX + configId;
    }

    private static String defaultInstanceId() {
        String runtime;
        try {
            runtime = ManagementFactory.getRuntimeMXBean().getName();
        } catch (RuntimeException e) {
            runtime = "unknown";
        }
        return runtime + ":" + UUID.randomUUID();
    }

    public record Lease(Long configId, String owner, long token, long routeVersion, String value) {
    }
}