package com.aliyun.autowonder.agent;

import com.aliyun.autowonder.conversation.*;
import com.aliyun.autowonder.dispatch.ExecutorSelector;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static com.aliyun.autowonder.agent.PlatformIntelligenceService.Availability.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class PlatformIntelligenceServiceTest {
    AgentDao agents = mock(AgentDao.class);
    AgentVersionDao versions = mock(AgentVersionDao.class);
    ExecutorSelector executors = mock(ExecutorSelector.class);
    AgentConversationService conversations = mock(AgentConversationService.class);
    AgentConversationDao conversationDao = mock(AgentConversationDao.class);
    AgentConversationTurnDao turns = mock(AgentConversationTurnDao.class);
    PlatformIntelligenceService service = new PlatformIntelligenceService(
            agents, versions, executors, conversations, conversationDao, turns);
    UUID requestId = UUID.randomUUID();
    AgentDO agent;
    AgentVersionDO version;

    @BeforeEach
    void configured() {
        agent = new AgentDO();
        agent.setId(3L);
        agent.setTenantId(1L);
        agent.setKind("PLATFORM");
        agent.setStatus("ONLINE");
        agent.setOnlineVersionId(5L);
        version = new AgentVersionDO();
        version.setId(5L);
        version.setAgentId(3L);
        version.setTenantId(1L);
        version.setRoleName("Chief of Staff");
        when(agents.findPlatformAgent(1L)).thenReturn(agent);
        when(versions.findById(5L)).thenReturn(version);
    }

    @Test
    void distinguishesConfigurationAndRuntimeAvailability() {
        assertEquals(RUNTIME_UNAVAILABLE, service.getStatus(1L).status());
        when(executors.hasAvailableExecutor(3L)).thenReturn(true);
        assertTrue(service.getStatus(1L).isAvailable());
        agent.setStatus("OFFLINE");
        assertEquals(AGENT_OFFLINE, service.getStatus(1L).status());
        agent.setStatus("ONLINE");
        agent.setOnlineVersionId(null);
        assertEquals(VERSION_UNAVAILABLE, service.getStatus(1L).status());
        when(agents.findPlatformAgent(1L)).thenReturn(null);
        assertEquals(NOT_CONFIGURED, service.getStatus(1L).status());
    }

    @Test
    void rejectsWrongWorkspaceOrVersionIdentity() {
        agent.setTenantId(2L);
        assertEquals(NOT_CONFIGURED, service.getStatus(1L).status());
        agent.setTenantId(1L);
        version.setTenantId(2L);
        assertEquals(VERSION_UNAVAILABLE, service.getStatus(1L).status());
        version.setTenantId(1L);
        version.setAgentId(99L);
        assertEquals(VERSION_UNAVAILABLE, service.getStatus(1L).status());
        version.setAgentId(3L);
        agent.setKind("WORKER");
        assertEquals(NOT_CONFIGURED, service.getStatus(1L).status());
        agent.setKind("PLATFORM");
        agent.setIsDeleted(1);
        assertEquals(NOT_CONFIGURED, service.getStatus(1L).status());
        agent.setIsDeleted(0);
        verifyNoInteractions(executors);
    }

    @Test
    void offlineInvocationDoesNotCreateConversation() {
        var error = assertThrows(PlatformIntelligenceService.UnavailableException.class,
                () -> service.invoke(1L, requestId, "Summarize"));
        assertEquals(RUNTIME_UNAVAILABLE, error.getCapabilityStatus().status());
        assertInstanceOf(IllegalStateException.class, error);
        assertEquals("Platform intelligence unavailable: " + error.getCapabilityStatus().status(), error.getMessage());
        assertNull(error.getCause());
        verifyNoInteractions(conversations);
    }

    @Test
    void submitsAnIsolatedInternalConversationAndReturnsHandle() {
        when(executors.hasAvailableExecutor(3L)).thenReturn(true);
        doAnswer(inv -> { persist("PROCESSING", null); return null; }).when(conversations)
                .submitTurn(1L, 3L, "PLATFORM_INTERNAL", requestId.toString(), "Summarize", externalId());
        var result = service.invoke(1L, requestId, "Summarize");
        assertEquals(requestId, result.requestId());
        assertEquals(77L, result.conversationId());
        assertFalse(result.isTerminal());
        verify(conversations).submitTurn(1L, 3L, "PLATFORM_INTERNAL", requestId.toString(),
                "Summarize", externalId());
    }

    @Test
    void retriesReadPersistedResultEvenWhenRuntimeIsOffline() {
        persist("SUCCESS", "Summary");
        var result = service.invoke(1L, requestId, "Summarize");
        assertTrue(result.isTerminal());
        assertEquals("Summary", result.content());
        verifyNoInteractions(conversations, agents, executors);
        assertThrows(IllegalArgumentException.class, () -> service.invoke(1L, requestId, "Different"));
    }

    @Test
    void readsFailureAndCancellationWithoutRuntime() {
        for (String status : List.of("FAILED", "CANCELED")) {
            persist(status, "Partial output");
            var result = service.getResult(1L, requestId);
            assertTrue(result.isTerminal());
            assertEquals(status, result.status());
            assertEquals("reason", result.error());
        }
        verifyNoInteractions(executors);
    }

    @Test
    void resultIsWorkspaceAndChannelScoped() {
        persist("SUCCESS", "Summary");
        assertNull(service.getResult(2L, requestId));
        AgentConversationDO other = new AgentConversationDO();
        other.setChannel("DINGTALK");
        when(conversationDao.findById(1L, 77L)).thenReturn(other);
        assertThrows(IllegalArgumentException.class, () -> service.getResult(1L, requestId));
    }

    @Test
    void validatesInputBeforeDispatch() {
        assertThrows(IllegalArgumentException.class, () -> service.getStatus(null));
        assertThrows(IllegalArgumentException.class, () -> service.invoke(1L, null, "hello"));
        assertThrows(IllegalArgumentException.class, () -> service.invoke(1L, requestId, "  "));
        verifyNoInteractions(conversations);
    }

    @Test
    void cancelReusesTheExistingConversationAndTurnWithoutWaiting() {
        persist("PROCESSING", null);

        service.cancel(1L, requestId);

        verify(conversations).requestTurnCancel(1L, 77L, 88L);
    }

    @Test
    void cancelIsSkippedForUnknownOrTerminalRequests() {
        service.cancel(1L, requestId);
        verifyNoInteractions(conversations);

        persist("SUCCESS", "done");
        service.cancel(1L, requestId);
        persist("CANCELED", null);
        service.cancel(1L, requestId);

        verifyNoInteractions(conversations);
    }

    @Test
    void statusCoversUnavailableVersionAndExecutorBranches() {
        when(executors.hasAvailableExecutor(3L)).thenReturn(false);
        when(versions.findById(5L)).thenReturn(null);
        assertEquals(VERSION_UNAVAILABLE, service.getStatus(1L).status());

        AgentVersionDO wrongAgent = versionFixture(5L, 1L, 99L, "Chief of Staff");
        when(versions.findById(5L)).thenReturn(wrongAgent);
        assertEquals(VERSION_UNAVAILABLE, service.getStatus(1L).status());

        AgentVersionDO blankIdentity = versionFixture(5L, 1L, 3L, "");
        when(versions.findById(5L)).thenReturn(blankIdentity);
        assertEquals(VERSION_UNAVAILABLE, service.getStatus(1L).status());

        AgentVersionDO otherTenant = versionFixture(5L, 2L, 3L, "Chief of Staff");
        when(versions.findById(5L)).thenReturn(otherTenant);
        assertEquals(VERSION_UNAVAILABLE, service.getStatus(1L).status());

        when(versions.findById(5L)).thenReturn(version);
        when(executors.hasAvailableExecutor(3L)).thenReturn(false);
        assertEquals(RUNTIME_UNAVAILABLE, service.getStatus(1L).status());
        when(executors.hasAvailableExecutor(3L)).thenReturn(true);
        assertEquals(AVAILABLE, service.getStatus(1L).status());
    }

    @Test
    void invokeForWorkerCoversWorkerFallbackAndSubmissionBranches() {
        UUID rid = UUID.randomUUID();
        when(agents.findPlatformAgent(1L)).thenReturn(null);
        assertThrows(PlatformIntelligenceService.UnavailableException.class,
                () -> service.invokeForWorker(1L, rid, "prompt", null));

        when(agents.findById(99L)).thenReturn(null);
        assertThrows(PlatformIntelligenceService.UnavailableException.class,
                () -> service.invokeForWorker(1L, rid, "prompt", 99L));

        AgentDO foreignWorker = workerFixture(20L, 2L, "ONLINE", 201L, 0);
        when(agents.findById(20L)).thenReturn(foreignWorker);
        assertThrows(PlatformIntelligenceService.UnavailableException.class,
                () -> service.invokeForWorker(1L, rid, "prompt", 20L));

        AgentDO deletedWorker = workerFixture(22L, 1L, "ONLINE", 221L, 1);
        when(agents.findById(22L)).thenReturn(deletedWorker);
        assertThrows(PlatformIntelligenceService.UnavailableException.class,
                () -> service.invokeForWorker(1L, rid, "prompt", 22L));

        AgentDO worker = workerFixture(21L, 1L, "ONLINE", 211L, 0);
        when(agents.findById(21L)).thenReturn(worker);
        when(versions.findById(211L)).thenReturn(versionFixture(211L, 1L, 21L, "Worker"));
        when(executors.hasAvailableExecutor(21L)).thenReturn(true);

        when(agents.findPlatformAgent(1L)).thenReturn(agent);
        when(versions.findById(5L)).thenReturn(version);
        when(executors.hasAvailableExecutor(3L)).thenReturn(true);
        service.invokeForWorker(1L, rid, "prompt", 21L);
        verify(conversations).submitTurn(eq(1L), eq(21L), anyString(), eq(rid.toString()), eq("prompt"), anyString());

        // Worker online but executor unavailable falls back to the platform agent.
        when(executors.hasAvailableExecutor(21L)).thenReturn(false);
        service.invokeForWorker(1L, rid, "prompt", 21L);
        verify(conversations).submitTurn(eq(1L), eq(3L), anyString(), eq(rid.toString()), eq("prompt"), anyString());

        // Worker runtime offline also falls back to the platform agent.
        AgentDO offlineWorker = workerFixture(23L, 1L, "OFFLINE", 231L, 0);
        when(agents.findById(23L)).thenReturn(offlineWorker);
        when(versions.findById(231L)).thenReturn(versionFixture(231L, 1L, 23L, "Worker"));
        service.invokeForWorker(1L, rid, "prompt", 23L);
        verify(conversations, times(2)).submitTurn(eq(1L), eq(3L), anyString(), eq(rid.toString()), eq("prompt"), anyString());

        assertThrows(com.aliyun.autowonder.common.error.KeyedIllegalArgumentException.class,
                () -> service.invokeForWorker(1L, rid, " ", null));
    }

    private String externalId() { return "platform-internal:" + requestId; }

    private void persist(String status, String reply) {
        AgentConversationDO conversation = new AgentConversationDO();
        conversation.setId(77L);
        conversation.setChannel("PLATFORM_INTERNAL");
        conversation.setChannelConversationId(requestId.toString());
        when(conversationDao.findById(1L, 77L)).thenReturn(conversation);
        AgentConversationTurnDO inbound = new AgentConversationTurnDO();
        inbound.setId(88L);
        inbound.setConversationId(77L);
        inbound.setDirection("IN");
        inbound.setContent("Summarize");
        inbound.setStatus(status);
        when(turns.findByExternalMsgId(1L, externalId())).thenReturn(inbound);
        AgentConversationTurnDO outbound = new AgentConversationTurnDO();
        outbound.setId(89L);
        outbound.setDirection("OUT");
        outbound.setStatus(status);
        outbound.setContent(reply);
        outbound.setError("reason");
        when(turns.listTurnsByConversation(1L, 77L)).thenReturn(
                reply == null ? List.of(inbound) : List.of(inbound, outbound));
    }

    private static AgentDO workerFixture(long id, long tenantId, String status, Long versionId, int isDeleted) {
        AgentDO worker = new AgentDO();
        worker.setId(id);
        worker.setTenantId(tenantId);
        worker.setName("Worker");
        worker.setKind("WORKER");
        worker.setStatus(status);
        worker.setOnlineVersionId(versionId);
        worker.setIsDeleted(isDeleted);
        return worker;
    }

    private static AgentVersionDO versionFixture(long id, long tenantId, long agentId, String roleName) {
        AgentVersionDO workerVersion = new AgentVersionDO();
        workerVersion.setId(id);
        workerVersion.setTenantId(tenantId);
        workerVersion.setAgentId(agentId);
        workerVersion.setRoleName(roleName);
        return workerVersion;
    }

    @Test void localizesInputReasonsWhileRetainingIllegalArgumentContractAndRawResults() {
        assertPlatformBoundary(assertThrows(IllegalArgumentException.class, () -> service.getStatus(null)), "workspaceId 必须为正数");
        assertPlatformBoundary(assertThrows(IllegalArgumentException.class, () -> service.invoke(1L, null, "hello")), "requestId 不能为空");
        assertPlatformBoundary(assertThrows(IllegalArgumentException.class, () -> service.invoke(1L, requestId, "  ")), "prompt 不能为空白");
        persist("SUCCESS", "<b>{0}'AI");
        assertPlatformBoundary(assertThrows(IllegalArgumentException.class, () -> service.invoke(1L, requestId, "Different")), "requestId 已用于不同的 prompt");
        assertEquals("<b>{0}'AI", service.getResult(1L, requestId).content());
        AgentConversationDO other = new AgentConversationDO(); other.setChannel("DINGTALK");
        when(conversationDao.findById(1L, 77L)).thenReturn(other);
        assertPlatformBoundary(assertThrows(IllegalArgumentException.class, () -> service.getResult(1L, requestId)), "请求不属于平台智能服务");
        verifyNoInteractions(conversations);
    }
    private static void assertPlatformBoundary(IllegalArgumentException error, String chinese) {
        var handler = new com.aliyun.autowonder.common.web.GlobalExceptionHandler();
        String diagnostic = error.getMessage();
        try {
            org.springframework.context.i18n.LocaleContextHolder.setLocale(java.util.Locale.CHINA);
            assertEquals(chinese, handler.handleIllegalArg(error).getMessage());
            org.springframework.context.i18n.LocaleContextHolder.setLocale(java.util.Locale.US);
            assertEquals(diagnostic, handler.handleIllegalArg(error).getMessage());
            assertEquals("10001", handler.handleIllegalArg(error).getCode());
            assertEquals(diagnostic, error.getMessage()); assertNull(error.getCause());
        } finally { org.springframework.context.i18n.LocaleContextHolder.resetLocaleContext(); }
    }

}
