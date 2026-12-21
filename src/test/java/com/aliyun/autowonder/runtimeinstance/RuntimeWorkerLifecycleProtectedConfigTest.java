package com.aliyun.autowonder.runtimeinstance;

import com.aliyun.autowonder.executor.ExecutorDO;
import com.aliyun.autowonder.executor.ExecutorDao;
import com.aliyun.autowonder.executor.ExecutorRegistry;
import com.aliyun.autowonder.websocket.PresenceManager;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Restart intent and replacement validation must carry the frozen protected configuration. */
class RuntimeWorkerLifecycleProtectedConfigTest {
    private static final String DIGEST = "a".repeat(64);
    private static final ObjectMapper JSON = new ObjectMapper();
    private final RuntimeInstanceDao instances = mock(RuntimeInstanceDao.class);
    private final ExecutorDao bindings = mock(ExecutorDao.class);
    private final RuntimeInstanceOperationDao operations = mock(RuntimeInstanceOperationDao.class);
    private final RuntimeInstanceService control = mock(RuntimeInstanceService.class);
    private final RuntimeReleaseController releases = mock(RuntimeReleaseController.class);
    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final ExecutorRegistry registry = mock(ExecutorRegistry.class);
    private final PresenceManager presence = mock(PresenceManager.class);
    private final RuntimeWorkerLifecycleService service = new RuntimeWorkerLifecycleService(
            instances, bindings, operations, control, releases, jdbc, registry, presence);
    private final RuntimeCredentialService.InstanceAuth auth = new RuntimeCredentialService.InstanceAuth(
            7, 10, 7, RuntimeCredentialService.Scope.MANAGER);

    private RuntimeInstanceDO instance() {
        var row = new RuntimeInstanceDO();
        row.setId(10L);
        row.setTenantId(7L);
        row.setInstallationId("install");
        row.setWorkspaceAuthorization("7");
        row.setManagerEpoch(1L);
        row.setDesiredRevision(4L);
        row.setCommitRevision(2L);
        row.setObservedRelease("0.4.6");
        return row;
    }

    private ExecutorDO binding(String launchConfig) throws Exception {
        var binding = new ExecutorDO();
        binding.setId(20L);
        binding.setTenantId(7L);
        binding.setRuntimeInstanceId(10L);
        binding.setAgentId(8L);
        binding.setManagementMode("managed");
        binding.setProviderId("qoder");
        binding.setDesiredState("READY");
        binding.setWorkerGeneration(4L);
        binding.setConfigVersion(3);
        binding.setIsDeleted(0);
        binding.setLaunchConfig(launchConfig);
        var identity = new ProviderBindingPolicy.ProviderConfig("qoder", "installation:install",
                new ManagedProtocol.EnvironmentRef("local", "install", List.of("task", "conversation")), "v1");
        binding.setProviderIdentity(JSON.writeValueAsString(identity));
        return binding;
    }

    private RuntimeInstanceOperationDO committed() throws Exception {
        var committed = new RuntimeInstanceOperationDO();
        committed.setId(100L);
        committed.setRequestId("original-install");
        committed.setPhase("COMMITTED");
        committed.setTargetRelease("r1");
        committed.setTargetDigest(DIGEST);
        committed.setReceipt(JSON.writeValueAsString(Map.of("receipt",
                Map.of("actualBootRecord", Map.of("revision", "2", "active", DIGEST)))));
        var manifest = new LinkedHashMap<String, Object>();
        manifest.put("schema", 1);
        manifest.put("releaseKey", "r1");
        manifest.put("os", "linux");
        manifest.put("arch", "arm64");
        manifest.put("artifactURL", "https://invalid.example/a");
        manifest.put("digest", DIGEST);
        manifest.put("entrypoint", "runtime");
        manifest.put("bootstrapABI", 1);
        manifest.put("keyId", "fixture");
        manifest.put("components", List.of());
        manifest.put("signature", "sig");
        committed.setFrozenInventory(JSON.writeValueAsString(Map.of("manifest", manifest)));
        return committed;
    }

