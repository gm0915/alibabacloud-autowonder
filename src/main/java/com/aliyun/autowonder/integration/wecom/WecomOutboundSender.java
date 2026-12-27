package com.aliyun.autowonder.integration.wecom;

import com.aliyun.autowonder.im.PlatformImChannelConfigDO;
import com.aliyun.autowonder.im.PlatformImChannelConfigService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.Objects;
import java.util.UUID;

/**
 * Resolves the single WeCom notification row and sends through the owned long connection.
 *
 * <p>Every send goes through the durable per-config queue, whichever instance originates it: the
 * frame is inserted under a stable logical key first, so a retried business send resolves to the
 * same row instead of a second frame. The instance that owns the bot lease claims that row and
 * writes it over its single socket; other instances wait for the owner's result.</p>
 *
 * <p>A waiting caller may give up before the owner picks the frame up. That is not a delivery
 * failure: the row stays queued and the owner sends it exactly once when it takes over. Only a row
 * still in flight, i.e. claimed and not yet requeued so its frame may already have left the socket,
 * is reported as an unknown outcome and withdrawn.</p>
 */
@Component
public class WecomOutboundSender {
    private static final Logger log = LoggerFactory.getLogger(WecomOutboundSender.class);

    static final String QUEUE_WAIT_TIMEOUT = "queueWaitTimeout";
    static final String QUEUE_TIMEOUT = "queueTimeout";
    static final long MAX_POLL_MILLIS = 500L;

    private final PlatformImChannelConfigService imConfigs;
    private final WecomLongConnectionClientManager connections;
    private final WecomOutboundQueue queue;
    private final long waitMillis;
    private final long pollMillis;
    private final Sleeper sleeper;

    @Autowired
    public WecomOutboundSender(PlatformImChannelConfigService imConfigs,
                               WecomLongConnectionClientManager connections,
                               WecomOutboundQueue queue,
                               @Value("${autowonder.wecom.outbound.wait-ms:10000}") long waitMillis,
                               @Value("${autowonder.wecom.outbound.poll-ms:50}") long pollMillis) {
        this(imConfigs, connections, queue, waitMillis, pollMillis, Thread::sleep);
    }

    WecomOutboundSender(PlatformImChannelConfigService imConfigs,
                        WecomLongConnectionClientManager connections) {
        this(imConfigs, connections, null, 0L, 1L, millis -> { });
    }

    WecomOutboundSender(PlatformImChannelConfigService imConfigs,
                        WecomLongConnectionClientManager connections, WecomOutboundQueue queue,
                        long waitMillis, long pollMillis, Sleeper sleeper) {
        this.imConfigs = imConfigs;
        this.connections = connections;
        this.queue = queue;
        this.waitMillis = waitMillis;
        this.pollMillis = pollMillis;
        this.sleeper = sleeper;
    }

    /**
     * A dispatched send: already settled for a reused row ({@code requestId} set) or queued for the
     * owner ({@code configId} + {@code logicalKey}). {@link #complete} turns it into the provider
     * request id.
     */
    public record Delivery(Long configId, String logicalKey, String requestId) {
        static Delivery sent(String requestId) {
            return new Delivery(null, null, requestId);
        }
    }

    public PlatformImChannelConfigDO currentConfig() {
        return imConfigs.findEnabled("WECOM");
    }

    public String sendText(PlatformImChannelConfigDO config, String chatId, int chatType,
                           String text) {
        return sendText(config, chatId, chatType, text, null);
    }

    /** {@code logicalKey} makes a retried business send resolve to the same queued frame. */
    public String sendText(PlatformImChannelConfigDO config, String chatId, int chatType,
                           String text, String logicalKey) {
        return complete(dispatch(config, chatId, chatType, text, logicalKey));
    }

