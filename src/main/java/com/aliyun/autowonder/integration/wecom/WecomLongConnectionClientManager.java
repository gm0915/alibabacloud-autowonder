package com.aliyun.autowonder.integration.wecom;

import com.aliyun.autowonder.im.PlatformImChannelConfigDO;
import com.aliyun.autowonder.im.PlatformImChannelConfigService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import javax.annotation.PreDestroy;
import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Random;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Owns the one WeCom smart-bot long connection of the platform.
 *
 * <p>Ownership is a Redis lease with a fencing token, so only one instance subscribes the bot.
 * Inbound frames are handed to a separate executor: the socket reader must return immediately or
 * the JDK transport never delivers the acknowledgement that a command reply is waiting for.
 * Lost sockets (error or server close), idle half-open sockets and failed handshakes are rebuilt
 * with exponential backoff and jitter. Outbound failures are classified: an unacknowledged frame is
 * "unknown" and never resent automatically.</p>
 */
@Component
public class WecomLongConnectionClientManager {
    private static final Logger log = LoggerFactory.getLogger(WecomLongConnectionClientManager.class);
    /** Official WeCom smart-bot endpoint; overridable via {@code autowonder.wecom.long-connection.url}. */
    public static final String DEFAULT_URL = "wss://openws.work.weixin.qq.com";

    static final long DEFAULT_ACK_TIMEOUT_MS = 5000L;
    static final long DEFAULT_HEARTBEAT_MS = 25_000L;
    static final long DEFAULT_IDLE_TIMEOUT_MS = 90_000L;
    static final long DEFAULT_BACKOFF_BASE_MS = 2_000L;
    static final long DEFAULT_BACKOFF_MAX_MS = 60_000L;
    private static final int MAX_BACKOFF_ATTEMPTS = 6;

    private static final List<Integer> AUTH_CODES = List.of(40001, 40014, 42001, 41001);
    private static final List<Integer> RATE_LIMIT_CODES = List.of(45009, 45011, 45033);
    private static final List<Integer> TARGET_CODES = List.of(81013, 60111, 60121);

    private final PlatformImChannelConfigService imConfigs;
    private final WecomConnectionStatusStore statusStore;
    private final WecomSocketTransportFactory factory;
    private final WecomConnectionLeaseStore leaseStore;
    private final Map<Long, Client> clients = new ConcurrentHashMap<>();
    private final Map<String, Pending> pending = new ConcurrentHashMap<>();
    private final Map<Long, Integer> retryAttempts = new ConcurrentHashMap<>();
    private final Map<Long, Long> nextAttemptAt = new ConcurrentHashMap<>();
    private final Random jitter = new Random();
    private final long ackTimeoutMs;
    private final Tuning tuning;
    private final Clock clock;
    private final Executor inboundExecutor;
    private final String url;
    private WecomInboundRouter inboundRouter;

    @Autowired
    public WecomLongConnectionClientManager(
            PlatformImChannelConfigService imConfigs,
            WecomConnectionStatusStore statusStore,
            WecomSocketTransportFactory factory,
            WecomConnectionLeaseStore leaseStore,
            @Value("${autowonder.wecom.long-connection.ack-timeout-ms:5000}") long ackTimeoutMs,
            @Value("${autowonder.wecom.long-connection.heartbeat-ms:25000}") long heartbeatMs,
            @Value("${autowonder.wecom.long-connection.idle-timeout-ms:90000}") long idleTimeoutMs,
            @Value("${autowonder.wecom.long-connection.backoff-base-ms:2000}") long backoffBaseMs,
            @Value("${autowonder.wecom.long-connection.backoff-max-ms:60000}") long backoffMaxMs,
            @Value("${autowonder.wecom.long-connection.url:" + DEFAULT_URL + "}") String url) {
        this(imConfigs, statusStore, factory, leaseStore, ackTimeoutMs,
                new Tuning(heartbeatMs, idleTimeoutMs, backoffBaseMs, backoffMaxMs),
                Clock.systemUTC(), defaultInboundExecutor(), url);
    }

    WecomLongConnectionClientManager(PlatformImChannelConfigService imConfigs,
                                     WecomConnectionStatusStore statusStore,
                                     WecomSocketTransportFactory factory,
                                     WecomConnectionLeaseStore leaseStore,
                                     long ackTimeoutMs) {
        this(imConfigs, statusStore, factory, leaseStore, ackTimeoutMs, Tuning.defaults(),
                Clock.systemUTC(), Runnable::run);
    }

