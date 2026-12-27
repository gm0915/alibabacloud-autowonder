package com.aliyun.autowonder.runtimeinstance;

import com.aliyun.autowonder.context.AutoWonderContext;
import com.aliyun.autowonder.access.*;
import org.springframework.aop.aspectj.annotation.AspectJProxyFactory;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.*;
import org.springframework.test.web.servlet.*;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import java.util.*;
import static org.mockito.Mockito.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** Real MVC JSON boundary consumed by the unchanged shared frontend apiClient. */
class RuntimeInstancePublicEnvelopeTest {
    final ObjectMapper json=new ObjectMapper();
    RuntimeInstanceService control;RuntimeInstanceOperationService operations;RuntimeManagementService management;MockMvc mvc;
    @BeforeEach void setup() {
        control=mock(RuntimeInstanceService.class);operations=mock(RuntimeInstanceOperationService.class);management=mock(RuntimeManagementService.class);
        var controller=new RuntimeInstanceController(control,operations);org.springframework.test.util.ReflectionTestUtils.setField(controller,"management",management);
        mvc=MockMvcBuilders.standaloneSetup(controller,new RuntimeControlController(control,operations)).build();
        AutoWonderContext.get().setCurrentWorkspaceId(7L);AutoWonderContext.get().setUserId(9L);
        var registration=new RuntimeInstanceService.InstanceRegistration(ManagedProtocol.Decimal.of(10),"installation","fixture-registration");
        when(control.register(any(),any())).thenReturn(registration);when(control.list(any(),anyLong())).thenReturn(List.of());
        when(management.onboarding(any(),any())).thenReturn(new RuntimeManagementService.OnboardingBundle(registration,"registration","install.json",Map.of("installationId","installation"),List.of("runtime","install"),null));
        when(management.createBinding(any(),eq(10L),eq(9L),any())).thenReturn(Map.of("executorId","20"));
        var op=new RuntimeInstanceOperationDO();op.setId(1L);op.setRuntimeInstanceId(10L);op.setOperationType("UPGRADE");op.setRequestId("request");op.setPhase("REQUESTED");op.setOpVersion(0L);op.setTargetRelease("r1");op.setTargetDigest("a".repeat(64));op.setFrozenInventory("{}");
        when(operations.requestByPrincipal(eq(10L),any(),any())).thenReturn(op);
    }
    @org.springframework.web.bind.annotation.RestControllerAdvice
    static class Denied {
        @org.springframework.web.bind.annotation.ExceptionHandler({WorkspaceAccessDeniedException.class,SecurityException.class})
        @org.springframework.web.bind.annotation.ResponseStatus(org.springframework.http.HttpStatus.FORBIDDEN)
        void denied() {}
    }
    MockMvc protectedMvc(RuntimeManagementService actualManagement) {
        var controller=new RuntimeInstanceController(control,operations);
        org.springframework.test.util.ReflectionTestUtils.setField(controller,"management",actualManagement);
        var factory=new AspectJProxyFactory(controller);factory.setProxyTargetClass(true);factory.addAspect(new WorkspaceAccessAspect());
        return MockMvcBuilders.standaloneSetup((Object)factory.getProxy()).setControllerAdvice(new Denied()).build();
    }
    @Test void ordinaryWorkspaceRolesCanSelectAndCreateButCannotManageOrReadPrivateDetail() throws Exception {
        var secured=protectedMvc(management);
        AutoWonderContext.get().setWorkspaceAccessLevel(WorkspaceAccessLevel.READ_ONLY);
        secured.perform(get("/api/runtime-instances")).andExpect(status().isOk()).andExpect(jsonPath("$.success").value(true));
        secured.perform(post("/api/runtime-instances/10/bindings").contentType("application/json").content("{}" )).andExpect(status().isForbidden());
        AutoWonderContext.get().setWorkspaceAccessLevel(WorkspaceAccessLevel.READ_WRITE);
        secured.perform(post("/api/runtime-instances/10/bindings").contentType("application/json").content("{\"requestId\":\"request\",\"agentId\":30}" )).andExpect(status().isOk());
        secured.perform(get("/api/runtime-instances/10")).andExpect(status().isForbidden());
        secured.perform(post("/api/runtime-instances/onboarding").contentType("application/json").content("{}" )).andExpect(status().isForbidden());
        verify(management,never()).detail(any(),anyLong(),anyLong(),anyLong());
        verify(management,never()).onboarding(any(),any());
    }
    @Test void nonAdminBindingCreationStillUsesActualCrossWorkspaceIsolationBeforeCreate() throws Exception {
        var instances=mock(RuntimeInstanceDao.class);var agents=mock(com.aliyun.autowonder.agent.AgentDao.class);
        var executorService=mock(com.aliyun.autowonder.executor.ExecutorService.class);
        var actual=new RuntimeManagementService(control,instances,mock(RuntimeInstanceOperationDao.class),mock(com.aliyun.autowonder.executor.ExecutorDao.class),
                mock(com.aliyun.autowonder.websocket.PresenceManager.class),agents,executorService,mock(ProviderBindingPolicy.class),mock(org.springframework.jdbc.core.JdbcTemplate.class));
        var foreign=new RuntimeInstanceDO();foreign.setWorkspaceAuthorization("8");when(instances.findById(7L,10L)).thenReturn(foreign);
        AutoWonderContext.get().setWorkspaceAccessLevel(WorkspaceAccessLevel.READ_WRITE);
        protectedMvc(actual).perform(post("/api/runtime-instances/10/bindings").contentType("application/json")
                .content("{\"requestId\":\"request\",\"agentId\":30,\"executor\":{\"name\":\"worker\"}}"))
                .andExpect(status().isForbidden());
        verifyNoInteractions(agents,executorService);verify(instances,never()).lockById(anyLong(),anyLong());
    }
    @AfterEach void cleanup(){AutoWonderContext.destroy();}
    @Test void noActiveManagerOperationHasExplicitNoContent() throws Exception {
        var manager=new RuntimeCredentialService.InstanceAuth(7,10,7,RuntimeCredentialService.Scope.MANAGER);
        when(operations.activeOperation(manager)).thenReturn(null);
        mvc.perform(get("/api/runtime-control/v1/operations/active")
                .requestAttr(RuntimeMachineAuthFilter.PRINCIPAL,manager))
                .andExpect(status().isNoContent()).andExpect(content().string(""));
        verify(operations).activeOperation(manager);
    }
    @Test void activeManagerOperationKeepsBareSnapshot() throws Exception {
        var manager=new RuntimeCredentialService.InstanceAuth(7,10,7,RuntimeCredentialService.Scope.MANAGER);
        var op=new RuntimeInstanceOperationDO();op.setId(1L);op.setRuntimeInstanceId(10L);
        op.setOperationType("UPGRADE");op.setRequestId("active-request");op.setPhase("REQUESTED");
        op.setOpVersion(1L);op.setTargetRelease("0.3.44");op.setTargetDigest("a".repeat(64));op.setFrozenInventory("{}");
        when(operations.activeOperation(manager)).thenReturn(op);
        mvc.perform(get("/api/runtime-control/v1/operations/active")
                .requestAttr(RuntimeMachineAuthFilter.PRINCIPAL,manager))
                .andExpect(status().isOk()).andExpect(jsonPath("$.success").doesNotExist())
                .andExpect(jsonPath("$.requestId").value("active-request"))
                .andExpect(jsonPath("$.operationType").value("UPGRADE"));
        verify(operations).activeOperation(manager);
    }
    @Test void onboardingUsesExistingSuccessDataContractInsteadOfBare200Bundle() throws Exception {
        mvc.perform(post("/api/runtime-instances/onboarding").contentType("application/json").content("{\"requestId\":\"request\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.success").value(true)).andExpect(jsonPath("$.data.registration.runtimeInstanceId").value("10"))
                .andExpect(jsonPath("$.data.request.installationId").value("installation"));
    }
    @Test void localBindingKindsDispatchOnlyToOriginalCreateBinding() throws Exception {
        for (String kind : List.of("QODER_CLI", "QODER_CN_CLI")) {
            mvc.perform(post("/api/runtime-instances/10/bindings").contentType("application/json")
                    .content("{\"requestId\":\"request\",\"agentId\":30,\"executor\":{\"name\":\"worker\",\"clientKind\":\""+kind+"\"}}"))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.data.executorId").value("20"));
        }
        verify(management,times(2)).createBinding(any(),eq(10L),eq(9L),any());
        verify(management,never()).createRuntimeBinding(any(),anyLong(),anyLong(),any());
    }
    @Test void canonicalCloudKindDispatchesOnlyToOrchestration() throws Exception {
        when(management.createRuntimeBinding(any(),eq(10L),eq(9L),any())).thenReturn(Map.of("executorId","21"));
        mvc.perform(post("/api/runtime-instances/10/bindings").contentType("application/json")
                .content("{\"requestId\":\"request\",\"agentId\":30,\"providerPat\":\"synthetic-secret\",\"executor\":{\"name\":\"worker\",\"clientKind\":\"QODER_CLOUD_AGENT\"}}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.executorId").value("21"));
        verify(management).createRuntimeBinding(any(),eq(10L),eq(9L),any());
        verify(management,never()).createBinding(any(),anyLong(),anyLong(),any());
    }
    @Test void environmentCatalogRouteUsesNoStoreEnvelope() throws Exception {
        mvc.perform(post("/api/runtime-instances/10/qca-environments").contentType("application/json")
                .content("{\"providerPat\":\"synthetic-env-pat\",\"providerRegion\":\"international\"}"))
                .andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.success").value(true)).andExpect(jsonPath("$.data.environments").isArray())
                .andExpect(content().string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("synthetic-env-pat"))));
    }
    @Test void localEnvironmentRefusedBeforeOriginalCreation() throws Exception {
        var controller = new RuntimeInstanceController(control, operations);
        org.springframework.test.util.ReflectionTestUtils.setField(controller, "management", management);
        var mapper = json.copy().disable(com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES);
        for (String selection : List.of("\"providerEnvironmentId\":\"env-live\"", "\"providerTunnelId\":\"tnl-intranet\"", "\"providerVaultIds\":[\"vault-bootstrap\"]")) {
            var request = mapper.readValue("{\"requestId\":\"stable\",\"agentId\":30,"+selection+",\"executor\":{\"name\":\"local\",\"clientKind\":\"QODER_CLI\"}}", RuntimeManagementService.CreateBinding.class);
            assertThrows(com.aliyun.autowonder.common.error.BizException.class, () -> controller.createBinding("10", request));
        }
        verifyNoInteractions(management);
    }
    @Test void localPatRefusedBeforeOriginalCreation() {
        var controller = new RuntimeInstanceController(control,operations);
        org.springframework.test.util.ReflectionTestUtils.setField(controller,"management",management);
        var executor = new com.aliyun.autowonder.executor.dto.CreateExecutorRequest();
        executor.setName("local"); executor.setClientKind("QODER_CLI");
        var error = assertThrows(com.aliyun.autowonder.common.error.BizException.class,
                () -> controller.createBinding("10",new RuntimeManagementService.CreateBinding("stable",30,executor,"synthetic-secret",null,null,null)));
        assertEquals("runtime.qca.config_invalid",error.getMessageKey()); assertNull(error.getCause());
        assertFalse(error.toString().contains("synthetic-secret"));
        verifyNoInteractions(management);
    }
    @Test void allAddedUserRoutesUseSameEnvelopeWhileMachineStatusRemainsBare() throws Exception {
        var requests=List.of(get("/api/runtime-instances"),get("/api/runtime-instances/installation-contract"),get("/api/runtime-instances/10"),
                post("/api/runtime-instances").contentType("application/json").content("{\"installationId\":\"installation\",\"displayName\":\"name\"}"),
                post("/api/runtime-instances/10/bindings").contentType("application/json").content("{\"requestId\":\"request\",\"agentId\":30,\"executor\":{\"name\":\"worker\"}}"),
                post("/api/runtime-instances/10/operations").contentType("application/json").content("{\"requestId\":\"request\",\"operationType\":\"UPGRADE\",\"targetRelease\":\"r1\",\"targetDigest\":\""+"a".repeat(64)+"\"}"));
        for(var request:requests) {
            var body=mvc.perform(request).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();var tree=json.readTree(body);
            assertTrue(tree.path("success").asBoolean(),request.toString());assertTrue(tree.has("data"));
        }
        when(control.status(any())).thenReturn(new RuntimeInstanceService.Status(new ManagedProtocol.InstanceRef("installation",ManagedProtocol.Decimal.of(10),ManagedProtocol.Decimal.of(7),ManagedProtocol.Decimal.of(7)),
                new RuntimeInstanceService.ObservedControlFence(ManagedProtocol.Decimal.of(1),ManagedProtocol.Decimal.of(2),ManagedProtocol.Decimal.of(3)),"CLOSED","DEGRADED"));
        var manager=new RuntimeCredentialService.InstanceAuth(7,10,7,RuntimeCredentialService.Scope.MANAGER);
        mvc.perform(get("/api/runtime-control/v1/status").requestAttr(RuntimeMachineAuthFilter.PRINCIPAL,manager)).andExpect(status().isOk())
                .andExpect(jsonPath("$.success").doesNotExist()).andExpect(jsonPath("$.controlFence.managerEpoch").value("1"));
    }
}
