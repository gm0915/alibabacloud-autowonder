package com.aliyun.autowonder.integration.wecom;

import com.aliyun.autowonder.im.PlatformImChannelConfigDO;
import com.aliyun.autowonder.im.PlatformImChannelConfigService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import javax.annotation.PreDestroy;
import java.util.List;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Drains the durable outbound queue on the instance that owns the WeCom connection. A stale
 * SENDING row (the previous owner died after writing the frame) becomes UNKNOWN instead of being
 * resent, so a crash cannot duplicate a message the provider may already have delivered.
 *
 * <p>Sends wait for the provider acknowledgement, so the drain runs on its own daemon thread
 * instead of the shared scheduler that also renews the connection lease.</p>
 */
@Component
public class WecomOutboundDispatcher {
    private static final Logger log = LoggerFactory.getLogger(WecomOutboundDispatcher.class);
    static final int BATCH_SIZE = 5;
    static final int MAX_ATTEMPTS = 5;
    static final long CLAIM_LEASE_MILLIS = 120_000L;
    static final long RETRY_BASE_MILLIS = 2_000L;
    static final long RATE_LIMIT_BASE_MILLIS = 30_000L;
    static final long RETRY_MAX_MILLIS = 120_000L;
    static final long STALE_AFTER_MILLIS = 30L * 60L * 1000L;

    private final PlatformImChannelConfigService imConfigs;
    private final WecomLongConnectionClientManager connections;
    private final WecomOutboundQueue queue;
    private final AtomicBoolean draining = new AtomicBoolean();
    private Executor executor;

    // Explicit annotation: a second (test) constructor without it makes Spring 2.7 look for a
    // no-arg constructor and fail the whole context refresh.
    @Autowired
    public WecomOutboundDispatcher(PlatformImChannelConfigService imConfigs,
                                   WecomLongConnectionClientManager connections,
                                   WecomOutboundQueue queue) {
        this.imConfigs = imConfigs;
        this.connections = connections;
        this.queue = queue;
        this.executor = newDaemonExecutor();
    }

    /** Test seam for observing scheduled submissions; production always uses the daemon executor. */
    void useExecutor(Executor executor) {
        this.executor = executor;
    }

    private static ExecutorService newDaemonExecutor() {
        return Executors.newSingleThreadExecutor(runnable -> {
            Thread thread = new Thread(runnable, "wecom-outbound-drain");
            thread.setDaemon(true);
            return thread;
        });
    }

    @Scheduled(fixedDelayString = "${autowonder.wecom.outbound.drain-ms:1000}",
            initialDelayString = "${autowonder.wecom.outbound.initial-delay-ms:10000}")
    public void drain() {
        if (!draining.compareAndSet(false, true)) {
            return;
        }
        try {
            executor.execute(() -> {
                try {
                    drainNow();
                } catch (RuntimeException e) {
                    log.warn("WeCom outbound drain failed errorType={}", e.getClass().getSimpleName());
                } finally {
                    draining.set(false);
                }
            });
        } catch (RuntimeException e) {
            draining.set(false);
            log.warn("WeCom outbound drain rejected errorType={}", e.getClass().getSimpleName());
        }
    }

    void drainNow() {
        PlatformImChannelConfigDO config = imConfigs.findNotify("WECOM");
        if (!WecomLongConnectionClientManager.isEnabled(config) || !connections.isOwner(config.getId())) {
            return;
        }
        queue.invalidateRoute(config.getId(), routeVersion(config),
                WecomDeliveryFailure.permanent("routeChanged").storedCode());
        queue.invalidateStale(config.getId(),
                System.currentTimeMillis() - STALE_AFTER_MILLIS,
                WecomDeliveryFailure.permanent("staleQueuedMessage").storedCode());
        List<WecomOutboundMessage> due = queue.due(config.getId(), BATCH_SIZE);
        for (WecomOutboundMessage row : due) {
            drainOne(config, row);
        }
    }