    WecomLongConnectionClientManager(PlatformImChannelConfigService imConfigs,
                                     WecomConnectionStatusStore statusStore,
                                     WecomSocketTransportFactory factory,
                                     WecomConnectionLeaseStore leaseStore,
                                     long ackTimeoutMs, Tuning tuning, Clock clock,
                                     Executor inboundExecutor) {
        this(imConfigs, statusStore, factory, leaseStore, ackTimeoutMs, tuning, clock,
                inboundExecutor, DEFAULT_URL);
    }

    WecomLongConnectionClientManager(PlatformImChannelConfigService imConfigs,
                                     WecomConnectionStatusStore statusStore,
                                     WecomSocketTransportFactory factory,
                                     WecomConnectionLeaseStore leaseStore,
                                     long ackTimeoutMs, Tuning tuning, Clock clock,
                                     Executor inboundExecutor, String url) {
        this.imConfigs = imConfigs;
        this.statusStore = statusStore;
        this.factory = factory;
        this.leaseStore = leaseStore;
        this.ackTimeoutMs = ackTimeoutMs;
        this.tuning = tuning;
        this.clock = clock;
        this.inboundExecutor = inboundExecutor;
        this.url = url;
    }

    /** Setter keeps the connection manager independent from inbound delivery beans. */
    @Autowired(required = false)
    void setInboundRouter(WecomInboundRouter router) {
        this.inboundRouter = router;
    }

    /** Explicit start (liveness probe, tests): bypasses the reconnect backoff window. */
    public synchronized void start(PlatformImChannelConfigDO config) {
        reconcileInternal(config, true);
    }

    public synchronized void stop(PlatformImChannelConfigDO config) {
        if (config == null || config.getId() == null) {
            return;
        }
        stopClient(config.getId(), true);
    }

    public synchronized void stopAll() {
        for (Map.Entry<Long, Client> entry : List.copyOf(clients.entrySet())) {
            stopClient(entry.getKey(), true);
        }
        retryAttempts.clear();
        nextAttemptAt.clear();
    }

    /** Keeps exactly the desired bot connected; a {@code null} config stops everything. */
    public synchronized void reconcile(PlatformImChannelConfigDO desired) {
        reconcileInternal(desired, false);
    }

    private void reconcileInternal(PlatformImChannelConfigDO desired, boolean force) {
        if (!isEnabled(desired)) {
            stopAll();
            return;
        }
        Long configId = desired.getId();
        long routeVersion = routeVersion(desired);
        WecomConnectionLeaseStore.Lease lease;
        try {
            lease = leaseStore.acquireOrRenew(configId, routeVersion);
        } catch (RuntimeException e) {
            log.warn("WeCom lease renewal unavailable configId={} errorType={}", configId,
                    e.getClass().getSimpleName());
            Client owned = clients.get(configId);
            if (owned == null) {
                return;
            }
            // Keep the working connection across a lease-store blip; the next tick revalidates.
            lease = owned.lease;
        }
        if (lease == null) {
            // Another instance owns the bot: never subscribe a second connection.
            stopClient(configId, false);
            return;
        }
        for (Map.Entry<Long, Client> entry : List.copyOf(clients.entrySet())) {
            if (!entry.getKey().equals(configId)) {
                stopClient(entry.getKey(), true);
            }
        }
        Snapshot snapshot = Snapshot.from(desired);
        Client existing = clients.get(configId);
        if (existing != null && (!existing.snapshot.equals(snapshot) || existing.closed)) {
            // Rebuild only the socket: the lease and its fencing token stay with this instance.
            closeOwnedClient(configId);
            existing = null;
        }
        long now = clock.millis();
        if (existing != null) {
            existing.lease = lease;
            if (existing.subscribeAcked && now - existing.lastInboundAt > tuning.idleTimeoutMs()) {
                failClient(configId, existing, "idleTimeout");
                return;
            }
            if (now - existing.lastPingAt >= tuning.heartbeatMs()) {
                existing.lastPingAt = now;
                try {
                    existing.transport.send(WecomProtocol.pingFrame());
                } catch (Exception e) {
                    failClient(configId, existing, "heartbeatSendFailure");
                    return;
                }
            }
            if (existing.subscribeAcked) {
                statusStore.markConnected(desired);
            } else {
                statusStore.markConnecting(desired);
            }
            return;
        }
        if (!force && now < nextAttemptAt.getOrDefault(configId, 0L)) {
            return;
        }
        connect(desired, snapshot, lease);
    }

