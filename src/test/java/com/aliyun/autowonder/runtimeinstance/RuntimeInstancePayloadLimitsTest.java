package com.aliyun.autowonder.runtimeinstance;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.aliyun.autowonder.executor.*;
import com.aliyun.autowonder.websocket.PresenceManager;
import com.fasterxml.jackson.databind.ObjectMapper;

import org.junit.jupiter.api.*;

import java.util.*;

/**
 * Public control-service boundaries; non-ASCII payloads fit old code-unit limits but exceed bytes.
 */
class RuntimeInstancePayloadLimitsTest {
    private final RuntimeInstanceDao instances = mock(RuntimeInstanceDao.class);
    private final ExecutorDao bindings = mock(ExecutorDao.class);
    private final RuntimeReleaseController releases = mock(RuntimeReleaseController.class);
    private final RuntimeInstanceOperationDao operations = mock(RuntimeInstanceOperationDao.class);
    private final PresenceManager presence = mock(PresenceManager.class);
    private final com.aliyun.autowonder.security.crypto.SecretCrypto crypto =
            com.aliyun.autowonder.security.crypto.TestSecretCrypto.create();
    private RuntimeInstanceDO row;
    private RuntimeInstanceService service;
    private RuntimeInstanceService.InstanceRegistration registration;
    private RuntimeReleaseController.SignedManifest manifest;

    @BeforeEach
    void setup() {
        doAnswer(
                        a -> {
                            row = a.getArgument(0);
                            row.setId(1L);
                            return null;
                        })
                .when(instances)
                .insert(any());
        when(instances.findById(7L, 1L)).thenAnswer(a -> row);
        when(instances.lockById(7L, 1L)).thenAnswer(a -> row);
        when(instances.updateState(any(), anyLong(), anyLong())).thenReturn(1);
        when(instances.compareAndSetManagerEpoch(anyLong(), anyLong(), anyLong())).thenReturn(1);
        when(instances.compareAndSetActiveOperation(anyLong(), anyLong(), anyLong(), any(), any()))
                .thenReturn(1);
        doAnswer(
                        a -> {
                            ((RuntimeInstanceOperationDO) a.getArgument(0)).setId(2L);
                            return null;
                        })
                .when(operations)
                .insert(any());
        manifest =
                new RuntimeReleaseController.SignedManifest(
                        1,
                        "r2",
                        "linux",
                        "arm64",
                        "http://127.0.0.1/a",
                        "a".repeat(64),
                        "runtime",
                        1,
                        "test",
                        List.of(
                                new RuntimeReleaseController.ComponentDigest(
                                        "runtime", "b".repeat(64))),
                        "signature-fixture");
        when(releases.recommended("linux", "arm64")).thenReturn(manifest);
        when(releases.exact("r2", "a".repeat(64), "linux", "arm64")).thenReturn(manifest);
        service =
                new RuntimeInstanceService(
                        instances,
                        bindings,
                        new RuntimeCredentialService(),
                        crypto,
                        mock(TokenService.class),
                        new ManagedCompatibilityGate(true, () -> true, Set.of("v1")),
                        presence,
                        releases);
        registration =
                service.register(
                        new RuntimeInstanceService.RegistrationRequest("test-install", "test"),
                        new RuntimeInstanceService.AuthenticatedPrincipal(7, 7));
    }

    @Test
    void managerConnectionIsVisibleBeforeReadinessButStaleAdoptionIsNot() {
        var enrollment = service.exchange(service.authenticate(registration.registrationCredential()),
                "connect", "linux", "arm64");
        var auth = service.authenticate(enrollment.managerCredential());
        var fence = service.adoptManager(auth, 0);
        verify(presence).recordRuntimeManagerPresence(7, 1, fence.managerEpoch().value());
        assertNotNull(row.getLastSeen());
        assertEquals("CLOSED", row.getAdmissionState());
        clearInvocations(presence);
        when(instances.compareAndSetManagerEpoch(7L, 1L, 0L)).thenReturn(0);
        assertThrows(IllegalStateException.class, () -> service.adoptManager(auth, 0));
        verifyNoInteractions(presence);
    }

    @Test
    void nonAsciiManifestExceeding256KiBIsRejectedBeforePersistence() {
        var parts = new ArrayList<RuntimeReleaseController.ComponentDigest>();
        parts.add(new RuntimeReleaseController.ComponentDigest("runtime", "b".repeat(64)));
        for (int i = 0; i < 500; i++)
            parts.add(
                    new RuntimeReleaseController.ComponentDigest(
                            "中".repeat(300) + i, "b".repeat(64)));
        when(releases.recommended("linux", "arm64"))
                .thenReturn(
                        new RuntimeReleaseController.SignedManifest(
                                1,
                                "r2",
                                "linux",
                                "arm64",
                                "http://127.0.0.1/a",
                                "a".repeat(64),
                                "runtime",
                                1,
                                "test",
                                parts,
                                "signature-fixture"));
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        service.exchange(
                                service.authenticate(registration.registrationCredential()),
                                "exchange",
                                "linux",
                                "arm64"));
        verify(instances, never()).updateState(any(), anyLong(), anyLong());
    }

    @Test
    void nonAsciiPersistedCredentialStateExceeding8KiBIsRejected() throws Exception {
        var json = new ObjectMapper();
        var old = json.readValue(crypto.decrypt(row.getCredentialRef()), RuntimeInstanceService.Credentials.class);
        String oversized = json.writeValueAsString(
                        new RuntimeInstanceService.Credentials(
                                old.state(), null, "中".repeat(3000), 0, null, null, null, null));
        assertTrue(oversized.length() < 8192);
        assertTrue(oversized.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > 8192);
        row.setCredentialRef(crypto.encrypt(oversized));
        assertThrows(
                SecurityException.class,
                () -> service.authenticate(registration.registrationCredential()));
    }

    @Test
    void nonAsciiFrozenInventoryExceeding4MiBNeverAcquiresAnOperation() {
        var initial =
                service.exchange(
                        service.authenticate(registration.registrationCredential()),
                        "exchange",
                        "linux",
                        "arm64");
        var auth = service.authenticate(initial.managerCredential());
        service.adoptManager(auth, 0);
        var rows = new ArrayList<ExecutorDO>();
        for (int i = 0; i < 95; i++) {
            var binding = new ExecutorDO();
            binding.setId(10L + i);
            binding.setTenantId(7L);
            binding.setRuntimeInstanceId(1L);
            binding.setManagementMode("managed");
            binding.setAgentId(9L);
            binding.setConfigVersion(1);
            binding.setWorkerGeneration(1L);
            binding.setProviderId("qoder");
            binding.setDesiredState("RUNNING");
            binding.setLaunchConfig("{\"workspaceRoot\":\"" + "中".repeat(15000) + "\"}");
            rows.add(binding);
        }
        when(bindings.listManagedSnapshotByInstance(anyLong(), anyLong(), anyLong(), anyInt()))
                .thenReturn(rows);
        when(bindings.listManagedByInstance(anyLong(), anyLong(), anyLong(), anyInt()))
                .thenReturn(rows);
        var service =
                new RuntimeInstanceOperationService(instances, operations, this.service, releases);
        assertThrows(
                IllegalStateException.class,
                () ->
                        service.requestOperation(
                                auth,
                                new RuntimeInstanceOperationService.OperationRequest(
                                        "upgrade", "UPGRADE", "r2", "a".repeat(64)),
                                "linux",
                                "arm64"));
        verify(operations, never()).insert(any());
    }
}
