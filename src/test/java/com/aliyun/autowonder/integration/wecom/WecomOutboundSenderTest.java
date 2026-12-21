package com.aliyun.autowonder.integration.wecom;

import com.aliyun.autowonder.im.PlatformImChannelConfigDO;
import com.aliyun.autowonder.im.PlatformImChannelConfigService;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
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

class WecomOutboundSenderTest {

    private static PlatformImChannelConfigDO config() {
        PlatformImChannelConfigDO config = new PlatformImChannelConfigDO();
        config.setId(9L);
        config.setProvider("WECOM");
        config.setEnabled(1);
        config.setAppKey("bot-1");
        config.setCredentialRef("kms://wecom");
        return config;
    }

    private static WecomOutboundMessage row(String status, int attempts, String requestId,
                                            String errorCode) {
        return new WecomOutboundMessage(1L, 9L, "reply-1", "wr-1", 2, "hello", 0L, status, attempts,
                requestId, errorCode);
    }

    private static WecomOutboundSender queued(WecomLongConnectionClientManager connections,
                                              WecomOutboundQueue queue) {
        var configs = mock(PlatformImChannelConfigService.class);
        when(configs.findNotify("WECOM")).thenReturn(config());
        return new WecomOutboundSender(configs, connections, queue, 20L, 1L, millis -> { });
    }

    @Test
    void switchingToHttpBetweenDispatchAndCompleteRejectsTheClaimedRow() {
        var configs = mock(PlatformImChannelConfigService.class);
        var connections = mock(WecomLongConnectionClientManager.class);
        var queue = mock(WecomOutboundQueue.class);
        when(connections.isOwner(9L)).thenReturn(true);
        when(queue.findByKey(9L, "reply-1")).thenReturn(row("PENDING", 0, null, null));
        when(queue.claim(eq(1L), eq(0), anyLong())).thenReturn(1);
        var sender = new WecomOutboundSender(configs, connections, queue, 0L, 1L, millis -> { });
        var delivery = sender.dispatch(config(), "wr-1", 2, "hello", "reply-1");
        var callback = config();
        callback.setSubscriptionMode("HTTP");
        when(configs.findNotify("WECOM")).thenReturn(callback);

        assertEquals("routeChanged", assertThrows(WecomDeliveryFailure.class,
                () -> sender.complete(delivery)).getCode());
        verify(queue).finish(1L, 1, "FAILED", null, "PERMANENT:routeChanged");
        verify(connections, never()).sendText(any(), anyString(), anyInt(), anyString());
    }

    @Test
    void httpModeDoesNotQueueUnsolicitedMessages() {
        var queue = mock(WecomOutboundQueue.class);
        var config = config();
        config.setSubscriptionMode("HTTP");
        var sender = queued(mock(WecomLongConnectionClientManager.class), queue);
        var failure = assertThrows(WecomDeliveryFailure.class,
                () -> sender.dispatch(config, "u", 1, "hello", "notify:1"));
        assertFalse(failure.isRetryable());
        org.mockito.Mockito.verifyNoInteractions(queue);
    }

    @Test
    void delegatesToTheOwnedConnectionAndRejectsIncompleteConfigs() {
        PlatformImChannelConfigService imConfigs = mock(PlatformImChannelConfigService.class);
        WecomLongConnectionClientManager connections = mock(WecomLongConnectionClientManager.class);
        PlatformImChannelConfigDO config = config();
        when(connections.isOwner(9L)).thenReturn(true);
        when(connections.sendText(9L, "wr-1", 2, "hello")).thenReturn("req-1");
        WecomOutboundSender sender = new WecomOutboundSender(imConfigs, connections);

        assertEquals("req-1", sender.sendText(config, "wr-1", 2, "hello"));

        WecomDeliveryFailure missing = assertThrows(WecomDeliveryFailure.class,
                () -> sender.sendText(null, "wr-1", 2, "hello"));
        assertFalse(missing.isRetryable());
        assertEquals("channelNotReady", missing.getCode());

        PlatformImChannelConfigDO disabled = config();
        disabled.setEnabled(0);
        assertEquals("channelNotReady", assertThrows(WecomDeliveryFailure.class,
                () -> sender.sendText(disabled, "wr-1", 2, "hello")).getCode());

        assertEquals("targetMissing", assertThrows(WecomDeliveryFailure.class,
                () -> sender.sendText(config, " ", 2, "hello")).getCode());

        when(imConfigs.findEnabled("WECOM")).thenReturn(config);
        assertEquals(config, sender.currentConfig());
        verify(connections).sendText(9L, "wr-1", 2, "hello");
    }

