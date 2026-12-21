package com.aliyun.autowonder.dispatch;

import com.aliyun.autowonder.storage.ObjectStorage;
import com.aliyun.autowonder.storage.OssProperties;
import java.util.List;
import java.util.function.Supplier;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.test.util.ReflectionTestUtils;
import static org.mockito.Mockito.*;

class ManagedRecoveryCheckpointRetentionTest {
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void managedUploadCollectsExpiredCandidatesButNewPauseBetweenTransactionsProtectsTheSource(boolean pause) {
        DispatchCheckpointDao checkpoints = mock(DispatchCheckpointDao.class);
        DispatchDao dispatches = mock(DispatchDao.class);
        ObjectStorage storage = mock(ObjectStorage.class);
        DispatchResultStore store = mock(DispatchResultStore.class);
        var service = new DispatchCheckpointService(checkpoints, mock(DispatchRuntimeEventDao.class),
                dispatches, storage, new OssProperties());
        ReflectionTestUtils.setField(service, "resultStore", store);
        when(store.transaction(any())).thenAnswer(invocation -> ((Supplier<?>)invocation.getArgument(0)).get());

        DispatchDO owner = owner(DispatchStatus.RUNNING);
        DispatchDO latest = owner(pause ? DispatchStatus.PAUSED : DispatchStatus.RUNNING);
        when(dispatches.findByIdForUpdate(100L, 12L)).thenReturn(owner, latest);
        when(dispatches.listBySource(100L, "WORKITEM", 8L)).thenReturn(List.of(owner));
        var old = new DispatchCheckpointDO();
        old.setId(1L);
        old.setTenantId(100L);
        old.setDispatchId(12L);
        old.setOssRef("bucket/old");
        when(checkpoints.listLatestByDispatch(100L,12L,3)).thenReturn(List.of(old,new DispatchCheckpointDO(),new DispatchCheckpointDO()));
        when(checkpoints.listObsolete(100L,12L,2)).thenReturn(List.of(old));
        when(checkpoints.markGarbage(100,12,1)).thenReturn(1);
        when(checkpoints.findGarbageById(1)).thenReturn(old);
        var receipt = new DispatchCheckpointDO();
        receipt.setId(3L);
        receipt.setCheckpointSeq(3L);
        receipt.setOssRef("bucket/new");
        ReflectionTestUtils.invokeMethod(service, "compactManagedRecovery", owner, receipt);
        verify(checkpoints).markGarbage(100,12,1);
        if (pause) {
            verify(checkpoints).restoreGarbage(100,12,1);
            verify(storage, never()).delete(anyString());
        } else {
            verify(storage).delete("bucket/old");
            verify(checkpoints).deleteById(100L,12L,1L);
        }
        verify(storage, never()).delete("bucket/new");
    }

    private static DispatchDO owner(String status) {
        DispatchDO row = new DispatchDO();
        row.setId(12L);
        row.setTenantId(100L);
        row.setWorkitemId(8L);
        row.setExecutorId(7L);
        row.setAgentId(6L);
        row.setAttempt(1);
        row.setStatus(status);
        return row;
    }
}