    /**
     * Records the frame under its logical key and returns without writing it. The owner claims the
     * row in {@link #complete} after the caller's delivery fence commits, so no network round trip
     * happens while binding and config rows are locked.
     */
    public Delivery dispatch(PlatformImChannelConfigDO config, String chatId, int chatType,
                             String text, String logicalKey) {
        if (!WecomLongConnectionClientManager.isEnabled(config)) {
            throw WecomDeliveryFailure.permanent("channelNotReady");
        }
        if (!hasText(chatId) || !hasText(text)) {
            throw WecomDeliveryFailure.permanent("targetMissing");
        }
        Long configId = config.getId();
        String key = resolveLogicalKey(logicalKey);
        if (queue == null) {
            if (connections.isOwner(configId)) {
                return Delivery.sent(connections.sendText(configId, chatId, chatType, text));
            }
            throw WecomDeliveryFailure.retryable("connectionUnavailable");
        }
        queue.enqueue(configId, key, chatId, chatType, text, routeVersion(config));
        WecomOutboundMessage row = queue.findByKey(configId, key);
        if (row == null) {
            return new Delivery(configId, key, null);
        }
        if (WecomOutboundQueue.STATUS_SENT.equals(row.status())) {
            return new Delivery(configId, key, row.requestId());
        }
        rejectSettled(row);
        return new Delivery(configId, key, null);
    }

    /**
     * Waits for the owner to finish a queued send. On the owning instance it claims a still
     * pending row and writes it here, so the caller sees the provider request id; any other
     * instance, and a row another drainer already claimed, is awaited instead of being resent.
     */
    public String complete(Delivery delivery) {
        if (delivery == null) {
            throw new IllegalStateException("WeCom delivery was not dispatched");
        }
        if (delivery.requestId() != null) {
            return delivery.requestId();
        }
        long configId = delivery.configId();
        String key = delivery.logicalKey();
        WecomOutboundMessage row = queue.findByKey(configId, key);
        if (row != null) {
            if (WecomOutboundQueue.STATUS_SENT.equals(row.status())) {
                return row.requestId();
            }
            rejectSettled(row);
            if (WecomOutboundQueue.STATUS_PENDING.equals(row.status())
                    && connections.isOwner(configId)) {
                return sendClaimed(configId, row);
            }
        }
        return awaitQueued(configId, key);
    }

    /**
     * Claims the queued row exclusively and writes it over the owned socket. A lost claim means
     * another drainer is already handling the frame, so this caller waits for that outcome rather
     * than writing a duplicate.
     */
    private String sendClaimed(long configId, WecomOutboundMessage row) {
        long leaseUntil = System.currentTimeMillis() + WecomOutboundDispatcher.CLAIM_LEASE_MILLIS;
        if (queue.claim(row.id(), row.attempts(), leaseUntil) == 0) {
            return awaitQueued(configId, row.logicalKey());
        }
        int attempts = row.attempts() + 1;
        try {
            WecomOutboundDispatcher.requireCurrentRoute(imConfigs, row);
            String requestId = connections.sendText(configId, row.chatId(), row.chatType(),
                    row.content());
            persist(row.id(), attempts, WecomOutboundQueue.STATUS_SENT, requestId, null);
            return requestId;
        } catch (WecomDeliveryFailure failure) {
            switch (failure.getCategory()) {
                case RETRYABLE, RATE_LIMITED -> {
                    if (attempts >= WecomOutboundDispatcher.MAX_ATTEMPTS) {
                        persist(row.id(), attempts, WecomOutboundQueue.STATUS_FAILED, null,
                                failure.storedCode());
                    } else {
                        requeue(row.id(), attempts, System.currentTimeMillis()
                                        + WecomOutboundDispatcher.retryDelayMillis(failure, attempts),
                                failure.storedCode());
                    }
                    throw failure;
                }
                case UNKNOWN -> {
                    persist(row.id(), attempts, WecomOutboundQueue.STATUS_UNKNOWN, null,
                            failure.storedCode());
                    throw failure;
                }
                default -> {
                    persist(row.id(), attempts, WecomOutboundQueue.STATUS_FAILED, null,
                            failure.storedCode());
                    throw failure;
                }
            }
        } catch (RuntimeException e) {
            WecomDeliveryFailure unknown = WecomDeliveryFailure.unknown("dispatchFailure");
            persist(row.id(), attempts, WecomOutboundQueue.STATUS_UNKNOWN, null,
                    unknown.storedCode());
            throw unknown;
        }
    }