    @Test
    void aNonOwnerQueuesTheFrameAndWaitsForTheOwner() {
        WecomLongConnectionClientManager connections = mock(WecomLongConnectionClientManager.class);
        WecomOutboundQueue queue = mock(WecomOutboundQueue.class);
        when(connections.isOwner(9L)).thenReturn(false);
        when(queue.findByKey(9L, "reply-1")).thenReturn(row("SENT", 1, "req-9", null));
        WecomOutboundSender sender = queued(connections, queue);

        assertEquals("req-9", sender.sendText(config(), "wr-1", 2, "hello", "reply-1"));

        verify(queue).enqueue(9L, "reply-1", "wr-1", 2, "hello", 0L);
        verify(connections, never()).sendText(any(), anyString(), anyInt(), anyString());
    }

    @Test
    void dispatchAndCompleteSplitTheQueueWaitFromTheEnqueue() {
        WecomLongConnectionClientManager connections = mock(WecomLongConnectionClientManager.class);
        WecomOutboundQueue queue = mock(WecomOutboundQueue.class);
        when(connections.isOwner(9L)).thenReturn(false);
        when(queue.findByKey(9L, "reply:42")).thenReturn(row("SENT", 1, "req-42", null));
        WecomOutboundSender sender = new WecomOutboundSender(
                mock(PlatformImChannelConfigService.class), connections, queue, 100L, 1L,
                millis -> { });

        WecomOutboundSender.Delivery delivery =
                sender.dispatch(config(), "wr-1", 2, "hello", "reply:42");
        assertEquals(9L, delivery.configId());
        assertEquals("reply:42", delivery.logicalKey());
        verify(queue).enqueue(9L, "reply:42", "wr-1", 2, "hello", 0L);

        assertEquals("req-42", sender.complete(delivery));
    }

    @Test
    void completeRejectsAMissingDispatch() {
        WecomOutboundSender sender = queued(mock(WecomLongConnectionClientManager.class),
                mock(WecomOutboundQueue.class));
        assertThrows(IllegalStateException.class, () -> sender.complete(null));
    }

    @Test
    void aGeneratedLogicalKeyIsUsedWhenTheCallerHasNone() {
        WecomLongConnectionClientManager connections = mock(WecomLongConnectionClientManager.class);
        WecomOutboundQueue queue = mock(WecomOutboundQueue.class);
        when(connections.isOwner(9L)).thenReturn(false);
        when(queue.findByKey(eq(9L), anyString())).thenReturn(row("SENT", 1, "req-2", null));
        WecomOutboundSender sender = queued(connections, queue);

        assertEquals("req-2", sender.sendText(config(), "wr-1", 2, "hello"));

        ArgumentCaptor<String> key = ArgumentCaptor.forClass(String.class);
        verify(queue).enqueue(eq(9L), key.capture(), eq("wr-1"), eq(2), eq("hello"), eq(0L));
        assertTrue(key.getValue().startsWith("adhoc-"));
    }

    @Test
    void queuedFailuresKeepTheirRetryCategory() {
        WecomLongConnectionClientManager connections = mock(WecomLongConnectionClientManager.class);
        WecomOutboundQueue queue = mock(WecomOutboundQueue.class);
        when(connections.isOwner(9L)).thenReturn(false);
        when(queue.findByKey(9L, "reply-1"))
                .thenReturn(row("FAILED", 1, null, "TARGET_INVALID:target81013"))
                .thenReturn(row("UNKNOWN", 1, null, "UNKNOWN:ackTimeout"));
        WecomOutboundSender sender = queued(connections, queue);

        WecomDeliveryFailure target = assertThrows(WecomDeliveryFailure.class,
                () -> sender.sendText(config(), "wr-1", 2, "hello", "reply-1"));
        assertEquals(WecomDeliveryFailure.Category.TARGET_INVALID, target.getCategory());
        assertFalse(target.isRetryable());

        WecomDeliveryFailure unknown = assertThrows(WecomDeliveryFailure.class,
                () -> sender.sendText(config(), "wr-1", 2, "hello", "reply-1"));
        assertTrue(unknown.isUnknown());
        assertEquals("ackTimeout", unknown.getCode());
    }

    @Test
    void waitingPastTheDeadlineLeavesAnUnclaimedRowQueued() {
        WecomLongConnectionClientManager connections = mock(WecomLongConnectionClientManager.class);
        WecomOutboundQueue queue = mock(WecomOutboundQueue.class);
        when(connections.isOwner(9L)).thenReturn(false);
        when(queue.findByKey(9L, "reply-1")).thenReturn(row("PENDING", 0, null, null));
        WecomOutboundSender sender = new WecomOutboundSender(
                mock(PlatformImChannelConfigService.class), connections, queue, 0L, 1L,
                millis -> { });

        WecomDeliveryFailure failure = assertThrows(WecomDeliveryFailure.class,
                () -> sender.sendText(config(), "wr-1", 2, "hello", "reply-1"));

        assertEquals("queueWaitTimeout", failure.getCode());
        assertTrue(failure.isRetryable());
        assertFalse(failure.isUnknown());
        // The owner still sends it after a failover; a caller retry resolves to the same row.
        verify(queue, never()).markUnknownIfAttempted(any(), anyString(), anyString());
    }

