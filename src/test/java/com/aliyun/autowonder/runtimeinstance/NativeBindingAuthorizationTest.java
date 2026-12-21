package com.aliyun.autowonder.runtimeinstance;

import com.aliyun.autowonder.executor.*;
import com.aliyun.autowonder.websocket.PresenceManager;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.*;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** Real controller/service; authenticated Manager principal fixture, no provider identity synthesis. */
class NativeBindingAuthorizationTest {
    final ObjectMapper json=new ObjectMapper();
    ExecutorDao bindings; RuntimeInstanceService service; ExecutorDO binding; RuntimeInstanceDO instance;
    ProviderBindingPolicy.ProviderConfig identity; MockMvc mvc;
    final RuntimeCredentialService.InstanceAuth manager=new RuntimeCredentialService.InstanceAuth(7,10,7,RuntimeCredentialService.Scope.MANAGER);
    @BeforeEach void setup() throws Exception {
        var instances=mock(RuntimeInstanceDao.class);bindings=mock(ExecutorDao.class);var tokens=mock(TokenService.class);
        instance=new RuntimeInstanceDO();instance.setId(10L);instance.setTenantId(7L);instance.setWorkspaceAuthorization("7");
        when(instances.findById(7L,10L)).thenReturn(instance);
        identity=json.treeToValue(json.readTree(getClass().getResourceAsStream("/native-transport/v1.json")).path("claims").path("nativeLifetimeRef").path("provider"),ProviderBindingPolicy.ProviderConfig.class);
        binding=new ExecutorDO();binding.setId(20L);binding.setTenantId(7L);binding.setRuntimeInstanceId(10L);binding.setManagementMode("managed");binding.setWorkerGeneration(3L);binding.setIsDeleted(0);binding.setDesiredState("READY");binding.setProviderId(identity.providerId());binding.setProviderIdentity(json.writeValueAsString(identity));binding.setTokenRef("encrypted-worker-fixture");
        when(bindings.findManagedById(7L,20L)).thenAnswer(a->binding);when(tokens.resolve("encrypted-worker-fixture")).thenReturn("worker-fixture");
        service=new RuntimeInstanceService(instances,bindings,new RuntimeCredentialService(),com.aliyun.autowonder.security.crypto.TestSecretCrypto.create(),tokens,new ManagedCompatibilityGate(true,()->true,Set.of("v1")),mock(PresenceManager.class),mock(RuntimeReleaseController.class));
        service.setNativeProviderBindings(new ProviderBindingPolicy(bindings,instances,new ManagedCompatibilityGate(true,()->true,Set.of("v1")),mock(org.springframework.jdbc.core.JdbcTemplate.class),tokens));
        service.setConcurrencyPolicy(new com.aliyun.autowonder.executor.ExecutorConcurrencyPolicy());
        mvc=MockMvcBuilders.standaloneSetup(new RuntimeControlController(service,mock(RuntimeInstanceOperationService.class))).setControllerAdvice(new RuntimeControlExceptionHandler()).build();
    }
    @Test void oldThreeFieldWireIsExactAndOnlyOptInReturnsAuthenticatedIdentity() throws Exception {
        var original=mvc.perform(get("/api/runtime-control/v1/bindings/20/authorization").requestAttr(RuntimeMachineAuthFilter.PRINCIPAL,manager)).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertEquals(Set.of("executorId","workerGeneration","credential"),json.convertValue(json.readTree(original),Map.class).keySet());
        var upgraded=mvc.perform(get("/api/runtime-control/v1/bindings/20/authorization").param("nativeTransportProtocol","v1").requestAttr(RuntimeMachineAuthFilter.PRINCIPAL,manager))
                .andExpect(status().isOk()).andExpect(header().string("Cache-Control","no-store")).andReturn().getResponse().getContentAsString();
        var upgradedJson=json.readTree(upgraded);
        assertEquals(Set.of("executorId","workerGeneration","credential","providerIdentity"),json.convertValue(upgradedJson,Map.class).keySet());
        assertEquals(json.valueToTree(identity),upgradedJson.get("providerIdentity"));
        assertEquals(json.readTree(original).get("executorId"),upgradedJson.get("executorId"));
        assertEquals(json.readTree(original).get("workerGeneration"),upgradedJson.get("workerGeneration"));
        assertEquals(json.readTree(original).get("credential"),upgradedJson.get("credential"));
    }
    @Test void noNewContinuationKeepsItsFrozenIdentityAndOldWireEvenWithoutHistoricalP5() throws Exception {
        binding.setDesiredState("NO_NEW_ASSIGNMENTS");
        var result=service.nativeBindingAuthorization(manager,20);
        assertEquals(identity,result.providerIdentity());assertEquals(3,result.workerGeneration().value());
        assertFalse(result.toString().contains("worker-fixture"));
        binding.setProviderIdentity(null);
        assertThrows(SecurityException.class,()->service.nativeBindingAuthorization(manager,20));
        var old=service.bindingAuthorization(manager,20);
        assertEquals(Set.of("executorId","workerGeneration","credential"),json.convertValue(old,Map.class).keySet());
        assertEquals("worker-fixture",old.credential());
    }
    @Test void optInRejectsMissingMalformedMismatchedUnverifiedAndForeignBindingFacts() throws Exception {
        for(String value:new String[]{"{malformed","null",json.writeValueAsString(new ProviderBindingPolicy.ProviderConfig("qodercn",identity.accountScopeRef(),identity.environmentRef(),"v1"))}) {
            binding.setProviderIdentity(value);assertThrows(SecurityException.class,()->service.nativeBindingAuthorization(manager,20));
        }
        binding.setProviderIdentity(json.writeValueAsString(identity));
        binding.setRuntimeInstanceId(11L);assertThrows(SecurityException.class,()->service.nativeBindingAuthorization(manager,20));binding.setRuntimeInstanceId(10L);
        binding.setWorkerGeneration(0L);assertThrows(SecurityException.class,()->service.nativeBindingAuthorization(manager,20));binding.setWorkerGeneration(3L);
        binding.setTenantId(8L);assertThrows(SecurityException.class,()->service.nativeBindingAuthorization(manager,20));binding.setTenantId(7L);
        binding.setId(21L);assertThrows(SecurityException.class,()->service.nativeBindingAuthorization(manager,20));binding.setId(20L);
        binding.setIsDeleted(1);assertThrows(SecurityException.class,()->service.nativeBindingAuthorization(manager,20));binding.setIsDeleted(0);
        binding.setDesiredState("STOPPED");assertThrows(SecurityException.class,()->service.nativeBindingAuthorization(manager,20));binding.setDesiredState("READY");
        instance.setWorkspaceAuthorization("8");assertThrows(SecurityException.class,()->service.nativeBindingAuthorization(manager,20));instance.setWorkspaceAuthorization("7");
        var policy=mock(ProviderBindingPolicy.class);service.setNativeProviderBindings(policy);
        assertThrows(SecurityException.class,()->service.nativeBindingAuthorization(manager,20));
    }
    @Test void exactConfigOptInHashesProtectedActualPayloadAndRejectsStaleReference() throws Exception {
        binding.setConfigVersion(4);binding.setLaunchConfig("{\"memoryMode\":\"none\",\"maxConcurrentDispatches\":3,\"runtimeStorageHandoff\":{\"credential\":\"PRIVATE\"}}");
        var response=mvc.perform(get("/api/runtime-control/v1/bindings/20/authorization").param("nativeTransportProtocol","v1").param("configRef","binding:20:4").requestAttr(RuntimeMachineAuthFilter.PRINCIPAL,manager)).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        var value=json.readTree(response);assertEquals("4",value.path("configVersion").asText());
        var payload=value.path("configJson").asText();assertEquals(ManagedBindingConfiguration.sha256(payload),value.path("configSha256").asText());
        assertEquals("none",json.readTree(payload).path("memoryMode").asText());assertEquals(3,json.readTree(payload).path("maxConcurrentDispatches").asInt());assertFalse(payload.contains("PRIVATE"));assertFalse(payload.contains("runtimeStorageHandoff"));
        assertThrows(IllegalStateException.class,()->service.nativeBindingAuthorization(manager,20,"binding:20:3"));
    }
    @Test void stoppedActorRestartOnlyExposesExactCurrentOptInConfiguration() throws Exception {
        binding.setDesiredState("STOPPED");binding.setConfigVersion(4);binding.setLaunchConfig("{\"memoryMode\":\"none\",\"workspaceRoot\":\"/owned/root\"}");instance.setManagerEpoch(1L);instance.setCommitRevision(2L);instance.setActiveOperationId(9L);
        var config=ManagedBindingConfiguration.of(binding);
        var source=new ManagedProtocol.WorkerSnapshot(ManagedProtocol.Decimal.of(20),ManagedProtocol.Decimal.of(3),"unit","birth","/owned/root",ManagedProtocol.Decimal.of(1),"STOPPED",List.of(),List.of(),"install");
        ManagedWorkerObservation.roots(instance,List.of(new RuntimeReadinessVerifier.AppliedWorker(source,config.configVersion(),config.configRef(),config.configSha256())));
        var operations=mock(RuntimeInstanceOperationDao.class);org.springframework.test.util.ReflectionTestUtils.setField(service,"workerOperations",operations);
        var op=new RuntimeInstanceOperationDO();op.setId(9L);op.setTenantId(7L);op.setRuntimeInstanceId(10L);op.setOperationType("RESTART");op.setPhase("STAGING");
        var restartScope=new RuntimeWorkerLifecycleService.Scope(ManagedProtocol.Decimal.of(20),ManagedProtocol.Decimal.of(3),ManagedProtocol.Decimal.of(4),"STOPPED","NO_NEW_ASSIGNMENTS","WHEN_IDLE");
        String frozen=frozenRestart(restartScope,binding.getLaunchConfig());op.setFrozenInventory(frozen);
        when(operations.findById(7L,10L,9L)).thenReturn(op);
        String route="/api/runtime-control/v1/bindings/20/authorization";
        var good=mvc.perform(get(route).param("nativeTransportProtocol","v1").param("configRef",config.configRef()).requestAttr(RuntimeMachineAuthFilter.PRINCIPAL,manager)).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertEquals("3",json.readTree(good).path("workerGeneration").asText());assertEquals(config.configJson(),json.readTree(good).path("configJson").asText());
        assertFalse(good.contains("executionGrant"));assertFalse(good.contains("nativePermit"));
        mvc.perform(get(route).param("nativeTransportProtocol","v1").requestAttr(RuntimeMachineAuthFilter.PRINCIPAL,manager)).andExpect(status().isForbidden());
        mvc.perform(get(route).param("nativeTransportProtocol","v1").param("configRef","binding:20:3").requestAttr(RuntimeMachineAuthFilter.PRINCIPAL,manager)).andExpect(status().isForbidden());
        for(String kind:List.of("RECOVER","UPGRADE")) {op.setOperationType(kind);assertThrows(SecurityException.class,()->service.nativeBindingAuthorization(manager,20,config.configRef()));}op.setOperationType("RESTART");
        for(String phase:List.of("COMMITTED","FAILED","ROLLED_BACK")) {op.setPhase(phase);assertThrows(SecurityException.class,()->service.nativeBindingAuthorization(manager,20,config.configRef()));}op.setPhase("STAGING");
        instance.setActiveOperationId(null);assertThrows(SecurityException.class,()->service.nativeBindingAuthorization(manager,20,config.configRef()));instance.setActiveOperationId(9L);
        for(var scope:List.of(new RuntimeWorkerLifecycleService.Scope(ManagedProtocol.Decimal.of(21),ManagedProtocol.Decimal.of(3),ManagedProtocol.Decimal.of(4),"STOPPED","RUNNING",""),new RuntimeWorkerLifecycleService.Scope(ManagedProtocol.Decimal.of(20),ManagedProtocol.Decimal.of(2),ManagedProtocol.Decimal.of(4),"STOPPED","RUNNING",""),new RuntimeWorkerLifecycleService.Scope(ManagedProtocol.Decimal.of(20),ManagedProtocol.Decimal.of(3),ManagedProtocol.Decimal.of(3),"STOPPED","RUNNING",""),new RuntimeWorkerLifecycleService.Scope(ManagedProtocol.Decimal.of(20),ManagedProtocol.Decimal.of(3),ManagedProtocol.Decimal.of(4),"RUNNING","RUNNING",""))) {
            op.setFrozenInventory(frozenRestart(scope,binding.getLaunchConfig()));assertThrows(SecurityException.class,()->service.nativeBindingAuthorization(manager,20,config.configRef()));
        }op.setFrozenInventory(frozen);
        op.setRuntimeInstanceId(11L);assertThrows(SecurityException.class,()->service.nativeBindingAuthorization(manager,20,config.configRef()));op.setRuntimeInstanceId(10L);
        String observed=instance.getCapabilities();instance.setCapabilities(null);assertThrows(SecurityException.class,()->service.nativeBindingAuthorization(manager,20,config.configRef()));instance.setCapabilities(observed);
        binding.setLaunchConfig("{\"workspaceRoot\":\"/other/root\"}");assertThrows(SecurityException.class,()->service.nativeBindingAuthorization(manager,20,config.configRef()));
        // Moving the directory before freezing actor intent remains supported; the observed source stays /owned/root.
        binding.setLaunchConfig("{\"memoryMode\":\"none\",\"workspaceRoot\":\"/other/root\"}");
        op.setFrozenInventory(frozenRestart(restartScope,binding.getLaunchConfig()));
        assertEquals(ManagedBindingConfiguration.of(binding).configJson(),service.nativeBindingAuthorization(manager,20,config.configRef()).configJson());
        String relocated=op.getFrozenInventory();
        for(String field:List.of("executorId","workerGeneration","configVersion")) {
            var wrong=json.readTree(relocated);((com.fasterxml.jackson.databind.node.ObjectNode)wrong.path("deployments").get(0)).put(field,"99");
            op.setFrozenInventory(json.writeValueAsString(wrong));assertThrows(SecurityException.class,()->service.nativeBindingAuthorization(manager,20,config.configRef()),field);
        }
        for(String invalid:List.of("{\"deployments\":[]}","{}","{\"deployments\":[{},{}]}")) {
            var wrong=json.readTree(relocated);((com.fasterxml.jackson.databind.node.ObjectNode)wrong).remove("deployments");
            ((com.fasterxml.jackson.databind.node.ObjectNode)wrong).setAll((com.fasterxml.jackson.databind.node.ObjectNode)json.readTree(invalid));
            op.setFrozenInventory(json.writeValueAsString(wrong));assertThrows(SecurityException.class,()->service.nativeBindingAuthorization(manager,20,config.configRef()));
        }
        op.setFrozenInventory(relocated);
        binding.setLaunchConfig("{\"memoryMode\":\"platform\",\"workspaceRoot\":\"/other/root\"}");
        assertThrows(SecurityException.class,()->service.nativeBindingAuthorization(manager,20,config.configRef()));
    }
    private String frozenRestart(RuntimeWorkerLifecycleService.Scope scope,String launchConfig) throws Exception {
        return json.writeValueAsString(Map.of("workerTransition",scope,"deployments",List.of(Map.of(
                "executorId","20","workerGeneration","3","configVersion","4","launchConfig",launchConfig))));
    }
    @Test void controllerOptInHasExactNegotiationAndMachineErrorStatus() throws Exception {
        String route="/api/runtime-control/v1/bindings/20/authorization";
        mvc.perform(get(route).param("nativeTransportProtocol","v2").requestAttr(RuntimeMachineAuthFilter.PRINCIPAL,manager)).andExpect(status().isBadRequest());
        mvc.perform(get(route).param("nativeTransportProtocol","v1","v2").requestAttr(RuntimeMachineAuthFilter.PRINCIPAL,manager)).andExpect(status().isBadRequest());
        binding.setProviderIdentity(null);
        mvc.perform(get(route).param("nativeTransportProtocol","v1").requestAttr(RuntimeMachineAuthFilter.PRINCIPAL,manager)).andExpect(status().isForbidden());
        mvc.perform(get(route).param("nativeTransportProtocol","v1").requestAttr(RuntimeMachineAuthFilter.PRINCIPAL,new RuntimeCredentialService.InstanceAuth(7,10,7,RuntimeCredentialService.Scope.BOOTSTRAP))).andExpect(status().isForbidden());
    }

}
