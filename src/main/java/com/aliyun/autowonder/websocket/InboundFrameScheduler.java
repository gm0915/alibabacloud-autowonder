package com.aliyun.autowonder.websocket;

import com.google.common.util.concurrent.ThreadFactoryBuilder;
import com.aliyun.autowonder.configuration.MdcAwareThreadPoolExecutor;
import org.springframework.scheduling.annotation.Scheduled;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import javax.annotation.PreDestroy;
import javax.websocket.CloseReason;
import java.io.IOException;
import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Set;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.Map;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;

/** Preserve dispatch frame order without holding the WebSocket reader or unrelated ACKs. */
@Component
public class InboundFrameScheduler {
    private static final Logger log = LoggerFactory.getLogger(InboundFrameScheduler.class);
    private static final int MAX_PENDING = 256;
    private final SessionRegistry sessions;
    private final Executor results;
    private final Executor controls;
    private final Executor heartbeatTasks;
    private final int capacity;
    private final Map<Key, ArrayDeque<Pending>> queues = new HashMap<>();
    // A heartbeat already published presence. Keep a bounded latest snapshot per
    // executor when the dedicated lane stalls. Never put business receipts here.
    private final LinkedHashMap<Key, Pending> deferred = new LinkedHashMap<>();
    private final Set<Key> runningHeartbeats = new HashSet<>();
    private int pendingCount;
    private int pendingHeartbeatCount;

    @Autowired
    public InboundFrameScheduler(SessionRegistry sessions) {
        this(sessions, pool("ws-result"), pool("ws-control"), pool("ws-heartbeat"), MAX_PENDING);
    }

    InboundFrameScheduler(SessionRegistry sessions, Executor results, Executor controls,
            Executor heartbeatTasks, int capacity) {
        this.sessions = sessions;
        this.results = results;
        this.controls = controls;
        this.heartbeatTasks = heartbeatTasks;
        this.capacity = capacity;
    }

    private static ExecutorService pool(String name) {
        int threads = Math.max(2, Math.min(8, Runtime.getRuntime().availableProcessors()));
        return new MdcAwareThreadPoolExecutor(threads, threads, 30, TimeUnit.SECONDS,
                new LinkedBlockingQueue<>(MAX_PENDING), new ThreadFactoryBuilder()
                .setNameFormat("autowonder-" + name + "-%d").setDaemon(true).build());
    }

    public boolean isCurrent(ExecutorSession session) {
        return sessions.isCurrent(session) && session.getSession().isOpen() && session.isBindingCurrent();
    }

    public void dispatch(ExecutorSession session, long dispatchId, String type, Runnable action) {
        submit(new Key(session.getTenantId(), dispatchId, false, false), session, type, action);
    }

    public void conversation(ExecutorSession session,long turnId,String type,Runnable action) {
        submit(new Key(session.getTenantId(),turnId,false,true),session,type,action);
    }
    public void heartbeat(ExecutorSession session, Runnable action) {
        submit(new Key(session.getTenantId(), session.getExecutorId(), true, false), session, "HEARTBEAT", action);
    }

    private void submit(Key key, ExecutorSession session, String type, Runnable action) {
        if (!isCurrent(session)) return;
        Pending item = new Pending(session, type, action, System.nanoTime(), MDC.getCopyOfContextMap());
        boolean start = false;
        boolean full = false;
        boolean deferredFull = false;
        synchronized (queues) {
            if (key.heartbeat() && deferred.containsKey(key)) {
                deferred.put(key, item);
                return;
            }
            ArrayDeque<Pending> queue = queues.get(key);
            // Only the latest heartbeat side effects matter; liveness was already published.
            if (key.heartbeat() && queue != null
                    && (!runningHeartbeats.contains(key) || queue.size() > 1)) {
                queue.removeLast();
                queue.addLast(item);
                return;
            }
            // Trace pressure must not consume admission for unrelated heartbeat side effects.
            if ((key.heartbeat() ? pendingHeartbeatCount : pendingCount) == capacity) {
                full = true;
                if (key.heartbeat()) deferredFull = !defer(key, item);
            } else {
                if (queue == null) {
                    queue = new ArrayDeque<>();
                    queues.put(key, queue);
                    start = true;
                }
                queue.addLast(item);
                changePendingCount(key, 1);
            }
        }
        if (full) overloaded(key, session, type, deferredFull ? "reserve_full" : "capacity");
        else if (start) schedule(key, item);
    }

    // Called under queues. If even the reserve fills, the next periodic
    // heartbeat repairs missing work. Keep FIFO order to avoid starving a busy executor.
    private boolean defer(Key key, Pending item) {
        if (deferred.size() >= capacity && !deferred.containsKey(key)) return false;
        deferred.put(key, item);
        return true;
    }

    @Scheduled(fixedDelay = 1000)
    void retryHeartbeats() {
        Map<Key, Pending> ready = new LinkedHashMap<>();
        synchronized (queues) {
            var iterator = deferred.entrySet().iterator();
            while (iterator.hasNext() && pendingHeartbeatCount < capacity) {
                var entry = iterator.next();
                Key key = entry.getKey();
                if (queues.containsKey(key)) continue;
                var queue = new ArrayDeque<Pending>();
                queue.add(entry.getValue());
                queues.put(key, queue);
                pendingHeartbeatCount++;
                ready.put(key, entry.getValue());
                iterator.remove();
            }
        }
        ready.forEach(this::schedule);
    }