    @Test
    void waitingPastTheDeadlineOnARequeuedRowStaysRetryable() {
        WecomLongConnectionClientManager connections = mock(WecomLongConnectionClientManager.class);
        WecomOutboundQueue queue = mock(WecomOutboundQueue.class);
        when(connections.isOwner(9L)).thenReturn(false);
        // A retryable failure requeued the row: still PENDING with attempts=1, but never written.
        when(queue.findByKey(9L, "reply-1"))
                .thenReturn(row("PENDING", 1, null, "RETRYABLE:sendFailed"));
        WecomOutboundSender sender = new WecomOutboundSender(
                mock(PlatformImChannelConfigService.class), connections, queue, 0L, 1L,
                millis -> { });

        WecomDeliveryFailure failure = assertThrows(WecomDeliveryFailure.class,
                () -> sender.sendText(config(), "wr-1", 2, "hello", "reply-1"));

        assertEquals("queueWaitTimeout", failure.getCode());
        assertTrue(failure.isRetryable());
        assertFalse(failure.isUnknown());
        // The requeued row is definitely unsent: it is left for the owner, not withdrawn.
        verify(queue, never()).markUnknownIfAttempted(any(), anyString(), anyString());
    }

    @Test
    void aSendingRowTimesOutAsUnknownBecauseTheFrameMayBeWritten() {
        WecomLongConnectionClientManager connections = mock(WecomLongConnectionClientManager.class);
        WecomOutboundQueue queue = mock(WecomOutboundQueue.class);
        when(connections.isOwner(9L)).thenReturn(false);
        when(queue.findByKey(9L, "reply-1")).thenReturn(row("SENDING", 1, null, null));
        WecomOutboundSender sender = new WecomOutboundSender(
                mock(PlatformImChannelConfigService.class), connections, queue, 0L, 1L,
                millis -> { });

        WecomDeliveryFailure failure = assertThrows(WecomDeliveryFailure.class,
                () -> sender.sendText(config(), "wr-1", 2, "hello", "reply-1"));

        assertTrue(failure.isUnknown());
        verify(queue).markUnknownIfAttempted(9L, "reply-1", "UNKNOWN:queueTimeout");
    }

    @Test
    void anInterruptedUnclaimedWaitStaysRetryable() {
        WecomLongConnectionClientManager connections = mock(WecomLongConnectionClientManager.class);
        WecomOutboundQueue queue = mock(WecomOutboundQueue.class);
        when(connections.isOwner(9L)).thenReturn(false);
        when(queue.findByKey(9L, "reply-1")).thenReturn(row("PENDING", 0, null, null));
        WecomOutboundSender sender = new WecomOutboundSender(
                mock(PlatformImChannelConfigService.class), connections, queue, 1000L, 1L,
                millis -> {
                    throw new InterruptedException("stop");
                });

        WecomDeliveryFailure failure = assertThrows(WecomDeliveryFailure.class,
                () -> sender.sendText(config(), "wr-1", 2, "hello", "reply-1"));

        assertEquals("queueWaitTimeout", failure.getCode());
        assertTrue(failure.isRetryable());
        verify(queue, never()).markUnknownIfAttempted(any(), anyString(), anyString());
    }

    @Test
    void anInterruptedClaimedWaitIsUnknown() {
        WecomLongConnectionClientManager connections = mock(WecomLongConnectionClientManager.class);
        WecomOutboundQueue queue = mock(WecomOutboundQueue.class);
        when(connections.isOwner(9L)).thenReturn(false);
        when(queue.findByKey(9L, "reply-1")).thenReturn(row("SENDING", 1, null, null));
        WecomOutboundSender sender = new WecomOutboundSender(
                mock(PlatformImChannelConfigService.class), connections, queue, 1000L, 1L,
                millis -> {
                    throw new InterruptedException("stop");
                });

        WecomDeliveryFailure failure = assertThrows(WecomDeliveryFailure.class,
                () -> sender.sendText(config(), "wr-1", 2, "hello", "reply-1"));

        assertTrue(failure.isUnknown());
        verify(queue).markUnknownIfAttempted(9L, "reply-1", "UNKNOWN:queueTimeout");
    }