    private void connect(PlatformImChannelConfigDO config, Snapshot snapshot,
                         WecomConnectionLeaseStore.Lease lease) {
        statusStore.markConnecting(config);
        try {
            var credentials = imConfigs.decryptNotifyCredentials(config);
            String secret = credentials == null ? null : credentials.appSecret();
            if (secret == null || secret.isBlank()) {
                throw new IllegalStateException("WeCom secret is unavailable");
            }
            WecomSocketTransport transport = factory.create(url);
            Client client = new Client(transport, snapshot, lease, clock.millis());
            clients.put(config.getId(), client);
            try {
                transport.connect(new WecomSocketTransport.Listener() {
                    @Override
                    public void onOpen() {
                        client.lastInboundAt = clock.millis();
                        statusStore.markConnecting(config);
                        try {
                            transport.send(WecomProtocol.subscribeFrame(config.getAppKey(), secret));
                        } catch (Exception e) {
                            failClient(config.getId(), client, "subscribeSendFailure");
                        }
                    }

                    @Override
                    public void onText(String frame) {
                        handleFrame(client, config, frame);
                    }

                    @Override
                    public void onFailure(Throwable error) {
                        failClient(config.getId(), client, "transportFailure");
                    }

                    @Override
                    public void onClose(int statusCode, String reason) {
                        failClient(config.getId(), client, "closed" + statusCode);
                    }
                });
            } catch (Exception e) {
                clients.remove(config.getId(), client);
                closeQuietly(client);
                throw e;
            }
            log.info("WeCom persistent connection started configId={} routeVersion={}",
                    config.getId(), lease.routeVersion());
        } catch (Exception e) {
            statusStore.markFailed(config);
            scheduleRetry(config.getId());
            throw new IllegalStateException(
                    "failed to start WeCom persistent connection configId=" + config.getId(), e);
        }
    }

    /**
     * Sends one text frame through the owned connection and waits for the correlated
     * acknowledgement. The caller runs off the socket reader thread.
     */
    public String sendText(Long configId, String chatId, int chatType, String text) {
        Client client = configId == null ? null : clients.get(configId);
        if (client == null || client.closed) {
            throw WecomDeliveryFailure.retryable("connectionUnavailable");
        }
        if (!client.subscribeAcked) {
            throw WecomDeliveryFailure.retryable("connectionNotReady");
        }
        if (!leaseStore.isCurrent(client.lease)) {
            failClient(configId, client, "leaseLost");
            throw WecomDeliveryFailure.retryable("connectionUnavailable");
        }
        String requestId = WecomProtocol.newRequestId();
        CompletableFuture<Integer> ack = new CompletableFuture<>();
        pending.put(requestId, new Pending(configId, ack));
        boolean written = false;
        try {
            client.transport.send(WecomProtocol.sendTextFrame(chatId, chatType, text, requestId));
            written = true;
            int code = ack.get(ackTimeoutMs, TimeUnit.MILLISECONDS);
            WecomDeliveryFailure failure = failureForCode(code);
            if (failure != null) {
                throw failure;
            }
            return requestId;
        } catch (TimeoutException e) {
            // The frame is on the wire; the provider may or may not have accepted it.
            throw WecomDeliveryFailure.unknown("ackTimeout");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw WecomDeliveryFailure.unknown("interrupted");
        } catch (ExecutionException e) {
            throw WecomDeliveryFailure.unknown("transportClosed");
        } catch (WecomDeliveryFailure e) {
            throw e;
        } catch (Exception e) {
            throw written ? WecomDeliveryFailure.unknown("transportFailure")
                    : WecomDeliveryFailure.retryable("transportFailure");
        } finally {
            pending.remove(requestId);
        }
    }

    public boolean isConnected(Long configId) {
        Client client = configId == null ? null : clients.get(configId);
        return client != null && !client.closed;
    }

    /** True only for the instance that holds a subscribed connection with a live lease. */
    public boolean isOwner(Long configId) {
        Client client = configId == null ? null : clients.get(configId);
        return client != null && !client.closed && client.subscribeAcked
                && leaseStore.isCurrent(client.lease);
    }