    private String awaitQueued(Long configId, String key) {
        long deadline = System.currentTimeMillis() + waitMillis;
        long poll = Math.max(1L, pollMillis);
        while (true) {
            WecomOutboundMessage row = queue.findByKey(configId, key);
            if (row != null) {
                if (WecomOutboundQueue.STATUS_SENT.equals(row.status())) {
                    return row.requestId();
                }
                if (WecomOutboundQueue.STATUS_FAILED.equals(row.status())) {
                    throw WecomDeliveryFailure.fromStoredCode(row.errorCode());
                }
                if (WecomOutboundQueue.STATUS_UNKNOWN.equals(row.status())) {
                    WecomDeliveryFailure failure =
                            WecomDeliveryFailure.fromStoredCode(row.errorCode());
                    throw failure.isUnknown() ? failure : WecomDeliveryFailure.unknown(failure.getCode());
                }
            }
            long remaining = deadline - System.currentTimeMillis();
            if (remaining <= 0) {
                throw timeoutFailure(configId, key, row);
            }
            try {
                sleeper.sleep(Math.min(poll, remaining));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw timeoutFailure(configId, key, queue.findByKey(configId, key));
            }
            poll = Math.min(MAX_POLL_MILLIS, poll * 2);
        }
    }

    /**
     * The caller's wait window elapsed. A row that is still PENDING was never written: retryable
     * and rate-limited failures are requeued before the frame reaches the socket, so an earlier
     * attempt count does not mean the frame left it. Such a row stays queued and the failure is
     * retryable; the owner sends it once it takes over and a caller retry resolves to the same row.
     * Only an in-flight claim (SENDING) is withdrawn as UNKNOWN, because its frame may already have
     * left the socket.
     */
    private WecomDeliveryFailure timeoutFailure(Long configId, String key,
                                                WecomOutboundMessage row) {
        if (!frameMayHaveBeenWritten(row)) {
            log.warn("WeCom outbound still queued after the wait window configId={} key={}",
                    configId, key);
            return WecomDeliveryFailure.retryable(QUEUE_WAIT_TIMEOUT);
        }
        WecomDeliveryFailure failure = WecomDeliveryFailure.unknown(QUEUE_TIMEOUT);
        queue.markUnknownIfAttempted(configId, key, failure.storedCode());
        log.warn("WeCom outbound wait timed out after a claimed attempt configId={} key={}",
                configId, key);
        return failure;
    }

    private static boolean frameMayHaveBeenWritten(WecomOutboundMessage row) {
        return row != null && WecomOutboundQueue.STATUS_SENDING.equals(row.status());
    }

    /** A settled row must never be written again: replaying it would duplicate the message. */
    private static void rejectSettled(WecomOutboundMessage row) {
        if (WecomOutboundQueue.STATUS_FAILED.equals(row.status())) {
            throw WecomDeliveryFailure.fromStoredCode(row.errorCode());
        }
        if (WecomOutboundQueue.STATUS_UNKNOWN.equals(row.status())) {
            WecomDeliveryFailure failure = WecomDeliveryFailure.fromStoredCode(row.errorCode());
            throw failure.isUnknown() ? failure : WecomDeliveryFailure.unknown(failure.getCode());
        }
    }

    private void persist(long id, int attempts, String status, String requestId, String errorCode) {
        if (queue.finish(id, attempts, status, requestId, errorCode) == 0) {
            log.warn("WeCom outbound state not persisted outboundId={} status={} attempts={}",
                    id, status, attempts);
        }
    }

    private void requeue(long id, int attempts, long availableAtMillis, String errorCode) {
        if (queue.requeue(id, attempts, availableAtMillis, errorCode) == 0) {
            log.warn("WeCom outbound requeue not persisted outboundId={} attempts={}", id, attempts);
        }
    }

    private static String resolveLogicalKey(String requested) {
        if (hasText(requested)) {
            return requested;
        }
        log.warn("WeCom outbound send without a stable logical key; a retry cannot deduplicate");
        return "adhoc-" + UUID.randomUUID();
    }

    public static boolean sameConfig(PlatformImChannelConfigDO config,
                                     PlatformImChannelConfigDO other) {
        return config != null && other != null && Objects.equals(config.getId(), other.getId())
                && Objects.equals(config.getAppKey(), other.getAppKey());
    }

    private static long routeVersion(PlatformImChannelConfigDO config) {
        return config.getRouteVersion() == null ? 0L : config.getRouteVersion();
    }

    private static boolean hasText(String value) {
        return value != null && !value.isBlank();
    }

    interface Sleeper {
        void sleep(long millis) throws InterruptedException;
    }
}
