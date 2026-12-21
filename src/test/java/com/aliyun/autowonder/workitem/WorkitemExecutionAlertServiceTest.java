package com.aliyun.autowonder.workitem;

import com.aliyun.autowonder.dispatch.DispatchDO;
import com.aliyun.autowonder.dispatch.DispatchDao;
import com.aliyun.autowonder.dispatch.DispatchRuntimeEventDO;
import com.aliyun.autowonder.dispatch.DispatchRuntimeEventDao;
import com.aliyun.autowonder.dispatch.DispatchStatus;
import com.aliyun.autowonder.sdlc.SdlcStepDO;
import com.aliyun.autowonder.sdlc.SdlcStepDao;
import com.aliyun.autowonder.statemachine.StatusNodeDO;
import com.aliyun.autowonder.statemachine.StatusNodeDao;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.AbstractPlatformTransactionManager;
import org.springframework.transaction.support.DefaultTransactionStatus;

import java.util.Arrays;
import java.util.Date;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class WorkitemExecutionAlertServiceTest {

    private static final long TENANT = 7L;
    private static final long WID = 42L;
    private static final long NOW = 10_000_000_000L;
    private static final long THRESHOLD = 3_600_000L;
    private static final Date ACTIVATION = new Date(NOW - 10 * THRESHOLD);

    private final WorkitemExecutionAlertDao alertDao = mock(WorkitemExecutionAlertDao.class);
    private final WorkitemExecutionAlertNotification notification = mock(WorkitemExecutionAlertNotification.class);
    private final WorkitemDao workitemDao = mock(WorkitemDao.class);
    private final DispatchDao dispatchDao = mock(DispatchDao.class);
    private final StatusNodeDao statusNodeDao = mock(StatusNodeDao.class);
    private final DispatchRuntimeEventDao runtimeEventDao = mock(DispatchRuntimeEventDao.class);
    private final SdlcStepDao sdlcStepDao = mock(SdlcStepDao.class);

    private WorkitemExecutionAlertService service;

    @BeforeEach
    void setUp() {
        service = new WorkitemExecutionAlertService(alertDao, notification, workitemDao, dispatchDao,
                statusNodeDao, runtimeEventDao, sdlcStepDao, transactionManager());
        service.setEnabled(true);
        service.setStuckThresholdMs(THRESHOLD);
        when(alertDao.watermark()).thenReturn(watermark());
        when(alertDao.updateState(any(WorkitemExecutionAlertStateDO.class))).thenReturn(1);
        when(notification.notify(any(WorkitemDO.class), any(WorkitemExecutionAlertNotification.Observation.class)))
                .thenReturn(1);
        when(workitemDao.findById(WID)).thenReturn(workitem());
        when(statusNodeDao.findById(5L)).thenReturn(node("IN_PROGRESS"));
        when(runtimeEventDao.listByDispatchInArrivalOrder(anyLong(), anyLong())).thenReturn(List.of());
    }

    @Test
    void stalledDispatchAfterActivationNotifiesOnceAndMarksEpisode() {
        DispatchDO latest = dispatch(5L, DispatchStatus.PAUSED, ACTIVATION.getTime() + 60_000L);
        givenLatest(latest);
        when(alertDao.findStateForUpdate(TENANT, WID)).thenReturn(state(null, false, false, null));

        service.observe(TENANT, WID, new Date(NOW));

        verify(notification).notify(any(WorkitemDO.class), any(WorkitemExecutionAlertNotification.Observation.class));
        WorkitemExecutionAlertStateDO saved = captureState();
        assertEquals(WorkitemExecutionAlertService.CONDITION_STUCK, saved.getAlertCondition());
        assertTrue(saved.isEpisodeOpen());
        assertTrue(saved.isNotified());
        assertEquals(5L, saved.getDispatchId().longValue());
    }

    @Test
    void repeatedScanOfTheSameEpisodeDoesNotResend() {
        DispatchDO latest = dispatch(5L, DispatchStatus.PAUSED, ACTIVATION.getTime() + 60_000L);
        givenLatest(latest);
        when(alertDao.findStateForUpdate(TENANT, WID))
                .thenReturn(state(5L, true, true, new Date(ACTIVATION.getTime() + 60_000L)));

        service.observe(TENANT, WID, new Date(NOW));

        verify(notification, never()).notify(any(WorkitemDO.class),
                any(WorkitemExecutionAlertNotification.Observation.class));
    }

    @Test
    void progressOnTheSameDispatchRearmsTheEpisode() {
        DispatchDO latest = dispatch(5L, DispatchStatus.PAUSED, ACTIVATION.getTime() + 30 * 60_000L);
        givenLatest(latest);
        when(alertDao.findStateForUpdate(TENANT, WID))
                .thenReturn(state(5L, true, true, new Date(ACTIVATION.getTime() + 60_000L)));

        service.observe(TENANT, WID, new Date(NOW));

        verify(notification).notify(any(WorkitemDO.class), any(WorkitemExecutionAlertNotification.Observation.class));
    }

    @Test
    void stalledThenTerminalOnTheSameDispatchDoesNotResend() {
        DispatchDO latest = dispatch(5L, DispatchStatus.FAILED, ACTIVATION.getTime() + 90 * 60_000L);
        givenLatest(latest);
        when(alertDao.findStateForUpdate(TENANT, WID))
                .thenReturn(state(5L, true, true, new Date(ACTIVATION.getTime() + 60_000L)));

        service.observe(TENANT, WID, new Date(NOW));

        verify(notification, never()).notify(any(WorkitemDO.class),
                any(WorkitemExecutionAlertNotification.Observation.class));
    }

    @Test
    void recoveryClosesTheEpisodeAndRearms() {
        DispatchDO running = dispatch(5L, DispatchStatus.RUNNING, NOW - 60_000L);
        givenLatest(running);
        when(alertDao.findStateForUpdate(TENANT, WID))
                .thenReturn(state(5L, true, true, new Date(ACTIVATION.getTime() + 60_000L)));

        service.observe(TENANT, WID, new Date(NOW));

        WorkitemExecutionAlertStateDO saved = captureState();
        assertEquals(WorkitemExecutionAlertService.CONDITION_OK, saved.getAlertCondition());
        assertFalse(saved.isEpisodeOpen());
        assertFalse(saved.isNotified());
        verify(notification, never()).notify(any(WorkitemDO.class),
                any(WorkitemExecutionAlertNotification.Observation.class));
    }

    @Test
    void abnormalityThatStartedBeforeActivationIsBaselineSuppressed() {
        DispatchDO latest = dispatch(5L, DispatchStatus.PAUSED, ACTIVATION.getTime() - 60_000L);
        givenLatest(latest);
        when(alertDao.findStateForUpdate(TENANT, WID)).thenReturn(state(null, false, false, null));

        service.observe(TENANT, WID, new Date(NOW));

        verify(notification, never()).notify(any(WorkitemDO.class),
                any(WorkitemExecutionAlertNotification.Observation.class));
        WorkitemExecutionAlertStateDO saved = captureState();
        assertTrue(saved.isNotified());
        assertTrue(saved.isEpisodeOpen());
    }

    @Test
    void terminalFactNotifiesEvenWhenTheWorkitemIsNoLongerInProgress() {
        when(statusNodeDao.findById(5L)).thenReturn(node("DONE"));
        WorkitemExecutionAlertFactDO fact = fact(1L, 5L, DispatchStatus.FAILED, new Date(NOW - 60_000L));
        givenPendingFact(fact);
        givenDispatchForFact(fact, DispatchStatus.FAILED);

        int handled = service.processPendingFacts(10);

        assertEquals(1, handled);
        verify(notification).notify(any(WorkitemDO.class), any(WorkitemExecutionAlertNotification.Observation.class));
        verify(alertDao).markFactProcessed(1L, true);
    }

    @Test
    void terminalFactCommittedBeforeActivationIsSuppressed() {
        WorkitemExecutionAlertFactDO fact = fact(1L, 5L, DispatchStatus.FAILED, new Date(ACTIVATION.getTime() - 1));
        givenPendingFact(fact);
        givenDispatchForFact(fact, DispatchStatus.FAILED);

        service.processPendingFacts(10);

        verify(notification, never()).notify(any(WorkitemDO.class),
                any(WorkitemExecutionAlertNotification.Observation.class));
        verify(alertDao).markFactProcessed(1L, false);
    }

    @Test
    void terminalFactForAnAlreadyNotifiedEpisodeIsAcknowledgedWithoutResend() {
        WorkitemExecutionAlertFactDO fact = fact(1L, 5L, DispatchStatus.FAILED, new Date(NOW - 60_000L));
        givenPendingFact(fact);
        givenDispatchForFact(fact, DispatchStatus.FAILED);
        when(alertDao.findStateForUpdate(TENANT, WID)).thenReturn(state(5L, true, true, new Date()));

        service.processPendingFacts(10);

        verify(notification, never()).notify(any(WorkitemDO.class),
                any(WorkitemExecutionAlertNotification.Observation.class));
        verify(alertDao).markFactProcessed(1L, true);
    }

    @Test
    void categoryChangeFactCanMakeAnOlderIdleDispatchEligible() {
        givenLatest(dispatch(5L, DispatchStatus.PAUSED, ACTIVATION.getTime() - 120_000L));
        WorkitemExecutionAlertFactDO fact = categoryFact(1L, new Date(NOW));
        when(alertDao.listPendingFacts(10)).thenReturn(List.of(fact));
        when(alertDao.findFactById(1L)).thenReturn(fact);
        when(alertDao.findStateForUpdate(TENANT, WID)).thenReturn(state(null, false, false, null));

        service.processPendingFacts(10);

        verify(notification).notify(any(WorkitemDO.class), any(WorkitemExecutionAlertNotification.Observation.class));
    }

    @Test
    void aNewDeliveryAttemptRearmsEvenWhileThePreviousEpisodeIsOpen() {
        WorkitemExecutionAlertFactDO fact = fact(1L, 6L, DispatchStatus.FAILED, new Date(NOW - 60_000L));
        givenPendingFact(fact);
        givenDispatchForFact(fact, DispatchStatus.FAILED);
        when(alertDao.findStateForUpdate(TENANT, WID)).thenReturn(state(5L, true, true, new Date()));

        service.processPendingFacts(10);

        verify(notification).notify(any(WorkitemDO.class), any(WorkitemExecutionAlertNotification.Observation.class));
    }

    @Test
    void captureOnlyRecordsFormalFailureAndTimeoutForWorkitemDispatches() {
        DispatchDO failed = dispatch(5L, DispatchStatus.FAILED, NOW);

        service.captureDispatchTerminal(failed, DispatchStatus.FAILED, new Date(NOW));
        service.captureDispatchTerminal(failed, DispatchStatus.CANCELED, new Date(NOW));
        DispatchDO scheduled = dispatch(6L, DispatchStatus.FAILED, NOW);
        scheduled.setSourceType("SCHEDULED_TASK_RUN");
        service.captureDispatchTerminal(scheduled, DispatchStatus.FAILED, new Date(NOW));

        verify(alertDao, times(1)).insertFactIgnore(eq(TENANT), eq(WID), eq(5L),
                eq(WorkitemExecutionAlertFactDO.SOURCE_DISPATCH_TERMINAL), eq("5:FAILED"), eq("FAILED"), any(Date.class));
    }

    @Test
    void disabledFeatureDoesNotRecordFactsOrConsumeThem() {
        service.setEnabled(false);
        DispatchDO failed = dispatch(5L, DispatchStatus.FAILED, NOW);

        service.captureDispatchTerminal(failed, DispatchStatus.FAILED, new Date(NOW));
        int handled = service.processPendingFacts(10);

        assertEquals(0, handled);
        verify(alertDao, never()).insertFactIgnore(anyLong(), anyLong(), anyLong(), any(), any(), any(), any());
        verify(alertDao, never()).listPendingFacts(10);
    }

    @Test
    void scanReconcilesTheNewestUnprocessedCandidatesWithoutCursorWrites() {
        WorkitemExecutionAlertCandidate candidate = candidateAt(WID, 5L);
        when(alertDao.listTerminalCandidates(any(Date.class), eq(10))).thenReturn(List.of(candidate));
        when(alertDao.listStalledCandidates(any(Date.class), any(Date.class), eq(10))).thenReturn(List.of());
        when(alertDao.listOpenEpisodeCandidates(any(Date.class), eq(10))).thenReturn(List.of());
        givenLatest(dispatch(5L, DispatchStatus.FAILED, ACTIVATION.getTime() + 60_000L));
        when(alertDao.findStateForUpdate(TENANT, WID)).thenReturn(state(null, false, false, null));

        service.scan(10, NOW);

        // Progress comes from the state ledger, not a wrapping cursor: the same page is safe to re-read.
        verify(notification).notify(any(WorkitemDO.class), any(WorkitemExecutionAlertNotification.Observation.class));
    }

    @Test
    void scanRechecksOpenEpisodesOnlyAfterTheConfiguredInterval() {
        when(alertDao.listTerminalCandidates(any(Date.class), eq(10))).thenReturn(List.of());
        when(alertDao.listStalledCandidates(any(Date.class), any(Date.class), eq(10))).thenReturn(List.of());
        when(alertDao.listOpenEpisodeCandidates(any(Date.class), eq(10))).thenReturn(List.of());

        service.scan(10, NOW);

        verify(alertDao).listOpenEpisodeCandidates(eq(new Date(NOW - 300_000L)), eq(10));
    }



    @Test
    void zeroLimitIsNoop() {
        assertEquals(0, service.processPendingFacts(0));
        service.scan(0, NOW);

        verify(alertDao, never()).listPendingFacts(anyInt());
    }

    @Test
    void pendingFactWithoutIdIsSkipped() {
        when(alertDao.listPendingFacts(10)).thenReturn(List.of(new WorkitemExecutionAlertFactDO()));

        assertEquals(0, service.processPendingFacts(10));
    }

    @Test
    void factRemovedBeforeProcessingIsIgnored() {
        WorkitemExecutionAlertFactDO fact = fact(1L, 5L, DispatchStatus.FAILED, new Date(NOW));
        when(alertDao.listPendingFacts(10)).thenReturn(List.of(fact));
        when(alertDao.findFactById(1L)).thenReturn(null);

        service.processPendingFacts(10);

        verify(notification, never()).notify(any(WorkitemDO.class),
                any(WorkitemExecutionAlertNotification.Observation.class));
    }

    @Test
    void observeWithoutTimestampUsesNow() {
        givenLatest(dispatch(5L, DispatchStatus.RUNNING, NOW - 60_000L));
        when(alertDao.findStateForUpdate(TENANT, WID)).thenReturn(null);

        service.observe(TENANT, WID, null);

        verify(workitemDao).findById(WID);
    }

    @Test
    void scanWithNoCandidatesStillChecksEveryWindow() {
        when(alertDao.listTerminalCandidates(any(Date.class), eq(10))).thenReturn(List.of());
        when(alertDao.listStalledCandidates(any(Date.class), any(Date.class), eq(10))).thenReturn(List.of());
        when(alertDao.listOpenEpisodeCandidates(any(Date.class), eq(10))).thenReturn(List.of());

        service.scan(10, NOW);

        verify(alertDao).listStalledCandidates(any(Date.class), any(Date.class), eq(10));
        verify(alertDao, never()).updateState(any(WorkitemExecutionAlertStateDO.class));
    }

    @Test
    void captureIgnoresMissingDispatch() {
        service.captureDispatchTerminal(null, DispatchStatus.FAILED, new Date(NOW));

        verify(alertDao, never()).insertFactIgnore(anyLong(), anyLong(), any(), anyString(), anyString(),
                anyString(), any(Date.class));
    }

    @Test
    void captureDefaultsSourceTimeWhenCommittedAtIsMissing() {
        DispatchDO failed = dispatch(5L, DispatchStatus.TIMEOUT, NOW);

        service.captureDispatchTerminal(failed, DispatchStatus.TIMEOUT, null);

        verify(alertDao).insertFactIgnore(eq(TENANT), eq(WID), eq(5L),
                eq(WorkitemExecutionAlertFactDO.SOURCE_DISPATCH_TERMINAL), eq("5:TIMEOUT"), eq("TIMEOUT"), any(Date.class));
    }

    @Test
    void activationIsCachedPerInstance() {
        Date first = service.activation();
        Date second = service.activation();

        assertEquals(first, second);
        verify(alertDao, times(1)).ensureActivation();
    }

    @Test
    void activationWithoutWatermarkReturnsNull() {
        when(alertDao.watermark()).thenReturn(null);

        assertNull(service.activation());
    }

    @Test
    void captureCategoryChangeWritesOneFactPerAffectedWorkitem() {
        when(alertDao.listLiveWorkitemIdsByStatusNodeAfter(5L, 0L, 1000))
                .thenReturn(Arrays.asList(42L, null, 43L));

        service.captureCategoryChange(TENANT, 5L, "INIT", "IN_PROGRESS");

        verify(alertDao, times(2)).insertFactIgnore(eq(TENANT), anyLong(), isNull(),
                eq(WorkitemExecutionAlertFactDO.SOURCE_STATUS_CATEGORY), anyString(), eq("IN_PROGRESS"), any(Date.class));
    }

    @Test
    void captureCategoryChangePaginatesBeyondTheFirstPage() {
        List<Long> firstPage = new java.util.ArrayList<>();
        for (long id = 1; id <= 1000; id++) {
            firstPage.add(id);
        }
        when(alertDao.listLiveWorkitemIdsByStatusNodeAfter(5L, 0L, 1000)).thenReturn(firstPage);
        when(alertDao.listLiveWorkitemIdsByStatusNodeAfter(5L, 1000L, 1000)).thenReturn(List.of(1001L));

        service.captureCategoryChange(TENANT, 5L, "INIT", "DONE");

        verify(alertDao, times(1001)).insertFactIgnore(eq(TENANT), anyLong(), isNull(),
                eq(WorkitemExecutionAlertFactDO.SOURCE_STATUS_CATEGORY), anyString(), eq("DONE"), any(Date.class));
        verify(alertDao).listLiveWorkitemIdsByStatusNodeAfter(5L, 1000L, 1000);
    }

    @Test
    void categoryFactsUseUniqueRevisionsAcrossRepeatedTransitions() {
        when(alertDao.listLiveWorkitemIdsByStatusNodeAfter(5L, 0L, 1000)).thenReturn(List.of(42L));

        service.captureCategoryChange(TENANT, 5L, "IN_PROGRESS", "DONE");
        service.captureCategoryChange(TENANT, 5L, "IN_PROGRESS", "DONE");

        org.mockito.ArgumentCaptor<String> revisions = org.mockito.ArgumentCaptor.forClass(String.class);
        verify(alertDao, times(2)).insertFactIgnore(eq(TENANT), eq(WID), isNull(),
                eq(WorkitemExecutionAlertFactDO.SOURCE_STATUS_CATEGORY), revisions.capture(), eq("DONE"),
                any(Date.class));
        List<String> captured = revisions.getAllValues();
        assertFalse(captured.get(0).equals(captured.get(1)));
        assertTrue(captured.get(0).startsWith("5:IN_PROGRESS->DONE:42:"));
    }

    @Test
    void captureCategoryChangeIgnoresNoopAndDisabled() {
        service.captureCategoryChange(TENANT, 5L, "IN_PROGRESS", "IN_PROGRESS");
        service.setEnabled(false);
        service.captureCategoryChange(TENANT, 5L, "INIT", "DONE");

        verify(alertDao, never()).listLiveWorkitemIdsByStatusNodeAfter(anyLong(), anyLong(), anyInt());
    }

    @Test
    void captureWorkitemCategoryChangeSkipsUnchangedCategories() {
        service.captureWorkitemCategoryChange(TENANT, WID, "IN_PROGRESS", "IN_PROGRESS");
        service.setEnabled(false);
        service.captureWorkitemCategoryChange(TENANT, WID, "DONE", "IN_PROGRESS");

        verify(alertDao, never()).insertFactIgnore(anyLong(), anyLong(), any(),
                eq(WorkitemExecutionAlertFactDO.SOURCE_WORKITEM_CATEGORY), anyString(), anyString(), any(Date.class));
    }

    @Test
    void processPendingFactsSkipsNullAndContinuesAfterFailure() {
        WorkitemExecutionAlertFactDO bad = fact(2L, 5L, DispatchStatus.FAILED, new Date(NOW));
        when(alertDao.listPendingFacts(10)).thenReturn(Arrays.asList(null, bad));
        when(alertDao.findFactById(2L)).thenThrow(new RuntimeException("boom"));

        assertEquals(0, service.processPendingFacts(10));
    }

    @Test
    void processedFactIsIgnoredOnReplay() {
        WorkitemExecutionAlertFactDO processed = fact(1L, 5L, DispatchStatus.FAILED, new Date(NOW));
        processed.setProcessed(true);
        when(alertDao.listPendingFacts(10)).thenReturn(List.of(processed));
        when(alertDao.findFactById(1L)).thenReturn(processed);

        service.processPendingFacts(10);

        verify(notification, never()).notify(any(WorkitemDO.class),
                any(WorkitemExecutionAlertNotification.Observation.class));
    }

    @Test
    void scanWithoutWatermarkIsNoop() {
        when(alertDao.watermark()).thenReturn(null);

        service.scan(10, NOW);

        verify(alertDao, never()).listTerminalCandidates(any(Date.class), anyInt());
    }

    @Test
    void disabledScanIsNoop() {
        service.setEnabled(false);

        service.scan(10, NOW);

        verify(alertDao, never()).watermark();
    }

    @Test
    void scanIsolatesCandidateFailures() {
        WorkitemExecutionAlertCandidate candidate = new WorkitemExecutionAlertCandidate();
        candidate.setTenantId(TENANT);
        candidate.setWorkitemId(WID);
        candidate.setDispatchId(5L);
        when(alertDao.listTerminalCandidates(any(Date.class), eq(10))).thenReturn(List.of(candidate));
        when(alertDao.listStalledCandidates(any(Date.class), any(Date.class), eq(10))).thenReturn(List.of());
        when(alertDao.listOpenEpisodeCandidates(any(Date.class), eq(10))).thenReturn(List.of());
        when(workitemDao.findById(WID)).thenThrow(new RuntimeException("boom"));

        service.scan(10, NOW);

        verify(alertDao, never()).updateState(any(WorkitemExecutionAlertStateDO.class));
    }

    @Test
    void terminalFactForMissingWorkitemIsAcknowledgedWithoutNotification() {
        WorkitemExecutionAlertFactDO fact = fact(1L, 5L, DispatchStatus.FAILED, new Date(NOW - 60_000L));
        when(alertDao.listPendingFacts(10)).thenReturn(List.of(fact));
        when(alertDao.findFactById(1L)).thenReturn(fact);
        when(workitemDao.findById(WID)).thenReturn(null);

        service.processPendingFacts(10);

        verify(alertDao).markFactProcessed(1L, false);
        verify(notification, never()).notify(any(WorkitemDO.class),
                any(WorkitemExecutionAlertNotification.Observation.class));
    }

    @Test
    void terminalFactForMissingDispatchIsAcknowledgedWithoutNotification() {
        WorkitemExecutionAlertFactDO fact = fact(1L, 5L, DispatchStatus.FAILED, new Date(NOW - 60_000L));
        when(alertDao.listPendingFacts(10)).thenReturn(List.of(fact));
        when(alertDao.findFactById(1L)).thenReturn(fact);
        when(dispatchDao.findById(5L)).thenReturn(null);

        service.processPendingFacts(10);

        verify(alertDao).markFactProcessed(1L, false);
    }

    @Test
    void sameEpisodeNotYetNotifiedIsDelivered() {
        DispatchDO latest = dispatch(5L, DispatchStatus.PAUSED, ACTIVATION.getTime() + 60_000L);
        givenLatest(latest);
        when(alertDao.findStateForUpdate(TENANT, WID)).thenReturn(
                state(5L, true, false, new Date(ACTIVATION.getTime() + 60_000L)));

        service.observe(TENANT, WID, new Date(NOW));

        verify(notification).notify(any(WorkitemDO.class), any(WorkitemExecutionAlertNotification.Observation.class));
    }

    @Test
    void healthyUnchangedStateSkipsWrite() {
        DispatchDO running = dispatch(5L, DispatchStatus.RUNNING, NOW - 60_000L);
        givenLatest(running);
        WorkitemExecutionAlertStateDO state = state(5L, false, false, running.getGmtModified());
        when(alertDao.findStateForUpdate(TENANT, WID)).thenReturn(state);

        service.observe(TENANT, WID, new Date(NOW));

        verify(alertDao, never()).updateState(any(WorkitemExecutionAlertStateDO.class));
    }

    @Test
    void missingStateRowFallsBackToFreshLedger() {
        givenLatest(dispatch(5L, DispatchStatus.PAUSED, ACTIVATION.getTime() + 60_000L));
        when(alertDao.findStateForUpdate(TENANT, WID)).thenReturn(null);
        when(alertDao.updateState(any(WorkitemExecutionAlertStateDO.class))).thenReturn(0);

        service.observe(TENANT, WID, new Date(NOW));

        verify(notification).notify(any(WorkitemDO.class), any(WorkitemExecutionAlertNotification.Observation.class));
    }

    @Test
    void deletedWorkitemIsSkipped() {
        WorkitemDO deleted = workitem();
        deleted.setIsDeleted(1);
        when(workitemDao.findById(WID)).thenReturn(deleted);

        service.observe(TENANT, WID, new Date(NOW));

        verify(notification, never()).notify(any(WorkitemDO.class),
                any(WorkitemExecutionAlertNotification.Observation.class));
    }

    @Test
    void latestDispatchEmptyClosesQuietly() {
        when(dispatchDao.listLatestByWorkitemIds(eq(TENANT), anyList())).thenReturn(List.of());
        when(alertDao.findStateForUpdate(TENANT, WID)).thenReturn(null);

        service.observe(TENANT, WID, new Date(NOW));

        verify(alertDao, never()).updateState(any(WorkitemExecutionAlertStateDO.class));
    }

    @Test
    void resolvesTheFailedRuntimeStepForTheNotification() {
        DispatchRuntimeEventDO started = event("第一步", null);
        DispatchRuntimeEventDO failed = event("上传执行结果", "解析失败");
        DispatchRuntimeEventDO blank = event(" ", null);
        when(runtimeEventDao.listByDispatchInArrivalOrder(TENANT, 5L))
                .thenReturn(Arrays.asList(started, failed, blank));
        WorkitemExecutionAlertFactDO fact = fact(1L, 5L, DispatchStatus.FAILED, new Date(NOW - 60_000L));
        givenPendingFact(fact);
        givenDispatchForFact(fact, DispatchStatus.FAILED);

        service.processPendingFacts(10);

        ArgumentCaptor<WorkitemExecutionAlertNotification.Observation> captor =
                ArgumentCaptor.forClass(WorkitemExecutionAlertNotification.Observation.class);
        verify(notification).notify(any(WorkitemDO.class), captor.capture());
        assertEquals("上传执行结果", captor.getValue().stepName());
    }

    @Test
    void fallsBackToTheSdlcStepNameWhenRuntimeEventsAreMissing() {
        WorkitemExecutionAlertFactDO fact = fact(1L, 5L, DispatchStatus.FAILED, new Date(NOW - 60_000L));
        givenPendingFact(fact);
        DispatchDO dispatch = dispatch(5L, DispatchStatus.FAILED, fact.getSourceTime().getTime());
        dispatch.setSdlcStepId(77L);
        when(dispatchDao.findById(5L)).thenReturn(dispatch);
        SdlcStepDO step = new SdlcStepDO();
        step.setName("编码实现");
        when(sdlcStepDao.findById(77L)).thenReturn(step);

        service.processPendingFacts(10);

        ArgumentCaptor<WorkitemExecutionAlertNotification.Observation> captor =
                ArgumentCaptor.forClass(WorkitemExecutionAlertNotification.Observation.class);
        verify(notification).notify(any(WorkitemDO.class), captor.capture());
        assertEquals("编码实现", captor.getValue().stepName());
    }

    @Test
    void stepLookupFailuresDoNotBlockTheNotification() {
        WorkitemExecutionAlertFactDO fact = fact(1L, 5L, DispatchStatus.FAILED, new Date(NOW - 60_000L));
        givenPendingFact(fact);
        DispatchDO dispatch = dispatch(5L, DispatchStatus.FAILED, fact.getSourceTime().getTime());
        dispatch.setSdlcStepId(77L);
        when(dispatchDao.findById(5L)).thenReturn(dispatch);
        when(runtimeEventDao.listByDispatchInArrivalOrder(TENANT, 5L)).thenThrow(new RuntimeException("boom"));
        when(sdlcStepDao.findById(77L)).thenThrow(new RuntimeException("boom"));

        service.processPendingFacts(10);

        ArgumentCaptor<WorkitemExecutionAlertNotification.Observation> captor =
                ArgumentCaptor.forClass(WorkitemExecutionAlertNotification.Observation.class);
        verify(notification).notify(any(WorkitemDO.class), captor.capture());
        assertNull(captor.getValue().stepName());
    }


    private static WorkitemExecutionAlertFactDO workitemCategoryFact(long id, Date sourceTime) {
        WorkitemExecutionAlertFactDO fact = new WorkitemExecutionAlertFactDO();
        fact.setId(id);
        fact.setTenantId(TENANT);
        fact.setWorkitemId(WID);
        fact.setSource(WorkitemExecutionAlertFactDO.SOURCE_WORKITEM_CATEGORY);
        fact.setConditionStatus("IN_PROGRESS");
        fact.setSourceTime(sourceTime);
        return fact;
    }

    private static DispatchRuntimeEventDO event(String stepName, String error) {
        DispatchRuntimeEventDO event = new DispatchRuntimeEventDO();
        event.setTenantId(TENANT);
        event.setDispatchId(5L);
        event.setStepName(stepName);
        event.setError(error);
        return event;
    }


    @Test
    void workitemCategoryFactUsesTheFactTimeAsOnsetFloor() {
        DispatchDO paused = dispatch(5L, DispatchStatus.PAUSED, ACTIVATION.getTime() - 120_000L);
        when(dispatchDao.listLatestByWorkitemIds(eq(TENANT), anyList())).thenReturn(List.of(paused));
        WorkitemExecutionAlertFactDO fact = workitemCategoryFact(1L, new Date(NOW));
        when(alertDao.listPendingFacts(10)).thenReturn(List.of(fact));
        when(alertDao.findFactById(1L)).thenReturn(fact);
        when(alertDao.findStateForUpdate(TENANT, WID)).thenReturn(state(null, false, false, null));

        service.processPendingFacts(10);

        verify(notification).notify(any(WorkitemDO.class), any(WorkitemExecutionAlertNotification.Observation.class));
        // The fact is acknowledged so replay cannot starve later facts.
        verify(alertDao).markFactProcessed(1L, true);
    }

    @Test
    void workitemCategoryFactClosesTheEpisodeWhenLeavingInProgress() {
        when(statusNodeDao.findById(5L)).thenReturn(node("DONE"));
        DispatchDO paused = dispatch(5L, DispatchStatus.PAUSED, ACTIVATION.getTime() + 60_000L);
        when(dispatchDao.listLatestByWorkitemIds(eq(TENANT), anyList())).thenReturn(List.of(paused));
        WorkitemExecutionAlertFactDO fact = workitemCategoryFact(1L, new Date(NOW));
        when(alertDao.listPendingFacts(10)).thenReturn(List.of(fact));
        when(alertDao.findFactById(1L)).thenReturn(fact);
        when(alertDao.findStateForUpdate(TENANT, WID))
                .thenReturn(state(5L, true, true, paused.getGmtModified()));

        service.processPendingFacts(10);

        verify(notification, never()).notify(any(WorkitemDO.class),
                any(WorkitemExecutionAlertNotification.Observation.class));
        WorkitemExecutionAlertStateDO saved = captureState();
        assertEquals(WorkitemExecutionAlertService.CONDITION_OK, saved.getAlertCondition());
        assertFalse(saved.isEpisodeOpen());
        verify(alertDao).markFactProcessed(1L, false);
    }

    @Test
    void repeatedWorkitemTransitionsProduceDistinctFactRevisions() {
        service.captureWorkitemCategoryChange(TENANT, WID, "DONE", "IN_PROGRESS");
        service.captureWorkitemCategoryChange(TENANT, WID, "DONE", "IN_PROGRESS");

        org.mockito.ArgumentCaptor<String> revisions = org.mockito.ArgumentCaptor.forClass(String.class);
        verify(alertDao, times(2)).insertFactIgnore(eq(TENANT), eq(WID), isNull(),
                eq(WorkitemExecutionAlertFactDO.SOURCE_WORKITEM_CATEGORY), revisions.capture(),
                eq("IN_PROGRESS"), any(Date.class));
        List<String> captured = revisions.getAllValues();
        assertFalse(captured.get(0).equals(captured.get(1)));
        assertTrue(captured.get(0).startsWith("42:DONE->IN_PROGRESS:"));
    }

    @Test
    void terminalFactWithoutRecipientsKeepsTheEpisodeRetryable() {
        when(notification.notify(any(WorkitemDO.class),
                any(WorkitemExecutionAlertNotification.Observation.class))).thenReturn(0);
        WorkitemExecutionAlertFactDO fact = fact(1L, 5L, DispatchStatus.FAILED, new Date(NOW - 60_000L));
        givenPendingFact(fact);
        givenDispatchForFact(fact, DispatchStatus.FAILED);

        service.processPendingFacts(10);

        WorkitemExecutionAlertStateDO saved = captureState();
        assertFalse(saved.isNotified());
        verify(alertDao).markFactProcessed(1L, false);
    }

    @Test
    void noRecipientsKeepsTheEpisodeOpenForLaterRecipients() {
        when(notification.notify(any(WorkitemDO.class),
                any(WorkitemExecutionAlertNotification.Observation.class))).thenReturn(0, 1);
        DispatchDO latest = dispatch(5L, DispatchStatus.PAUSED, ACTIVATION.getTime() + 60_000L);
        givenLatest(latest);
        when(alertDao.findStateForUpdate(TENANT, WID)).thenReturn(state(null, false, false, null));

        service.observe(TENANT, WID, new Date(NOW));
        service.observe(TENANT, WID, new Date(NOW));

        verify(notification, times(2)).notify(any(WorkitemDO.class),
                any(WorkitemExecutionAlertNotification.Observation.class));
    }


    @Test
    void scanToleratesNullCandidatePages() {
        when(alertDao.listTerminalCandidates(any(Date.class), eq(10))).thenReturn(null);
        when(alertDao.listStalledCandidates(any(Date.class), any(Date.class), eq(10))).thenReturn(null);
        when(alertDao.listOpenEpisodeCandidates(any(Date.class), eq(10))).thenReturn(null);

        service.scan(10, NOW);

        verify(alertDao, never()).updateState(any(WorkitemExecutionAlertStateDO.class));
    }

    @Test
    void scanSkipsNullCandidateEntries() {
        when(alertDao.listTerminalCandidates(any(Date.class), eq(10)))
                .thenReturn(Arrays.asList((WorkitemExecutionAlertCandidate) null));
        when(alertDao.listStalledCandidates(any(Date.class), any(Date.class), eq(10))).thenReturn(List.of());
        when(alertDao.listOpenEpisodeCandidates(any(Date.class), eq(10))).thenReturn(List.of());

        service.scan(10, NOW);

        verify(workitemDao, never()).findById(anyLong());
    }

    @Test
    void captureCategoryChangeStopsOnAnEmptyPage() {
        when(alertDao.listLiveWorkitemIdsByStatusNodeAfter(5L, 0L, 1000)).thenReturn(List.of());

        service.captureCategoryChange(TENANT, 5L, "INIT", "DONE");

        verify(alertDao, never()).insertFactIgnore(anyLong(), anyLong(), any(), anyString(), anyString(),
                anyString(), any(Date.class));
    }

    private void givenPendingFact(WorkitemExecutionAlertFactDO fact) {
        when(alertDao.listPendingFacts(10)).thenReturn(List.of(fact));
        when(alertDao.findFactById(fact.getId())).thenReturn(fact);
        when(alertDao.findStateForUpdate(TENANT, WID)).thenReturn(state(null, false, false, null));
    }

    private void givenDispatchForFact(WorkitemExecutionAlertFactDO fact, String status) {
        DispatchDO dispatch = dispatch(fact.getDispatchId(), status, fact.getSourceTime().getTime());
        when(dispatchDao.findById(fact.getDispatchId())).thenReturn(dispatch);
        when(dispatchDao.listLatestByWorkitemIds(eq(TENANT), anyList())).thenReturn(List.of(dispatch));
    }

    private void givenLatest(DispatchDO latest) {
        when(dispatchDao.listLatestByWorkitemIds(eq(TENANT), anyList())).thenReturn(List.of(latest));
    }

    private WorkitemExecutionAlertStateDO captureState() {
        ArgumentCaptor<WorkitemExecutionAlertStateDO> captor =
                ArgumentCaptor.forClass(WorkitemExecutionAlertStateDO.class);
        verify(alertDao, org.mockito.Mockito.atLeastOnce()).updateState(captor.capture());
        return captor.getValue();
    }

    private static WorkitemDO workitem() {
        WorkitemDO workitem = new WorkitemDO();
        workitem.setId(WID);
        workitem.setTenantId(TENANT);
        workitem.setTitle("更新执行器配置");
        workitem.setStatusNodeId(5L);
        workitem.setAssigneeType("HUMAN");
        workitem.setAssigneeRef(2L);
        workitem.setAssignOperatorId(1L);
        workitem.setCreatorId(9L);
        workitem.setIsDeleted(0);
        return workitem;
    }

    private static StatusNodeDO node(String category) {
        StatusNodeDO node = new StatusNodeDO();
        node.setId(5L);
        node.setTenantId(TENANT);
        node.setCategory(category);
        node.setName("进行中");
        return node;
    }

    private static DispatchDO dispatch(long id, String status, long modifiedMs) {
        DispatchDO dispatch = new DispatchDO();
        dispatch.setId(id);
        dispatch.setTenantId(TENANT);
        dispatch.setWorkitemId(WID);
        dispatch.setSourceType("WORKITEM");
        dispatch.setStatus(status);
        dispatch.setGmtModified(new Date(modifiedMs));
        return dispatch;
    }

    private static WorkitemExecutionAlertStateDO state(Long dispatchId, boolean open, boolean notified, Date idleAnchor) {
        WorkitemExecutionAlertStateDO state = new WorkitemExecutionAlertStateDO();
        state.setId(1L);
        state.setTenantId(TENANT);
        state.setWorkitemId(WID);
        state.setDispatchId(dispatchId);
        state.setAlertCondition(WorkitemExecutionAlertService.CONDITION_OK);
        state.setEpisodeOpen(open);
        state.setNotified(notified);
        state.setIdleAnchor(idleAnchor);
        state.setVersion(0);
        return state;
    }

    private static WorkitemExecutionAlertFactDO fact(long id, long dispatchId, String status, Date sourceTime) {
        WorkitemExecutionAlertFactDO fact = new WorkitemExecutionAlertFactDO();
        fact.setId(id);
        fact.setTenantId(TENANT);
        fact.setWorkitemId(WID);
        fact.setDispatchId(dispatchId);
        fact.setSource(WorkitemExecutionAlertFactDO.SOURCE_DISPATCH_TERMINAL);
        fact.setConditionStatus(status);
        fact.setSourceTime(sourceTime);
        return fact;
    }

    private static WorkitemExecutionAlertFactDO categoryFact(long id, Date sourceTime) {
        WorkitemExecutionAlertFactDO fact = new WorkitemExecutionAlertFactDO();
        fact.setId(id);
        fact.setTenantId(TENANT);
        fact.setWorkitemId(WID);
        fact.setSource(WorkitemExecutionAlertFactDO.SOURCE_STATUS_CATEGORY);
        fact.setConditionStatus("IN_PROGRESS");
        fact.setSourceTime(sourceTime);
        return fact;
    }

    private static WorkitemExecutionAlertWatermark watermark() {
        WorkitemExecutionAlertWatermark watermark = new WorkitemExecutionAlertWatermark();
        watermark.setActivationTime(ACTIVATION);
        return watermark;
    }

    private static WorkitemExecutionAlertCandidate candidateAt(long workitemId, long dispatchId) {
        WorkitemExecutionAlertCandidate candidate = new WorkitemExecutionAlertCandidate();
        candidate.setTenantId(TENANT);
        candidate.setWorkitemId(workitemId);
        candidate.setDispatchId(dispatchId);
        return candidate;
    }

    private static PlatformTransactionManager transactionManager() {
        return new AbstractPlatformTransactionManager() {
            @Override
            protected Object doGetTransaction() {
                return new Object();
            }

            @Override
            protected void doBegin(Object transaction, TransactionDefinition definition) {
            }

            @Override
            protected void doCommit(DefaultTransactionStatus status) {
            }

            @Override
            protected void doRollback(DefaultTransactionStatus status) {
            }
        };
    }
}