    static WecomDeliveryFailure failureForCode(int code) {
        if (code == 0) {
            return null;
        }
        if (AUTH_CODES.contains(code)) {
            return WecomDeliveryFailure.authFailed("auth" + code);
        }
        if (RATE_LIMIT_CODES.contains(code)) {
            return WecomDeliveryFailure.rateLimited("rateLimited" + code);
        }
        if (TARGET_CODES.contains(code)) {
            return WecomDeliveryFailure.targetInvalid("target" + code);
        }
        return WecomDeliveryFailure.permanent("business" + code);
    }

    void handleFrame(Client client, PlatformImChannelConfigDO config, String frame) {
        long receivedAt = clock.millis();
        client.lastInboundAt = receivedAt;
        if (client.closed) {
            return;
        }
        if (!leaseStore.isCurrent(client.lease)) {
            failClient(config.getId(), client, "leaseLost");
            return;
        }
        WecomProtocol.Ack ack = WecomProtocol.parseAck(frame);
        if (ack != null) {
            handleAck(client, config, ack);
            return;
        }
        var root = WecomProtocol.parse(frame);
        WecomProtocol.Inbound message = WecomProtocol.inboundMessage(root, receivedAt);
        if (message == null) {
            if (root != null && WecomProtocol.CMD_MESSAGE_CALLBACK.equals(root.path("cmd").asText())) {
                var body = root.path("body");
                log.info("WeCom inbound ignored reason=unsupported_payload text={} hasMessageId={} "
                                + "hasChatId={} hasSender={}",
                        "text".equals(body.path("msgtype").asText()), body.hasNonNull("msgid"),
                        body.hasNonNull("chatid"), body.path("from").hasNonNull("userid"));
            }
            return;
        }
        if (!message.group()) {
            log.info("WeCom inbound received single={} hasSender={} hasText={}",
                    message.single(), message.userId() != null, message.text() != null);
        }
        if (!client.subscribeAcked) {
            log.info("WeCom inbound ignored configId={} reason=not_subscribed", config.getId());
            return;
        }
        PlatformImChannelConfigDO current = imConfigs.findNotify("WECOM");
        if (!isEnabled(current) || !client.snapshot.equals(Snapshot.from(current))) {
            log.info("WeCom inbound ignored configId={} reason=config_changed", config.getId());
            return;
        }
        WecomInboundRouter router = inboundRouter;
        if (router == null) {
            return;
        }
        try {
            // The socket reader must not wait for replies or acknowledgements; enqueue only.
            inboundExecutor.execute(() -> {
                try {
                    router.route(current, message);
                } catch (RuntimeException e) {
                    log.warn("WeCom inbound handling failed configId={} errorType={}", config.getId(),
                            e.getClass().getSimpleName());
                }
            });
        } catch (RejectedExecutionException e) {
            log.warn("WeCom inbound rejected configId={}", config.getId());
        }
    }

    private void handleAck(Client client, PlatformImChannelConfigDO config, WecomProtocol.Ack ack) {
        Integer code = ack.errorCode();
        if (ack.requestId() != null) {
            Pending waiting = pending.get(ack.requestId());
            if (waiting != null) {
                waiting.future().complete(code == null ? -1 : code);
                return;
            }
            if (client.subscribeAcked) {
                // A late acknowledgement of an expired send (or a ping) must not kill a healthy
                // connection; the caller already treated that send as unknown.
                if (code != null && code != 0) {
                    log.warn("WeCom late acknowledgement ignored configId={} code={}",
                            config.getId(), code);
                } else {
                    statusStore.markConnected(config);
                }
                return;
            }
        }
        if (code == null || code != 0) {
            statusStore.markFailed(config);
            failClient(config.getId(), client, "ackError" + code);
            return;
        }
        if (!client.subscribeAcked) {
            client.subscribeAcked = true;
            resetRetry(config.getId());
            log.info("WeCom connection subscribed configId={}", config.getId());
        }
        statusStore.markConnected(config);
    }

    private void failClient(Long configId, Client client, String reason) {
        if (!clients.remove(configId, client)) {
            return;
        }
        client.closed = true;
        closeQuietly(client);
        completePending(configId);
        statusStore.markFailed(stub(configId));
        scheduleRetry(configId);
        log.warn("WeCom connection lost configId={} reason={}", configId, reason);
    }

    private void stopClient(Long configId, boolean markNotConnected) {
        Client stopped = clients.remove(configId);
        if (stopped != null) {
            stopped.closed = true;
            closeQuietly(stopped);
            completePending(configId);
            leaseStore.release(stopped.lease);
            log.info("WeCom persistent connection stopped configId={}", configId);
        }
        retryAttempts.remove(configId);
        nextAttemptAt.remove(configId);
        if (markNotConnected) {
            statusStore.markNotConnected(stub(configId));
        }
    }

