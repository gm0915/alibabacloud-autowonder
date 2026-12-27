package com.aliyun.autowonder.debuglog;

import com.aliyun.autowonder.dispatch.*;
import com.aliyun.autowonder.storage.*;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ManagedDebugLogStorageIssueTest {
    @Test void managedIssueSignsGzipStageAndPreservesReturnedCapability() {
        var jdbc = mock(JdbcTemplate.class); var storage = mock(ObjectStorage.class);
        var writes = new ManagedWriteGuard(null); var owners = mock(ExecutionOwnershipService.class);
        writes.configureTransactions(mock(org.springframework.transaction.PlatformTransactionManager.class));
        var encoded = new AtomicReference<String>();
        when(jdbc.queryForObject(anyString(), eq(Integer.class))).thenReturn(1);
        when(jdbc.queryForList(anyString(), eq(String.class), eq(30L)))
                .thenAnswer(call -> encoded.get() == null ? List.of() : List.of(encoded.get()));
        when(jdbc.update(anyString(), anyString(), eq(7L), eq(30L)))
                .thenAnswer(call -> { encoded.set(call.getArgument(1)); return 1; });
        when(owners.currentGrant(7L, 20L, 30L, null))
                .thenReturn(new ManagedExecutionGrant.Verified(null, null, "reservation", "capsule"));
        var dispatch = new DispatchDO(); dispatch.setId(30L); dispatch.setTenantId(7L); dispatch.setExecutorId(20L);
        var properties = new OssProperties(); properties.setArtifactBucket("artifacts");
        String expected = "https://example.com/stage?security-token=fake&Signature=fake";
        when(storage.presignPut(eq("artifacts"), startsWith("managed-debug/stage/v1/7/30/"),
                eq(Duration.ofMinutes(20)), eq("application/gzip"))).thenReturn(expected);
        var pending = mock(Runnable.class);
        var service = new ManagedDebugLogStorage(jdbc, storage, properties, writes, owners, null);
        assertEquals(expected, service.issue(dispatch, "a".repeat(64), 12L, pending));
        verify(pending).run();
        verify(storage).presignPut(eq("artifacts"), startsWith("managed-debug/stage/v1/7/30/"),
                eq(Duration.ofMinutes(20)), eq("application/gzip"));
        verify(storage, never()).presignPut(anyString(), anyString(), any());
        assertTrue(encoded.get().contains("stageRef"));
    }
}
