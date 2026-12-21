package com.aliyun.autowonder.integration.wecom;

import com.aliyun.autowonder.im.PlatformImChannelConfigDO;
import com.aliyun.autowonder.im.PlatformImChannelConfigService;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class WecomOutboundDispatcherTest {

    private static PlatformImChannelConfigDO config() {
        PlatformImChannelConfigDO config = new PlatformImChannelConfigDO();
        config.setId(9L);
        config.setProvider("WECOM");
        config.setEnabled(1);
        config.setAppKey("bot-1");
        config.setCredentialRef("kms://wecom");
        config.setRouteVersion(2L);
        return config;
    }

    private static WecomOutboundMessage row(long id, String status, int attempts) {
        return new WecomOutboundMessage(id, 9L, "logical-" + id, "wr-1", 2, "hello", 2L, status,
                attempts, null, null);
    }

    private static WecomOutboundDispatcher dispatcher(PlatformImChannelConfigService imConfigs,
                                                       WecomLongConnectionClientManager connections,
                                                       WecomOutboundQueue queue) {
        return new WecomOutboundDispatcher(imConfigs, connections, queue);
    }

    @Test
    void httpModeIgnoresAnOldWebSocketLease() {
        var config = config();
        config.setSubscriptionMode("HTTP");
        var configs = mock(PlatformImChannelConfigService.class);
        var connections = mock(WecomLongConnectionClientManager.class);
        var queue = mock(WecomOutboundQueue.class);
        when(configs.findNotify("WECOM")).thenReturn(config);
        when(connections.isOwner(9L)).thenReturn(true);
        dispatcher(configs, connections, queue).drainNow();
        org.mockito.Mockito.verifyNoInteractions(queue);
    }

    @Test
    void eachClaimChecksTheLatestModeAndRouteEvenIfTheBatchStartedOnTheSocket() {
        var configs = mock(PlatformImChannelConfigService.class);
        var connections = mock(WecomLongConnectionClientManager.class);
        var queue = mock(WecomOutboundQueue.class);
        var callback = config();
        callback.setSubscriptionMode("HTTP");
        var newRoute = config();
        newRoute.setRouteVersion(4L);
        when(configs.findNotify("WECOM")).thenReturn(config(), config(), callback, newRoute);
        when(connections.isOwner(9L)).thenReturn(true);
        when(queue.due(9L, WecomOutboundDispatcher.BATCH_SIZE)).thenReturn(List.of(
                row(1L, "PENDING", 0), row(2L, "PENDING", 0), row(3L, "PENDING", 0)));
        when(queue.claim(anyLong(), eq(0), anyLong())).thenReturn(1);
        when(connections.sendText(9L, "wr-1", 2, "hello")).thenReturn("req-1");

        dispatcher(configs, connections, queue).drainNow();

        verify(connections).sendText(9L, "wr-1", 2, "hello");
        verify(queue).finish(1L, 1, "SENT", "req-1", null);
        verify(queue).finish(2L, 1, "FAILED", null, "PERMANENT:routeChanged");
        verify(queue).finish(3L, 1, "FAILED", null, "PERMANENT:routeChanged");
    }

    @Test
    void routeReadFailureBeforeTheSocketWriteIsRetryable() {
        var configs = mock(PlatformImChannelConfigService.class);
        var connections = mock(WecomLongConnectionClientManager.class);
        var queue = mock(WecomOutboundQueue.class);
        when(configs.findNotify("WECOM")).thenReturn(config()).thenThrow(new IllegalStateException());
        when(connections.isOwner(9L)).thenReturn(true);
        when(queue.due(9L, WecomOutboundDispatcher.BATCH_SIZE)).thenReturn(List.of(row(1L, "PENDING", 0)));
        when(queue.claim(eq(1L), eq(0), anyLong())).thenReturn(1);

        dispatcher(configs, connections, queue).drainNow();

        verify(connections, never()).sendText(any(), anyString(), anyInt(), anyString());
        verify(queue).requeue(eq(1L), eq(1), anyLong(), eq("RETRYABLE:routeUnavailable"));
    }

    @Test
    void theScheduledDrainRunsOnItsOwnExecutorAndSkipsOverlappingTicks() {
        PlatformImChannelConfigService imConfigs = mock(PlatformImChannelConfigService.class);
        WecomLongConnectionClientManager connections = mock(WecomLongConnectionClientManager.class);
        WecomOutboundQueue queue = mock(WecomOutboundQueue.class);
        when(imConfigs.findNotify("WECOM")).thenReturn(config());
        when(connections.isOwner(9L)).thenReturn(true);
        when(queue.due(9L, WecomOutboundDispatcher.BATCH_SIZE)).thenReturn(List.of());
        List<Runnable> submitted = new ArrayList<>();
        WecomOutboundDispatcher dispatcher =
                new WecomOutboundDispatcher(imConfigs, connections, queue);
        dispatcher.useExecutor(submitted::add);

        dispatcher.drain();
        dispatcher.drain();

        assertEquals(1, submitted.size());
        verify(queue, never()).due(any(), anyInt());

        submitted.get(0).run();
        verify(queue).due(9L, WecomOutboundDispatcher.BATCH_SIZE);

        dispatcher.drain();
        assertEquals(2, submitted.size());
    }

    @Test
    void scheduledDrainSwallowsFailuresSoTheNextTickStillRuns() {
        PlatformImChannelConfigService imConfigs = mock(PlatformImChannelConfigService.class);
        when(imConfigs.findNotify("WECOM")).thenThrow(new IllegalStateException("db down"));
        WecomOutboundDispatcher dispatcher = new WecomOutboundDispatcher(imConfigs,
                mock(WecomLongConnectionClientManager.class), mock(WecomOutboundQueue.class));
        dispatcher.useExecutor(Runnable::run);

        assertDoesNotThrow(dispatcher::drain);
        assertDoesNotThrow(dispatcher::drain);

        verify(imConfigs, times(2)).findNotify("WECOM");
    }

    @Test
    void shutdownIgnoresPlainExecutorsAndStopsTheDefaultOne() {
        PlatformImChannelConfigService imConfigs = mock(PlatformImChannelConfigService.class);
        WecomLongConnectionClientManager connections = mock(WecomLongConnectionClientManager.class);
        WecomOutboundQueue queue = mock(WecomOutboundQueue.class);

        WecomOutboundDispatcher plainExecutor =
                new WecomOutboundDispatcher(imConfigs, connections, queue);
        plainExecutor.useExecutor(Runnable::run);

        assertDoesNotThrow(plainExecutor::shutdown);
        assertDoesNotThrow(() -> new WecomOutboundDispatcher(imConfigs, connections, queue)
                .shutdown());
    }

    @Test
    void aRejectedScheduledTickDoesNotLatchTheRunningGuard() {
        PlatformImChannelConfigService imConfigs = mock(PlatformImChannelConfigService.class);
        AtomicInteger attempts = new AtomicInteger();
        WecomOutboundDispatcher dispatcher = new WecomOutboundDispatcher(imConfigs,
                mock(WecomLongConnectionClientManager.class), mock(WecomOutboundQueue.class));
        dispatcher.useExecutor(runnable -> {
            attempts.incrementAndGet();
            throw new RejectedExecutionException("busy");
        });

        assertDoesNotThrow(dispatcher::drain);
        assertDoesNotThrow(dispatcher::drain);

        assertEquals(2, attempts.get());
    }

    @Test
    void onlyTheOwnerDrainsTheQueue() {
        PlatformImChannelConfigService imConfigs = mock(PlatformImChannelConfigService.class);
        WecomLongConnectionClientManager connections = mock(WecomLongConnectionClientManager.class);
        WecomOutboundQueue queue = mock(WecomOutboundQueue.class);
        when(imConfigs.findNotify("WECOM")).thenReturn(config());
        when(connections.isOwner(9L)).thenReturn(false);

        dispatcher(imConfigs, connections, queue).drainNow();

        verify(queue, never()).due(any(), anyInt());
    }

    @Test
    void missingConfigSkipsDraining() {
        PlatformImChannelConfigService imConfigs = mock(PlatformImChannelConfigService.class);
        WecomOutboundQueue queue = mock(WecomOutboundQueue.class);

        dispatcher(imConfigs, mock(WecomLongConnectionClientManager.class), queue).drainNow();

        verify(queue, never()).due(any(), anyInt());
    }

    @Test
    void claimedFramesAreSentAndMarkedSent() {
        PlatformImChannelConfigService imConfigs = mock(PlatformImChannelConfigService.class);
        WecomLongConnectionClientManager connections = mock(WecomLongConnectionClientManager.class);
        WecomOutboundQueue queue = mock(WecomOutboundQueue.class);
        when(imConfigs.findNotify("WECOM")).thenReturn(config());
        when(connections.isOwner(9L)).thenReturn(true);
        when(queue.due(9L, WecomOutboundDispatcher.BATCH_SIZE)).thenReturn(List.of(row(3L, "PENDING", 0)));
        when(queue.claim(eq(3L), eq(0), anyLong())).thenReturn(1);
        when(connections.sendText(9L, "wr-1", 2, "hello")).thenReturn("req-3");
        when(queue.finish(3L, 1, WecomOutboundQueue.STATUS_SENT, "req-3", null)).thenReturn(1);

        dispatcher(imConfigs, connections, queue).drainNow();

        verify(queue).invalidateRoute(9L, 2L, "PERMANENT:routeChanged");
        verify(queue).finish(3L, 1, WecomOutboundQueue.STATUS_SENT, "req-3", null);
    }

    @Test
    void unknownOutcomeIsRecordedWithoutResending() {
        PlatformImChannelConfigService imConfigs = mock(PlatformImChannelConfigService.class);
        WecomLongConnectionClientManager connections = mock(WecomLongConnectionClientManager.class);
        WecomOutboundQueue queue = mock(WecomOutboundQueue.class);
        when(imConfigs.findNotify("WECOM")).thenReturn(config());
        when(connections.isOwner(9L)).thenReturn(true);
        when(queue.due(9L, WecomOutboundDispatcher.BATCH_SIZE)).thenReturn(List.of(row(4L, "PENDING", 1)));
        when(queue.claim(eq(4L), eq(1), anyLong())).thenReturn(1);
        when(connections.sendText(9L, "wr-1", 2, "hello"))
                .thenThrow(WecomDeliveryFailure.unknown("ackTimeout"));

        dispatcher(imConfigs, connections, queue).drainNow();

        verify(queue).finish(4L, 2, WecomOutboundQueue.STATUS_UNKNOWN, null, "UNKNOWN:ackTimeout");
        verify(queue, never()).requeue(any(), anyInt(), anyLong(), anyString());
    }

    @Test
    void retryableFailuresAreRequeuedUntilTheAttemptLimit() {
        PlatformImChannelConfigService imConfigs = mock(PlatformImChannelConfigService.class);
        WecomLongConnectionClientManager connections = mock(WecomLongConnectionClientManager.class);
        WecomOutboundQueue queue = mock(WecomOutboundQueue.class);
        when(imConfigs.findNotify("WECOM")).thenReturn(config());
        when(connections.isOwner(9L)).thenReturn(true);
        when(queue.due(9L, WecomOutboundDispatcher.BATCH_SIZE))
                .thenReturn(List.of(row(5L, "PENDING", 0), row(6L, "PENDING", 4)));
        when(queue.claim(eq(5L), eq(0), anyLong())).thenReturn(1);
        when(queue.claim(eq(6L), eq(4), anyLong())).thenReturn(1);
        when(connections.sendText(9L, "wr-1", 2, "hello"))
                .thenThrow(WecomDeliveryFailure.rateLimited("rateLimited45009"));

        dispatcher(imConfigs, connections, queue).drainNow();

        verify(queue).requeue(eq(5L), eq(1), anyLong(), eq("RATE_LIMITED:rateLimited45009"));
        verify(queue).finish(6L, 5, WecomOutboundQueue.STATUS_FAILED, null,
                "RATE_LIMITED:rateLimited45009");
    }

    @Test
    void retryableFramesBackOffExponentiallyWithAttempts() {
        PlatformImChannelConfigService imConfigs = mock(PlatformImChannelConfigService.class);
        WecomLongConnectionClientManager connections = mock(WecomLongConnectionClientManager.class);
        WecomOutboundQueue queue = mock(WecomOutboundQueue.class);
        when(imConfigs.findNotify("WECOM")).thenReturn(config());
        when(connections.isOwner(9L)).thenReturn(true);
        when(queue.due(9L, WecomOutboundDispatcher.BATCH_SIZE))
                .thenReturn(List.of(row(10L, "PENDING", 0), row(11L, "PENDING", 2)));
        when(queue.claim(eq(10L), eq(0), anyLong())).thenReturn(1);
        when(queue.claim(eq(11L), eq(2), anyLong())).thenReturn(1);
        when(connections.sendText(9L, "wr-1", 2, "hello"))
                .thenThrow(WecomDeliveryFailure.retryable("sendFailed"));
        when(queue.requeue(anyLong(), anyInt(), anyLong(), eq("RETRYABLE:sendFailed")))
                .thenReturn(1);

        dispatcher(imConfigs, connections, queue).drainNow();

        ArgumentCaptor<Long> availableAt = ArgumentCaptor.forClass(Long.class);
        verify(queue, times(2)).requeue(anyLong(), anyInt(), availableAt.capture(),
                eq("RETRYABLE:sendFailed"));
        List<Long> delays = availableAt.getAllValues();
        assertTrue(delays.get(1) > delays.get(0),
                "a later attempt should back off further: " + delays);
    }

    @Test
    void staleSendingRowsBecomeUnknownInsteadOfBeingResent() {
        PlatformImChannelConfigService imConfigs = mock(PlatformImChannelConfigService.class);
        WecomLongConnectionClientManager connections = mock(WecomLongConnectionClientManager.class);
        WecomOutboundQueue queue = mock(WecomOutboundQueue.class);
        when(imConfigs.findNotify("WECOM")).thenReturn(config());
        when(connections.isOwner(9L)).thenReturn(true);
        when(queue.due(9L, WecomOutboundDispatcher.BATCH_SIZE)).thenReturn(List.of(row(7L, "SENDING", 1)));

        dispatcher(imConfigs, connections, queue).drainNow();

        verify(queue).finish(7L, 1, WecomOutboundQueue.STATUS_UNKNOWN, null, "UNKNOWN:staleLease");
        verify(connections, never()).sendText(any(), anyString(), anyInt(), anyString());
    }

    @Test
    void unclassifiedSendFailuresAreUnknown() {
        PlatformImChannelConfigService imConfigs = mock(PlatformImChannelConfigService.class);
        WecomLongConnectionClientManager connections = mock(WecomLongConnectionClientManager.class);
        WecomOutboundQueue queue = mock(WecomOutboundQueue.class);
        when(imConfigs.findNotify("WECOM")).thenReturn(config());
        when(connections.isOwner(9L)).thenReturn(true);
        when(queue.due(9L, WecomOutboundDispatcher.BATCH_SIZE)).thenReturn(List.of(row(8L, "PENDING", 0)));
        when(queue.claim(eq(8L), eq(0), anyLong())).thenReturn(1);
        when(connections.sendText(9L, "wr-1", 2, "hello"))
                .thenThrow(new IllegalStateException("boom"));

        dispatcher(imConfigs, connections, queue).drainNow();

        verify(queue).requeue(eq(8L), eq(1), anyLong(), eq("UNKNOWN:dispatchFailure"));
    }

    @Test
    void authenticationFailuresArePermanent() {
        PlatformImChannelConfigService imConfigs = mock(PlatformImChannelConfigService.class);
        WecomLongConnectionClientManager connections = mock(WecomLongConnectionClientManager.class);
        WecomOutboundQueue queue = mock(WecomOutboundQueue.class);
        when(imConfigs.findNotify("WECOM")).thenReturn(config());
        when(connections.isOwner(9L)).thenReturn(true);
        when(queue.due(9L, WecomOutboundDispatcher.BATCH_SIZE)).thenReturn(List.of(row(9L, "PENDING", 0)));
        when(queue.claim(eq(9L), eq(0), anyLong())).thenReturn(1);
        when(connections.sendText(9L, "wr-1", 2, "hello"))
                .thenThrow(WecomDeliveryFailure.authFailed("auth40001"));

        dispatcher(imConfigs, connections, queue).drainNow();

        verify(queue).finish(9L, 1, WecomOutboundQueue.STATUS_FAILED, null, "AUTH_FAILED:auth40001");
        verify(queue, never()).requeue(any(), anyInt(), anyLong(), anyString());
    }

    @Test
    void rowsBoundToAnotherPlatformConfigAreRejectedAsRouteChanged() {
        PlatformImChannelConfigService imConfigs = mock(PlatformImChannelConfigService.class);
        when(imConfigs.findNotify("WECOM")).thenReturn(config());
        var row = new WecomOutboundMessage(12L, 10L, "logical-12", "wr-1", 2, "hello", 2L,
                "PENDING", 0, null, null);

        WecomDeliveryFailure failure = org.junit.jupiter.api.Assertions.assertThrows(
                WecomDeliveryFailure.class,
                () -> WecomOutboundDispatcher.requireCurrentRoute(imConfigs, row));

        assertEquals("routeChanged", failure.getCode());
    }

    @Test
    void disabledOrUnreadyConfigsAreSkippedAndMissingRouteVersionIsZero() {
        PlatformImChannelConfigService imConfigs = mock(PlatformImChannelConfigService.class);
        WecomOutboundQueue queue = mock(WecomOutboundQueue.class);
        PlatformImChannelConfigDO disabled = config();
        disabled.setEnabled(0);
        when(imConfigs.findNotify("WECOM")).thenReturn(disabled);

        dispatcher(imConfigs, mock(WecomLongConnectionClientManager.class), queue).drainNow();
        verify(queue, never()).due(any(), anyInt());

        PlatformImChannelConfigDO noVersion = config();
        noVersion.setRouteVersion(null);
        when(imConfigs.findNotify("WECOM")).thenReturn(noVersion);
        WecomLongConnectionClientManager connections = mock(WecomLongConnectionClientManager.class);
        when(connections.isOwner(9L)).thenReturn(true);
        when(queue.due(9L, WecomOutboundDispatcher.BATCH_SIZE)).thenReturn(List.of());

        dispatcher(imConfigs, connections, queue).drainNow();
        verify(queue).invalidateRoute(9L, 0L, "PERMANENT:routeChanged");
    }
}