    @Test
    void pollingBacksOffBetweenReads() {
        WecomLongConnectionClientManager connections = mock(WecomLongConnectionClientManager.class);
        WecomOutboundQueue queue = mock(WecomOutboundQueue.class);
        when(connections.isOwner(9L)).thenReturn(false);
        when(queue.findByKey(9L, "reply-1")).thenReturn(row("PENDING", 0, null, null));
        List<Long> sleeps = new ArrayList<>();
        WecomOutboundSender sender = new WecomOutboundSender(
                mock(PlatformImChannelConfigService.class), connections, queue, 40L, 4L,
                millis -> {
                    sleeps.add(millis);
                    Thread.sleep(millis);
                });

        assertThrows(WecomDeliveryFailure.class,
                () -> sender.sendText(config(), "wr-1", 2, "hello", "reply-1"));

        assertTrue(sleeps.size() >= 2, "expected several polls, got " + sleeps);
        assertTrue(sleeps.get(1) > sleeps.get(0), "poll interval should grow: " + sleeps);
        assertTrue(sleeps.stream().allMatch(millis -> millis <= WecomOutboundSender.MAX_POLL_MILLIS));
    }

    @Test
    void aQueuedMessageSurvivesTheWaitWindowAndIsDeliveredOnceAfterTakeover() {
        WecomLongConnectionClientManager connections = mock(WecomLongConnectionClientManager.class);
        when(connections.isOwner(9L)).thenReturn(false);

        // A tiny stateful queue: one row per logical key, as the unique index enforces.
        class FakeQueue extends WecomOutboundQueue {
            final Set<String> keys = new HashSet<>();
            int attempts;
            String status = "PENDING";
            String requestId;

            FakeQueue() {
                super(mock(JdbcTemplate.class));
            }

            @Override
            public void enqueue(Long configId, String logicalKey, String chatId, int chatType,
                                String content, long routeVersion) {
                keys.add(logicalKey);
            }

            @Override
            public WecomOutboundMessage findByKey(Long configId, String logicalKey) {
                return new WecomOutboundMessage(1L, 9L, logicalKey, "wr-1", 2, "hello", 0L, status,
                        attempts, requestId, null);
            }
        }
        FakeQueue queue = new FakeQueue();
        WecomOutboundSender sender = new WecomOutboundSender(
                mock(PlatformImChannelConfigService.class), connections, queue, 0L, 1L,
                millis -> { });

        WecomDeliveryFailure waiting = assertThrows(WecomDeliveryFailure.class,
                () -> sender.sendText(config(), "wr-1", 2, "hello", "notify:nk-1"));
        assertTrue(waiting.isRetryable());
        assertEquals(1, queue.keys.size());
        assertEquals("PENDING", queue.status);
        assertEquals(0, queue.attempts);

        // The new owner claims the row and writes exactly one frame.
        queue.attempts = 1;
        queue.status = "SENT";
        queue.requestId = "req-1";

        // A caller retry resolves to that same row instead of enqueueing a second frame.
        assertEquals("req-1", sender.sendText(config(), "wr-1", 2, "hello", "notify:nk-1"));
        assertEquals(1, queue.keys.size());
    }

    @Test
    void aRequeuedRowIsDeliveredOnceAfterTakeover() {
        WecomLongConnectionClientManager connections = mock(WecomLongConnectionClientManager.class);
        WecomOutboundQueue queue = mock(WecomOutboundQueue.class);
        when(connections.isOwner(9L)).thenReturn(false, true);
        // A retryable failure requeued the row: still PENDING with attempts=1, but never written.
        when(queue.findByKey(9L, "reply:42"))
                .thenReturn(row("PENDING", 1, null, "RETRYABLE:sendFailed"));
        when(queue.claim(eq(1L), eq(1), anyLong())).thenReturn(1);
        when(connections.sendText(9L, "wr-1", 2, "hello")).thenReturn("req-42");
        WecomOutboundSender sender = queued(connections, queue);

        // A non-owner gives up waiting; the requeued row is not cancelled, the failure is retryable.
        WecomDeliveryFailure waiting = assertThrows(WecomDeliveryFailure.class,
                () -> sender.sendText(config(), "wr-1", 2, "hello", "reply:42"));
        assertEquals("queueWaitTimeout", waiting.getCode());
        assertTrue(waiting.isRetryable());
        verify(queue, never()).markUnknownIfAttempted(any(), anyString(), anyString());
        verify(connections, never()).sendText(any(), anyString(), anyInt(), anyString());

        // The retry lands on the owner: it claims that same requeued row and writes one frame.
        assertEquals("req-42", sender.sendText(config(), "wr-1", 2, "hello", "reply:42"));
        verify(connections, times(1)).sendText(9L, "wr-1", 2, "hello");
        verify(queue).claim(eq(1L), eq(1), anyLong());
        verify(queue, times(2)).enqueue(9L, "reply:42", "wr-1", 2, "hello", 0L);
    }

