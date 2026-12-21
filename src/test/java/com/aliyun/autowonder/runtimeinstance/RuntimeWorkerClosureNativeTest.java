package com.aliyun.autowonder.runtimeinstance;

import com.aliyun.autowonder.dispatch.ExecutionOwnershipService;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.ReflectionTestUtils;

import static com.aliyun.autowonder.runtimeinstance.ManagedProtocol.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class RuntimeWorkerClosureNativeTest {
    private static final String UNIT = "autowonder-install-worker-20-1.service";
    private static final String BIRTH = "51654:1795066899.543079";

    private void verify(String os, String containment, String invocation, boolean inactive) {
        var row = new RuntimeInstanceDO();
        row.setId(10L);
        row.setTenantId(7L);
        row.setInstallationId("install");
        row.setCommitRevision(2L);
        var jdbc = mock(JdbcTemplate.class);
        var service = spy(new RuntimeWorkerLifecycleService(null, null, null, null, null, jdbc, null, null));
        var manifest = new RuntimeReleaseController.SignedManifest(1, "r1", os, "arm64",
                "https://invalid.example/artifact", "a".repeat(64), "runtime", 1, "fixture", List.of(), "signature");
        doReturn(manifest).when(service).current(row);
        var auth = new RuntimeCredentialService.InstanceAuth(7, 10, 7, RuntimeCredentialService.Scope.MANAGER);
        var scope = new RuntimeWorkerLifecycleService.Scope(Decimal.of(20), Decimal.of(1), Decimal.of(1), "STOPPED", "RUNNING", "WHEN_IDLE");
        var source = new WorkerSnapshot(Decimal.of(20), Decimal.of(1), UNIT, BIRTH,
                "/owned/root", Decimal.of(1), "STOPPED", List.of(), List.of(), "install");
        var closed = new RuntimeInstanceOperationService.ClosedWorker(source, inactive, true, true);
        var unit = new ExecutionOwnershipService.WorkerUnit(UNIT, invocation, "boot", BIRTH, containment, List.of());
        ReflectionTestUtils.invokeMethod(service, "verifyClosed", row, auth, scope, closed, unit);
        assertEquals(2, mockingDetails(jdbc).getInvocations().stream()
                .filter(call -> call.getMethod().getName().equals("queryForList")).count());
    }

    @Test void nativeDarwinClosureUsesKernelCoalitionInsteadOfLinuxUnitPath() {
        assertDoesNotThrow(() -> verify("darwin", "/darwin/coalition/68824", BIRTH, true));
    }

    @Test void existingLinuxUnitAndDescendantContainmentRemainAccepted() {
        assertDoesNotThrow(() -> verify("linux", "/owned/" + UNIT, "invocation", true));
        assertDoesNotThrow(() -> verify("linux", "/owned/" + UNIT + "/child", "invocation", true));
        assertThrows(SecurityException.class, () -> verify("linux", "/owned/another.service", "invocation", true));
    }

    @Test void nativeIdentityBoundsRejectUnsupportedOperatingSystems() {
        assertDoesNotThrow(() -> verify("darwin", "/darwin/coalition/18446744073709551615", BIRTH, true));
        assertThrows(SecurityException.class, () -> verify("unknown", "/owned/" + UNIT, "invocation", true));
    }

    @Test void coalitionDoesNotBypassAcceptedOsOriginalBirthOrClosureProof() {
        assertThrows(SecurityException.class, () -> verify("linux", "/darwin/coalition/68824", BIRTH, true));
        assertThrows(SecurityException.class, () -> verify("darwin", "/darwin/coalition/68824", "foreign-birth", true));
        assertThrows(SecurityException.class, () -> verify("darwin", "/darwin/coalition/68824", BIRTH, false));
        assertThrows(SecurityException.class, () -> verify("darwin", "/owned/" + UNIT, BIRTH, true));
        for (String invalid : List.of("/darwin/coalition/0", "/darwin/coalition/-1", "/darwin/coalition/x",
                "/darwin/coalition/01", "/darwin/coalition/18446744073709551616",
                "/darwin/coalition/68824/child", "/darwin/coalition/../68824", "/foreign/coalition/68824")) {
            assertThrows(SecurityException.class, () -> verify("darwin", invalid, BIRTH, true), invalid);
        }
    }
}