    private Executor executor(Key key, String type) {
        if (key.heartbeat()) return heartbeatTasks;
        return ("TASK_RESULT".equals(type) || "CONVERSATION_TURN_ACK".equals(type)) ? results : controls;
    }

    private void schedule(Key key, Pending item) {
        try {
            executor(key, item.type()).execute(() -> {
                // Read the head at execution time. An unstarted snapshot can be superseded
                // even when the queue is full and every worker waits longer than a heartbeat.
                Pending selected = key.heartbeat() ? startHeartbeat(key) : item;
                MdcAwareThreadPoolExecutor.wrap(() -> run(key, selected), selected.context()).run();
            });
        } catch (RejectedExecutionException unavailable) {
            List<Pending> rejected;
            boolean deferredFull = false;
            synchronized (queues) {
                ArrayDeque<Pending> queue = queues.remove(key);
                rejected = queue == null ? List.of() : List.copyOf(queue);
                changePendingCount(key, -rejected.size());
                if (key.heartbeat() && !rejected.isEmpty() && !deferred.containsKey(key)) {
                    deferredFull = !defer(key, rejected.get(rejected.size() - 1));
                }
            }
            if (key.heartbeat()) {
                overloaded(key, item.session(), item.type(), deferredFull ? "reserve_full" : "executor_rejected");
            } else {
                rejected.stream().map(Pending::session).distinct().forEach(session ->
                        overloaded(key, session, item.type(), "executor_rejected"));
            }
        }
    }

    private Pending startHeartbeat(Key key) {
        synchronized (queues) {
            runningHeartbeats.add(key);
            return queues.get(key).getFirst();
        }
    }

    private void run(Key key, Pending item) {
        long started = System.nanoTime();
        try {
            if (isCurrent(item.session())) item.action().run();
        } catch (RuntimeException failure) {
            log.error("inbound frame handling failed executorId={} dispatchId={} type={}",
                    item.session().getExecutorId(), key.heartbeat() ? 0 : key.id(), item.type(), failure);
        } finally {
            long finished = System.nanoTime();
            if ("TASK_RESULT".equals(item.type()) || started - item.enqueued() >= TimeUnit.SECONDS.toNanos(1)
                    || finished - started >= TimeUnit.SECONDS.toNanos(1)) {
                log.info("inbound frame finished executorId={} dispatchId={} type={} queueMs={} processingMs={}",
                        item.session().getExecutorId(), key.heartbeat() ? 0 : key.id(), item.type(),
                        TimeUnit.NANOSECONDS.toMillis(started - item.enqueued()),
                        TimeUnit.NANOSECONDS.toMillis(finished - started));
            }
            Pending next;
            synchronized (queues) {
                ArrayDeque<Pending> queue = queues.get(key);
                if (key.heartbeat()) runningHeartbeats.remove(key);
                queue.removeFirst();
                changePendingCount(key, -1);
                next = queue.peekFirst();
                if (next == null) queues.remove(key);
            }
            if (next != null) schedule(key, next);
        }
    }

    private void changePendingCount(Key key, int delta) {
        if (key.heartbeat()) pendingHeartbeatCount += delta;
        else pendingCount += delta;
    }

    private void overloaded(Key key, ExecutorSession session, String type, String reason) {
        var pool = executor(key, type) instanceof ThreadPoolExecutor p ? p : null;
        int pending;
        int backlog;
        synchronized (queues) {
            pending = key.heartbeat() ? pendingHeartbeatCount : pendingCount;
            backlog = deferred.size();
        }
        int active = pool == null ? -1 : pool.getActiveCount();
        int queued = pool == null ? -1 : pool.getQueue().size();
        if (key.heartbeat()) {
            log.warn("inbound overload executorId={} dispatchId=0 type={} cause={} pending={} deferred={} "
                            + "poolActive={} poolQueued={} action={}",
                    session.getExecutorId(), type, reason, pending, backlog, active, queued,
                    "reserve_full".equals(reason) ? "next_heartbeat" : "retry_heartbeat");
            return;
        }
        // Keep the established replay warning intact for consumers correlating it to a confirmed receipt.
        log.warn("inbound frame queue full executorId={} dispatchId={} type={}; closing session for replay",
                session.getExecutorId(), key.id(), type);
        log.info("inbound overload executorId={} dispatchId={} type={} cause={} pending={} deferred={} "
                        + "poolActive={} poolQueued={} action=close_for_replay",
                session.getExecutorId(), key.id(), type, reason, pending, backlog, active, queued);
        // No receipt: both legacy and V2 Runtime keep unacknowledged results for replay.
        try {
            session.getSession().close(new CloseReason(CloseReason.CloseCodes.getCloseCode(1013),
                    "inbound processing busy; retry"));
        } catch (IOException failure) {
            log.debug("inbound overload close failed executorId={}", session.getExecutorId(), failure);
        }
    }

    @PreDestroy
    public void shutdown() {
        if (results instanceof ExecutorService service) service.shutdown();
        if (controls instanceof ExecutorService service) service.shutdown();
        if (heartbeatTasks instanceof ExecutorService service) service.shutdown();
    }

    private record Key(long tenantId, long id, boolean heartbeat, boolean conversation) {}
    private record Pending(ExecutorSession session, String type, Runnable action, long enqueued,
                           Map<String, String> context) {}
}