    @Test
    void aNonOwnerWithoutAQueueCannotSend() {
        WecomOutboundSender sender = new WecomOutboundSender(
                mock(PlatformImChannelConfigService.class),
                mock(WecomLongConnectionClientManager.class));

        WecomDeliveryFailure failure = assertThrows(WecomDeliveryFailure.class,
                () -> sender.sendText(config(), "wr-1", 2, "hello"));
        assertEquals("connectionUnavailable", failure.getCode());
        assertTrue(failure.isRetryable());
    }

    @Test
    void sameConfigComparesThePlatformRowAndBotIdentity() {
        PlatformImChannelConfigDO first = config();
        PlatformImChannelConfigDO second = config();
        assertTrue(WecomOutboundSender.sameConfig(first, second));
        second.setAppKey("bot-2");
        assertFalse(WecomOutboundSender.sameConfig(first, second));
        assertFalse(WecomOutboundSender.sameConfig(first, null));
    }

    @Test
    void wrongProviderBlankTargetsAndNullComparisonsAreRejected() {
        WecomOutboundSender sender = new WecomOutboundSender(
                mock(PlatformImChannelConfigService.class),
                mock(WecomLongConnectionClientManager.class));
        PlatformImChannelConfigDO wrong = config();
        wrong.setProvider("DINGTALK");
        assertEquals("channelNotReady", assertThrows(WecomDeliveryFailure.class,
                () -> sender.sendText(wrong, "wr-1", 2, "hi")).getCode());

        PlatformImChannelConfigDO config = config();
        assertEquals("targetMissing", assertThrows(WecomDeliveryFailure.class,
                () -> sender.sendText(config, null, 2, "hi")).getCode());
        assertEquals("targetMissing", assertThrows(WecomDeliveryFailure.class,
                () -> sender.sendText(config, "wr-1", 2, " ")).getCode());

        assertFalse(WecomOutboundSender.sameConfig(null, config));
        assertFalse(WecomOutboundSender.sameConfig(config, null));
    }

    @Test
    void theOwnerQueuesBeforeWritingAndSendsOnlyAfterComplete() {
        WecomLongConnectionClientManager connections = mock(WecomLongConnectionClientManager.class);
        WecomOutboundQueue queue = mock(WecomOutboundQueue.class);
        when(connections.isOwner(9L)).thenReturn(true);
        when(queue.findByKey(9L, "reply:42")).thenReturn(row("PENDING", 0, null, null));
        when(queue.claim(eq(1L), eq(0), anyLong())).thenReturn(1);
        when(connections.sendText(9L, "wr-1", 2, "hello")).thenReturn("req-42");
        when(queue.finish(1L, 1, WecomOutboundQueue.STATUS_SENT, "req-42", null)).thenReturn(1);
        WecomOutboundSender sender = queued(connections, queue);

        WecomOutboundSender.Delivery delivery =
                sender.dispatch(config(), "wr-1", 2, "hello", "reply:42");

        // The fence only enqueues: no frame is written while the caller may still be holding rows.
        verify(queue).enqueue(9L, "reply:42", "wr-1", 2, "hello", 0L);
        verify(connections, never()).sendText(any(), anyString(), anyInt(), anyString());

        assertEquals("req-42", sender.complete(delivery));
        verify(connections).sendText(9L, "wr-1", 2, "hello");
        verify(queue).claim(eq(1L), eq(0), anyLong());
        verify(queue).finish(1L, 1, WecomOutboundQueue.STATUS_SENT, "req-42", null);
    }

    @Test
    void anOwnerRetryReusesTheQueuedRowAndWritesASingleFrame() {
        WecomLongConnectionClientManager connections = mock(WecomLongConnectionClientManager.class);
        WecomOutboundQueue queue = mock(WecomOutboundQueue.class);
        when(connections.isOwner(9L)).thenReturn(false, true);
        when(queue.findByKey(9L, "reply:42")).thenReturn(row("PENDING", 0, null, null));
        when(queue.claim(eq(1L), eq(0), anyLong())).thenReturn(1);
        when(connections.sendText(9L, "wr-1", 2, "hello")).thenReturn("req-42");
        WecomOutboundSender sender = queued(connections, queue);

        // A non-owner queues the frame and gives up waiting; nothing was written yet.
        WecomDeliveryFailure waiting = assertThrows(WecomDeliveryFailure.class,
                () -> sender.sendText(config(), "wr-1", 2, "hello", "reply:42"));
        assertEquals("queueWaitTimeout", waiting.getCode());

        // The retry lands on the owner: it claims that same row and writes exactly one frame.
        assertEquals("req-42", sender.sendText(config(), "wr-1", 2, "hello", "reply:42"));
        verify(connections, times(1)).sendText(9L, "wr-1", 2, "hello");
        verify(queue, times(2)).enqueue(9L, "reply:42", "wr-1", 2, "hello", 0L);
    }

