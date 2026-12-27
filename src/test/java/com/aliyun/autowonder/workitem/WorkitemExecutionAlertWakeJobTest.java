package com.aliyun.autowonder.workitem;

import org.junit.jupiter.api.Test;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

class WorkitemExecutionAlertWakeJobTest {

    private final WorkitemExecutionAlertService service = mock(WorkitemExecutionAlertService.class);


    @Test
    void wakeIsCoalescedWhileAConsumptionRoundIsPending() throws Exception {
        WorkitemExecutionAlertWakeJob job = new WorkitemExecutionAlertWakeJob(service);
        java.lang.reflect.Field pending = WorkitemExecutionAlertWakeJob.class.getDeclaredField("pending");
        pending.setAccessible(true);
        ((java.util.concurrent.atomic.AtomicBoolean) pending.get(job)).set(true);

        job.wake();

        verify(service, org.mockito.Mockito.never()).processPendingFacts(anyInt());
        job.destroy();
    }

    @Test
    void wakesAndDrainsPendingFactsOnABackgroundThread() throws Exception {
        CountDownLatch drained = new CountDownLatch(1);
        doAnswer(invocation -> {
            drained.countDown();
            return 1;
        }).when(service).processPendingFacts(7);
        WorkitemExecutionAlertWakeJob job = new WorkitemExecutionAlertWakeJob(service);
        job.setBatchSize(7);

        job.wake();

        assertTrue(drained.await(3, TimeUnit.SECONDS));
        verify(service).processPendingFacts(7);
        job.destroy();
    }

    @Test
    void consumptionFailureDoesNotKillTheWorker() throws Exception {
        CountDownLatch attempted = new CountDownLatch(1);
        doAnswer(invocation -> {
            attempted.countDown();
            throw new RuntimeException("boom");
        }).when(service).processPendingFacts(7);
        WorkitemExecutionAlertWakeJob job = new WorkitemExecutionAlertWakeJob(service);
        job.setBatchSize(7);

        job.wake();

        assertTrue(attempted.await(3, TimeUnit.SECONDS));
        job.destroy();
    }
}