    private void drainOne(PlatformImChannelConfigDO config, WecomOutboundMessage row) {
        if (WecomOutboundQueue.STATUS_SENDING.equals(row.status())) {
            persist(row.id(), row.attempts(), WecomOutboundQueue.STATUS_UNKNOWN, row.requestId(),
                    WecomDeliveryFailure.unknown("staleLease").storedCode());
            log.warn("WeCom outbound outcome unknown outboundId={} reason=staleLease", row.id());
            return;
        }
        long leaseUntil = System.currentTimeMillis() + CLAIM_LEASE_MILLIS;
        if (queue.claim(row.id(), row.attempts(), leaseUntil) == 0) {
            return;
        }
        int attempts = row.attempts() + 1;
        try {
            requireCurrentRoute(imConfigs, row);
            String requestId = connections.sendText(config.getId(), row.chatId(), row.chatType(),
                    row.content());
            persist(row.id(), attempts, WecomOutboundQueue.STATUS_SENT, requestId, null);
        } catch (WecomDeliveryFailure failure) {
            handleFailure(row, attempts, failure);
        } catch (RuntimeException e) {
            log.warn("WeCom outbound send failed outboundId={} errorType={}", row.id(),
                    e.getClass().getSimpleName());
            retryOrFail(row, attempts, WecomDeliveryFailure.unknown("dispatchFailure"));
        }
    }

    /** A lease can outlive a mode switch. Recheck each claimed frame just before writing it. */
    static void requireCurrentRoute(PlatformImChannelConfigService configs, WecomOutboundMessage row) {
        PlatformImChannelConfigDO current;
        try {
            current = configs.findNotify("WECOM");
        } catch (RuntimeException e) {
            throw WecomDeliveryFailure.retryable("routeUnavailable");
        }
        if (!WecomLongConnectionClientManager.isEnabled(current)
                || !row.platformConfigId().equals(current.getId())
                || row.routeVersion() != routeVersion(current)) {
            throw WecomDeliveryFailure.permanent("routeChanged");
        }
    }

    private void handleFailure(WecomOutboundMessage row, int attempts,
                               WecomDeliveryFailure failure) {
        switch (failure.getCategory()) {
            case RETRYABLE, RATE_LIMITED -> retryOrFail(row, attempts, failure);
            case UNKNOWN -> {
                persist(row.id(), attempts, WecomOutboundQueue.STATUS_UNKNOWN, null,
                        failure.storedCode());
                log.warn("WeCom outbound outcome unknown outboundId={} code={}", row.id(),
                        failure.getCode());
            }
            default -> {
                persist(row.id(), attempts, WecomOutboundQueue.STATUS_FAILED, null,
                        failure.storedCode());
                log.warn("WeCom outbound failed outboundId={} code={}", row.id(), failure.getCode());
            }
        }
    }

    private void retryOrFail(WecomOutboundMessage row, int attempts,
                             WecomDeliveryFailure failure) {
        if (attempts >= MAX_ATTEMPTS) {
            persist(row.id(), attempts, WecomOutboundQueue.STATUS_FAILED, null,
                    failure.storedCode());
            return;
        }
        if (queue.requeue(row.id(), attempts,
                System.currentTimeMillis() + retryDelayMillis(failure, attempts),
                failure.storedCode()) == 0) {
            log.warn("WeCom outbound requeue not persisted outboundId={} attempts={}",
                    row.id(), attempts);
        }
    }

    /** Backoff for a retryable or rate-limited send; shared with the owner's inline send path. */
    static long retryDelayMillis(WecomDeliveryFailure failure, int attempts) {
        long base = failure.getCategory() == WecomDeliveryFailure.Category.RATE_LIMITED
                ? RATE_LIMIT_BASE_MILLIS : RETRY_BASE_MILLIS;
        return Math.min(RETRY_MAX_MILLIS, base << Math.min(attempts - 1, 6));
    }

    private void persist(long id, int attempts, String status, String requestId, String errorCode) {
        if (queue.finish(id, attempts, status, requestId, errorCode) == 0) {
            log.warn("WeCom outbound state not persisted outboundId={} status={} attempts={}",
                    id, status, attempts);
        }
    }

    @PreDestroy
    void shutdown() {
        if (executor instanceof ExecutorService service) {
            service.shutdownNow();
        }
    }

    private static long routeVersion(PlatformImChannelConfigDO config) {
        return config.getRouteVersion() == null ? 0L : config.getRouteVersion();
    }
}