    @Test
    void anOwnerReturnsTheOriginalRequestIdOfAnAlreadySentRow() {
        WecomLongConnectionClientManager connections = mock(WecomLongConnectionClientManager.class);
        WecomOutboundQueue queue = mock(WecomOutboundQueue.class);
        when(connections.isOwner(9L)).thenReturn(true);
        when(queue.findByKey(9L, "reply:42")).thenReturn(row("SENT", 1, "req-9", null));
        WecomOutboundSender sender = queued(connections, queue);

        assertEquals("req-9", sender.sendText(config(), "wr-1", 2, "hello", "reply:42"));

        verify(connections, never()).sendText(any(), anyString(), anyInt(), anyString());
        verify(queue, never()).claim(anyLong(), anyInt(), anyLong());
    }

    @Test
    void anOwnerWaitsForARowAnotherNodeAlreadyClaimed() {
        WecomLongConnectionClientManager connections = mock(WecomLongConnectionClientManager.class);
        WecomOutboundQueue queue = mock(WecomOutboundQueue.class);
        when(connections.isOwner(9L)).thenReturn(true);
        when(queue.findByKey(9L, "reply:42")).thenReturn(row("SENDING", 1, null, null));
        WecomOutboundSender sender = new WecomOutboundSender(
                mock(PlatformImChannelConfigService.class), connections, queue, 0L, 1L,
                millis -> { });

        WecomDeliveryFailure failure = assertThrows(WecomDeliveryFailure.class,
                () -> sender.sendText(config(), "wr-1", 2, "hello", "reply:42"));

        assertTrue(failure.isUnknown());
        verify(connections, never()).sendText(any(), anyString(), anyInt(), anyString());
        verify(queue, never()).claim(anyLong(), anyInt(), anyLong());
    }

    @Test
    void aLostClaimWaitsForTheDrainerInsteadOfWritingASecondFrame() {
        WecomLongConnectionClientManager connections = mock(WecomLongConnectionClientManager.class);
        WecomOutboundQueue queue = mock(WecomOutboundQueue.class);
        when(connections.isOwner(9L)).thenReturn(true);
        when(queue.findByKey(9L, "reply:42"))
                .thenReturn(row("PENDING", 0, null, null))
                .thenReturn(row("PENDING", 0, null, null));
        // The awaited row carries its own logical key, which is the one the drainer finishes.
        when(queue.findByKey(9L, "reply-1")).thenReturn(row("SENT", 1, "req-7", null));
        when(queue.claim(eq(1L), eq(0), anyLong())).thenReturn(0);
        WecomOutboundSender sender = queued(connections, queue);

        assertEquals("req-7", sender.sendText(config(), "wr-1", 2, "hello", "reply:42"));

        verify(connections, never()).sendText(any(), anyString(), anyInt(), anyString());
    }

    @Test
    void aRowThatDisappearsAfterEnqueueStaysRetryable() {
        WecomLongConnectionClientManager connections = mock(WecomLongConnectionClientManager.class);
        WecomOutboundQueue queue = mock(WecomOutboundQueue.class);
        when(connections.isOwner(9L)).thenReturn(false);
        when(queue.findByKey(9L, "reply:42")).thenReturn(null);
        WecomOutboundSender sender = new WecomOutboundSender(
                mock(PlatformImChannelConfigService.class), connections, queue, 0L, 1L,
                millis -> { });

        WecomDeliveryFailure failure = assertThrows(WecomDeliveryFailure.class,
                () -> sender.sendText(config(), "wr-1", 2, "hello", "reply:42"));

        assertEquals("queueWaitTimeout", failure.getCode());
        assertTrue(failure.isRetryable());
        verify(queue, never()).markUnknownIfAttempted(any(), anyString(), anyString());
    }

