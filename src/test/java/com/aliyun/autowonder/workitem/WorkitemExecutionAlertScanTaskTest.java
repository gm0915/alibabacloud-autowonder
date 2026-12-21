package com.aliyun.autowonder.workitem;

import org.junit.jupiter.api.Test;

import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class WorkitemExecutionAlertScanTaskTest {

    private final WorkitemExecutionAlertService service = mock(WorkitemExecutionAlertService.class);
    private final WorkitemExecutionAlertScanTask task = new WorkitemExecutionAlertScanTask(service);

    @Test
    void disabledFeatureSkipsTheSweep() {
        task.setEnabled(false);
        task.setBatchSize(10);

        task.run();

        verifyNoInteractions(service);
    }

    @Test
    void enabledSweepReplaysFactsAndRunsABoundedScan() {
        task.setEnabled(true);
        task.setBatchSize(10);

        task.run();

        verify(service).processPendingFacts(10);
        verify(service).scan(eq(10), anyLong());
    }

    @Test
    void sweepFailuresAreIsolated() {
        task.setEnabled(true);
        task.setBatchSize(10);
        when(service.processPendingFacts(10)).thenThrow(new RuntimeException("facts"));
        org.mockito.Mockito.doThrow(new RuntimeException("scan")).when(service).scan(eq(10), anyLong());

        task.run();

        verify(service).processPendingFacts(10);
        verify(service).scan(eq(10), anyLong());
    }

    @Test
    void nonPositiveBatchSizeSkipsTheSweep() {
        task.setEnabled(true);
        task.setBatchSize(0);

        task.run();

        verify(service, never()).processPendingFacts(0);
    }
}