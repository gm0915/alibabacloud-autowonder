package com.aliyun.autowonder.workitem;

import com.aliyun.autowonder.im.notification.ImNotificationProperties;
import com.aliyun.autowonder.im.notification.ImNotificationQueue;
import com.aliyun.autowonder.im.notification.ImNotificationWorker;
import com.aliyun.autowonder.redis.RedisManager;
import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.core.LogEvent;
import org.apache.logging.log4j.core.Logger;
import org.apache.logging.log4j.core.appender.AbstractAppender;
import org.apache.logging.log4j.core.config.Property;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.transaction.support.TransactionTemplate;
import redis.clients.jedis.Jedis;
import redis.clients.jedis.JedisPool;
import redis.clients.jedis.exceptions.JedisConnectionException;

import java.net.SocketTimeoutException;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class RedisRecoveryLoggingTest {
    private final JedisConnectionException timeout = new JedisConnectionException(new SocketTimeoutException());

    @Test
    void consecutiveLockFailuresAndUnconfirmedUnlockRemainErrors() {
        RedisManager redis = mock(RedisManager.class);
        WorkitemDao dao = mock(WorkitemDao.class);
        var scanner = new WorkitemScheduledStartScanner(dao, redis, mock(ApplicationEventPublisher.class),
                new WorkitemScheduledStartConfig(), mock(TransactionTemplate.class), Clock.systemUTC());
        when(redis.tryAcquireLock(anyString(), anyString(), anyLong()))
                .thenThrow(timeout).thenThrow(timeout).thenReturn(true);
        when(redis.releaseLock(anyString(), anyString())).thenThrow(timeout);
        try (Errors errors = new Errors(WorkitemScheduledStartScanner.class)) {
            scanner.scan();
            scanner.scan();
            verifyNoInteractions(dao);
            scanner.scan();
            verify(dao).findScheduledDue(any(), anyInt());
            verify(redis).releaseLock(anyString(), anyString());
            assertEquals(List.of(timeout, timeout, timeout), errors.causes);
        }
    }

    @Test
    void recoveredBorrowTimeoutRemainsAnErrorAndDoesNotReplayThePoll() {
        JedisPool pool = mock(JedisPool.class);
        Jedis jedis = mock(Jedis.class);
        when(pool.getResource()).thenThrow(timeout).thenReturn(jedis);
        try (Errors errors = new Errors(RedisManager.class)) {
            new RedisManager(pool, false).xautoClaim("s", "g", "c", 1000, 1);
            verify(pool, times(2)).getResource();
            verify(jedis).xautoclaim(eq("s"), eq("g"), eq("c"), eq(1000L), any(), any());
            assertEquals(List.of(timeout), errors.causes);
        }
    }

    @Test
    void repeatedPollFailuresStayVisibleAndNextPollCanRecover() {
        var queue = mock(ImNotificationQueue.class);
        var properties = new ImNotificationProperties();
        properties.setRecoveryDelayMs(1);
        var worker = new ImNotificationWorker(queue, null, null, null, null, properties, null, null);
        when(queue.claimStale(anyString(), anyInt())).thenThrow(timeout).thenThrow(timeout).thenReturn(List.of());
        try (Errors errors = new Errors(ImNotificationWorker.class)) {
            worker.recoverStale();
            worker.recoverStale();
            worker.recoverStale();
            verify(queue, times(3)).claimStale(anyString(), anyInt());
            assertEquals(List.of(timeout, timeout), errors.causes);
        } finally {
            worker.destroy();
        }
    }

    @Test
    void sustainedBorrowFailurePropagatesAfterExactlyOneRetry() {
        JedisPool pool = mock(JedisPool.class);
        when(pool.getResource()).thenThrow(timeout);
        var manager = new RedisManager(pool, false);
        assertThrows(JedisConnectionException.class, () -> manager.xautoClaim("s", "g", "c", 1000, 1));
        verify(pool, times(2)).getResource();
    }

    private static final class Errors extends AbstractAppender implements AutoCloseable {
        private final Logger logger;
        private final List<Throwable> causes = new ArrayList<>();

        Errors(Class<?> owner) {
            super("redis-recovery-" + owner.getSimpleName(), null, null, false, Property.EMPTY_ARRAY);
            logger = (Logger) LogManager.getLogger(owner);
            start();
            logger.addAppender(this);
        }

        @Override public void append(LogEvent event) {
            if (event.getLevel() == Level.ERROR) causes.add(event.getThrown());
        }

        @Override public void close() {
            logger.removeAppender(this);
            stop();
        }
    }
}