    private RuntimeInstanceOperationDO prepareRequest(ExecutorDO binding) throws Exception {
        when(control.require(auth, true)).thenReturn(instance());
        when(operations.findLatestCommittedUpgrade(7L, 10L)).thenReturn(committed());
        var signed = new RuntimeReleaseController.SignedManifest(1, "r1", "linux", "arm64",
                "https://invalid.example/a", DIGEST, "runtime", 1, "fixture", List.of(), "sig");
        when(releases.validateRepairManifest(any(), eq("r1"), eq(DIGEST), eq("linux"), eq("arm64")))
                .thenReturn(signed);
        when(jdbc.queryForList(anyString(), eq(7L), eq(10L), eq(20L)))
                .thenReturn(List.of(Map.<String, Object>of("id", 20)));
        when(bindings.findManagedById(7L, 20L)).thenReturn(binding);
        when(instances.compareAndSetActiveOperation(7L, 10L, 1L, null, null)).thenReturn(1);
        return service.request(auth, new RuntimeInstanceOperationService.OperationRequest("req-1", "RECOVER",
                "r1", DIGEST, 1L, ManagedProtocol.Decimal.of(20), ManagedProtocol.Decimal.of(4),
                ManagedProtocol.Decimal.of(3), "WHEN_IDLE"), false);
    }

    @Test
    void requestFreezesTheAnnotatedProtectedConfigIntoTheIntent() throws Exception {
        String launch = "{\"memoryMode\":\"platform\",\"maxConcurrentDispatches\":9999,"
                + "\"managedConcurrencyCeiling\":10,\"model\":\"auto\"}";
        var target = binding(launch);

        var op = prepareRequest(target);

        var frozen = JSON.readTree(op.getFrozenInventory());
        var deployment = frozen.path("deployments").get(0);
        assertTrue(deployment.path("launchConfig").asText().contains("\"managedConcurrencyCeiling\":10"));
        assertEquals("RUNNING", deployment.path("desiredState").asText());
        assertEquals("binding:20:3", frozen.path("bindings").get(0).path("configRef").asText());
        assertEquals(10, JSON.readTree(ManagedBindingConfiguration.of(target).configJson())
                .path("maxConcurrentDispatches").asInt());
        verify(operations).insert(op);
        verify(control).save(org.mockito.ArgumentMatchers.any());
    }

    @Test
    void requestRejectsAnUnavailableProtectedConfigurationBeforeCreatingIntent() throws Exception {
        IllegalStateException error = assertThrows(IllegalStateException.class, () -> prepareRequest(binding("[]")));

        assertTrue(error.getMessage().contains("binding configuration unavailable"), error.getMessage());
        verify(operations, never()).insert(any());
        verify(instances, never()).compareAndSetActiveOperation(any(), any(), anyLong(), any(), any());
    }

    private static RuntimeReadinessVerifier.AppliedWorker observed(String configRef, String configSha256) {
        return new RuntimeReadinessVerifier.AppliedWorker(null, ManagedProtocol.Decimal.of(3), configRef, configSha256);
    }

    @Test
    void replacementRequiresTheExactProtectedConfigurationOfTheExpectedVersion() throws Exception {
        var target = binding("{\"memoryMode\":\"platform\",\"maxConcurrentDispatches\":9999,"
                + "\"managedConcurrencyCeiling\":10}");
        var applied = ManagedBindingConfiguration.of(target);
        var observed = observed(applied.configRef(), applied.configSha256());
        assertDoesNotThrow(() -> RuntimeWorkerLifecycleService.requireReplacementConfiguration(target,
                ManagedProtocol.Decimal.of(3), observed));

        // A changed frozen ceiling changes the protected sha, so the same version cannot silently move.
        var widened = binding("{\"memoryMode\":\"platform\",\"maxConcurrentDispatches\":9999,"
                + "\"managedConcurrencyCeiling\":9999}");
        var changed = assertThrows(IllegalStateException.class,
                () -> RuntimeWorkerLifecycleService.requireReplacementConfiguration(widened,
                        ManagedProtocol.Decimal.of(3), observed));
        assertEquals("replacement configuration changed", changed.getMessage());

        assertThrows(IllegalStateException.class, () -> RuntimeWorkerLifecycleService.requireReplacementConfiguration(
                target, ManagedProtocol.Decimal.of(2), observed));
        assertThrows(IllegalStateException.class, () -> RuntimeWorkerLifecycleService.requireReplacementConfiguration(
                target, ManagedProtocol.Decimal.of(3),
                new RuntimeReadinessVerifier.AppliedWorker(null, ManagedProtocol.Decimal.of(4),
                        applied.configRef(), applied.configSha256())));
        assertThrows(IllegalStateException.class, () -> RuntimeWorkerLifecycleService.requireReplacementConfiguration(
                target, ManagedProtocol.Decimal.of(3), observed("binding:20:4", applied.configSha256())));
        assertThrows(IllegalStateException.class, () -> RuntimeWorkerLifecycleService.requireReplacementConfiguration(
                target, ManagedProtocol.Decimal.of(3), observed(applied.configRef(), "0".repeat(64))));
    }
}