    @Test
    void settledRowsSeenAfterDispatchAreNotResent() {
        WecomLongConnectionClientManager connections = mock(WecomLongConnectionClientManager.class);
        WecomOutboundQueue queue = mock(WecomOutboundQueue.class);
        when(queue.findByKey(9L, "k-failed"))
                .thenReturn(row("PENDING", 0, null, null))
                .thenReturn(row("FAILED", 1, null, "TARGET_INVALID:target81013"));
        when(queue.findByKey(9L, "k-unknown"))
                .thenReturn(row("PENDING", 0, null, null))
                .thenReturn(row("UNKNOWN", 1, null, "UNKNOWN:ackTimeout"));
        when(queue.findByKey(9L, "k-malformed"))
                .thenReturn(row("PENDING", 0, null, null))
                .thenReturn(row("UNKNOWN", 1, null, "weirdCode"));
        WecomOutboundSender sender = queued(connections, queue);

        WecomDeliveryFailure failed = assertThrows(WecomDeliveryFailure.class,
                () -> sender.complete(sender.dispatch(config(), "wr-1", 2, "hello", "k-failed")));
        assertEquals(WecomDeliveryFailure.Category.TARGET_INVALID, failed.getCategory());

        WecomDeliveryFailure unknown = assertThrows(WecomDeliveryFailure.class,
                () -> sender.complete(sender.dispatch(config(), "wr-1", 2, "hello", "k-unknown")));
        assertTrue(unknown.isUnknown());
        assertEquals("ackTimeout", unknown.getCode());

        WecomDeliveryFailure malformed = assertThrows(WecomDeliveryFailure.class,
                () -> sender.complete(sender.dispatch(config(), "wr-1", 2, "hello", "k-malformed")));
        assertTrue(malformed.isUnknown());
        assertEquals("weirdCode", malformed.getCode());

        verify(connections, never()).sendText(any(), anyString(), anyInt(), anyString());
    }

    @Test
    void aRowCompletedBetweenDispatchAndCompleteReturnsItsRequestId() {
        WecomLongConnectionClientManager connections = mock(WecomLongConnectionClientManager.class);
        WecomOutboundQueue queue = mock(WecomOutboundQueue.class);
        when(connections.isOwner(9L)).thenReturn(true);
        when(queue.findByKey(9L, "reply:42"))
                .thenReturn(row("PENDING", 0, null, null))
                .thenReturn(row("SENT", 1, "req-11", null));
        WecomOutboundSender sender = queued(connections, queue);

        assertEquals("req-11", sender.sendText(config(), "wr-1", 2, "hello", "reply:42"));

        verify(connections, never()).sendText(any(), anyString(), anyInt(), anyString());
        verify(queue, never()).claim(anyLong(), anyInt(), anyLong());
    }

    @Test
    void anOwnerRetryableFailureRequeuesTheClaimedRow() {
        WecomLongConnectionClientManager connections = mock(WecomLongConnectionClientManager.class);
        WecomOutboundQueue queue = mock(WecomOutboundQueue.class);
        when(connections.isOwner(9L)).thenReturn(true);
        when(queue.findByKey(9L, "reply:42")).thenReturn(row("PENDING", 0, null, null));
        when(queue.claim(eq(1L), eq(0), anyLong())).thenReturn(1);
        when(connections.sendText(9L, "wr-1", 2, "hello"))
                .thenThrow(WecomDeliveryFailure.retryable("sendFailed"));
        WecomOutboundSender sender = queued(connections, queue);

        WecomDeliveryFailure failure = assertThrows(WecomDeliveryFailure.class,
                () -> sender.sendText(config(), "wr-1", 2, "hello", "reply:42"));

        assertTrue(failure.isRetryable());
        // The mocked requeue returns 0 here, so this also covers the "not persisted" warning.
        verify(queue).requeue(eq(1L), eq(1), anyLong(), eq("RETRYABLE:sendFailed"));
        verify(queue, never()).finish(anyLong(), anyInt(), anyString(), any(), any());
    }

    @Test
    void anOwnerRateLimitAtTheAttemptLimitFailsTheRow() {
        WecomLongConnectionClientManager connections = mock(WecomLongConnectionClientManager.class);
        WecomOutboundQueue queue = mock(WecomOutboundQueue.class);
        when(connections.isOwner(9L)).thenReturn(true);
        when(queue.findByKey(9L, "reply:42"))
                .thenReturn(row("PENDING", WecomOutboundDispatcher.MAX_ATTEMPTS - 1, null, null));
        when(queue.claim(eq(1L), eq(WecomOutboundDispatcher.MAX_ATTEMPTS - 1), anyLong()))
                .thenReturn(1);
        when(connections.sendText(9L, "wr-1", 2, "hello"))
                .thenThrow(WecomDeliveryFailure.rateLimited("rateLimited45009"));
        WecomOutboundSender sender = queued(connections, queue);

        assertThrows(WecomDeliveryFailure.class,
                () -> sender.sendText(config(), "wr-1", 2, "hello", "reply:42"));

        verify(queue).finish(1L, WecomOutboundDispatcher.MAX_ATTEMPTS,
                WecomOutboundQueue.STATUS_FAILED, null, "RATE_LIMITED:rateLimited45009");
        verify(queue, never()).requeue(anyLong(), anyInt(), anyLong(), anyString());
    }