    /** Drops a dead or superseded transport while keeping the ownership lease. */
    private void closeOwnedClient(Long configId) {
        Client stopped = clients.remove(configId);
        if (stopped == null) {
            return;
        }
        stopped.closed = true;
        closeQuietly(stopped);
        completePending(configId);
        log.info("WeCom persistent connection rebuilt configId={}", configId);
    }

    private void completePending(Long configId) {
        for (Map.Entry<String, Pending> entry : pending.entrySet()) {
            Pending waiting = entry.getValue();
            if (Objects.equals(waiting.configId(), configId)) {
                waiting.future().completeExceptionally(new IllegalStateException("connectionClosed"));
            }
        }
    }

    private void scheduleRetry(Long configId) {
        if (configId == null) {
            return;
        }
        int attempt = retryAttempts.merge(configId, 1, Integer::sum);
        int exponent = Math.min(Math.max(attempt - 1, 0), MAX_BACKOFF_ATTEMPTS - 1);
        long delay = Math.min(tuning.backoffMaxMs(), tuning.backoffBaseMs() << exponent);
        long jitterSpan = Math.max(1L, delay / 5L);
        delay += jitter.nextInt((int) Math.min(Integer.MAX_VALUE, jitterSpan));
        nextAttemptAt.put(configId, clock.millis() + delay);
    }

    private void resetRetry(Long configId) {
        if (configId == null) {
            return;
        }
        retryAttempts.remove(configId);
        nextAttemptAt.remove(configId);
    }

    private void closeQuietly(Client client) {
        try {
            client.transport.close();
        } catch (RuntimeException e) {
            // Best effort; the next reconcile creates a new transport.
        }
    }

    static boolean isEnabled(PlatformImChannelConfigDO config) {
        return config != null
                && "WECOM".equals(config.getProvider())
                && PlatformImChannelConfigService.isLongConnection(config)
                && Integer.valueOf(1).equals(config.getEnabled())
                && config.getAppKey() != null && !config.getAppKey().isBlank()
                && config.getCredentialRef() != null && !config.getCredentialRef().isBlank();
    }

    private static long routeVersion(PlatformImChannelConfigDO config) {
        return config.getRouteVersion() == null ? 0L : config.getRouteVersion();
    }

    private static PlatformImChannelConfigDO stub(Long configId) {
        PlatformImChannelConfigDO stub = new PlatformImChannelConfigDO();
        stub.setId(configId);
        return stub;
    }

    private static Executor defaultInboundExecutor() {
        return Executors.newSingleThreadExecutor(runnable -> {
            Thread thread = new Thread(runnable, "wecom-inbound");
            thread.setDaemon(true);
            return thread;
        });
    }

    @PreDestroy
    void shutdownInboundExecutor() {
        if (inboundExecutor instanceof java.util.concurrent.ExecutorService service) {
            service.shutdownNow();
        }
    }

    record Tuning(long heartbeatMs, long idleTimeoutMs, long backoffBaseMs, long backoffMaxMs) {
        static Tuning defaults() {
            return new Tuning(DEFAULT_HEARTBEAT_MS, DEFAULT_IDLE_TIMEOUT_MS,
                    DEFAULT_BACKOFF_BASE_MS, DEFAULT_BACKOFF_MAX_MS);
        }
    }

    static final class Client {
        private final WecomSocketTransport transport;
        private final Snapshot snapshot;
        private volatile WecomConnectionLeaseStore.Lease lease;
        private volatile boolean subscribeAcked;
        private volatile boolean closed;
        private volatile long lastInboundAt;
        private volatile long lastPingAt;

        Client(WecomSocketTransport transport, Snapshot snapshot,
               WecomConnectionLeaseStore.Lease lease, long now) {
            this.transport = transport;
            this.snapshot = snapshot;
            this.lease = lease;
            this.lastInboundAt = now;
            this.lastPingAt = now;
        }

        WecomSocketTransport transport() {
            return transport;
        }
    }

    record Snapshot(Long configId, String appKey, String credentialRef, long routeVersion) {
        static Snapshot from(PlatformImChannelConfigDO config) {
            return new Snapshot(config.getId(), config.getAppKey(), config.getCredentialRef(),
                    WecomLongConnectionClientManager.routeVersion(config));
        }
    }

    private record Pending(Long configId, CompletableFuture<Integer> future) {
    }
}