    @Test
    void anOwnerUnknownOutcomeIsRecordedAndNotResent() {
        WecomLongConnectionClientManager connections = mock(WecomLongConnectionClientManager.class);
        WecomOutboundQueue queue = mock(WecomOutboundQueue.class);
        when(connections.isOwner(9L)).thenReturn(true);
        when(queue.findByKey(9L, "reply:42")).thenReturn(row("PENDING", 0, null, null));
        when(queue.claim(eq(1L), eq(0), anyLong())).thenReturn(1);
        when(connections.sendText(9L, "wr-1", 2, "hello"))
                .thenThrow(WecomDeliveryFailure.unknown("ackTimeout"));
        WecomOutboundSender sender = queued(connections, queue);

        WecomDeliveryFailure failure = assertThrows(WecomDeliveryFailure.class,
                () -> sender.sendText(config(), "wr-1", 2, "hello", "reply:42"));

        assertTrue(failure.isUnknown());
        verify(queue).finish(1L, 1, WecomOutboundQueue.STATUS_UNKNOWN, null, "UNKNOWN:ackTimeout");
        verify(connections, times(1)).sendText(9L, "wr-1", 2, "hello");
    }

    @Test
    void anOwnerPermanentFailureFailsTheRow() {
        WecomLongConnectionClientManager connections = mock(WecomLongConnectionClientManager.class);
        WecomOutboundQueue queue = mock(WecomOutboundQueue.class);
        when(connections.isOwner(9L)).thenReturn(true);
        when(queue.findByKey(9L, "reply:42")).thenReturn(row("PENDING", 0, null, null));
        when(queue.claim(eq(1L), eq(0), anyLong())).thenReturn(1);
        when(connections.sendText(9L, "wr-1", 2, "hello"))
                .thenThrow(WecomDeliveryFailure.authFailed("auth40001"));
        WecomOutboundSender sender = queued(connections, queue);

        assertThrows(WecomDeliveryFailure.class,
                () -> sender.sendText(config(), "wr-1", 2, "hello", "reply:42"));

        verify(queue).finish(1L, 1, WecomOutboundQueue.STATUS_FAILED, null, "AUTH_FAILED:auth40001");
        verify(queue, never()).requeue(anyLong(), anyInt(), anyLong(), anyString());
    }

    @Test
    void anOwnerUnclassifiedFailureIsUnknown() {
        WecomLongConnectionClientManager connections = mock(WecomLongConnectionClientManager.class);
        WecomOutboundQueue queue = mock(WecomOutboundQueue.class);
        when(connections.isOwner(9L)).thenReturn(true);
        when(queue.findByKey(9L, "reply:42")).thenReturn(row("PENDING", 0, null, null));
        when(queue.claim(eq(1L), eq(0), anyLong())).thenReturn(1);
        when(connections.sendText(9L, "wr-1", 2, "hello"))
                .thenThrow(new IllegalStateException("boom"));
        WecomOutboundSender sender = queued(connections, queue);

        WecomDeliveryFailure failure = assertThrows(WecomDeliveryFailure.class,
                () -> sender.sendText(config(), "wr-1", 2, "hello", "reply:42"));

        assertTrue(failure.isUnknown());
        assertEquals("dispatchFailure", failure.getCode());
        verify(queue).finish(1L, 1, WecomOutboundQueue.STATUS_UNKNOWN, null,
                "UNKNOWN:dispatchFailure");
    }

    @Test
    void anOwnerKeepsTheRequestIdWhenTheStateWriteLosesItsVersion() {
        WecomLongConnectionClientManager connections = mock(WecomLongConnectionClientManager.class);
        WecomOutboundQueue queue = mock(WecomOutboundQueue.class);
        when(connections.isOwner(9L)).thenReturn(true);
        when(queue.findByKey(9L, "reply:42")).thenReturn(row("PENDING", 0, null, null));
        when(queue.claim(eq(1L), eq(0), anyLong())).thenReturn(1);
        when(connections.sendText(9L, "wr-1", 2, "hello")).thenReturn("req-5");
        when(queue.finish(1L, 1, WecomOutboundQueue.STATUS_SENT, "req-5", null)).thenReturn(0);
        WecomOutboundSender sender = queued(connections, queue);

        assertEquals("req-5", sender.sendText(config(), "wr-1", 2, "hello", "reply:42"));

        verify(connections, times(1)).sendText(9L, "wr-1", 2, "hello");
    }
}
