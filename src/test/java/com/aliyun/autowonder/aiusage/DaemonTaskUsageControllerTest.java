package com.aliyun.autowonder.aiusage;

import com.aliyun.autowonder.aiusage.dto.TaskUsageReportRequest;
import com.aliyun.autowonder.artifact.DaemonUploadAuthenticator;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.*;

class DaemonTaskUsageControllerTest {

    private DaemonUploadAuthenticator authenticator;
    private DispatchAiUsageService usageService;
    private DaemonTaskUsageController controller;

    @BeforeEach
    void setUp() {
        authenticator = mock(DaemonUploadAuthenticator.class);
        usageService = mock(DispatchAiUsageService.class);
        controller = new DaemonTaskUsageController(authenticator, usageService);
    }

    @Test
    void persistenceFailureCannotAcknowledgeLegacyOrManagedNativeUsage() throws Exception {
        var http = org.springframework.test.web.servlet.setup.MockMvcBuilders.standaloneSetup(controller)
                .setControllerAdvice(new com.aliyun.autowonder.common.web.GlobalExceptionHandler()).build();
        var worker = new com.aliyun.autowonder.dispatch.ExecutionWorkerAuthFilter.WorkerPrincipal(10L, 40L, 50L, 4L, "worker");
        var auth = mock(DaemonUploadAuthenticator.AuthResult.class);
        when(auth.isSuccess()).thenReturn(true);
        when(auth.getManagedPrincipal()).thenReturn(worker);
        when(authenticator.authenticate(99L, "managed")).thenReturn(auth);
        when(authenticator.authenticate(99L, "legacy"))
                .thenReturn(DaemonUploadAuthenticator.AuthResult.success(10L, 20L, 30L));
        when(usageService.recordManagedNativeTaskUsage(eq(worker), eq(99L), eq("origin"), anyList(), anyList()))
                .thenThrow(new org.springframework.transaction.TransactionSystemException("commit failed"));
        when(usageService.recordUsage(eq(10L), eq(99L), anyList()))
                .thenThrow(new org.springframework.dao.CannotAcquireLockException("write failed"));

        for (String path : List.of("/api/daemon/tasks/99/usage", "/api/daemon/dispatches/99/usage")) {
            for (String token : List.of("managed", "legacy")) {
                http.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post(path)
                                .header("Authorization", "Bearer " + token)
                                .contentType("application/json")
                                .content("""
                                        {"resultOriginCapsule":"origin","nativeUsageScopes":[{}],
                                         "usage":[{"provider":"qoder","model":"auto","credits":1}]}
                                        """))
                        .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().is5xxServerError());
            }
        }
    }

    @Test
    void acceptsBearerTokenAndRecordsUsage() {
        when(authenticator.authenticate(99L, "tok"))
                .thenReturn(DaemonUploadAuthenticator.AuthResult.success(10L, 20L, 30L));
        when(usageService.recordUsage(eq(10L), eq(99L), anyList())).thenReturn(1);
        MockHttpServletRequest httpRequest = new MockHttpServletRequest();
        httpRequest.addHeader("Authorization", "Bearer tok");
        TaskUsageReportRequest request = new TaskUsageReportRequest();
        TaskUsageReportRequest.TaskUsageEntry entry = new TaskUsageReportRequest.TaskUsageEntry();
        entry.setProvider("codex");
        entry.setModel("gpt-5");
        request.setUsage(List.of(entry));

        ResponseEntity<?> response = controller.reportUsage("99", null, null, request, httpRequest);

        assertEquals(200, response.getStatusCode().value());
        assertEquals(1, ((Map<?, ?>) response.getBody()).get("entries"));
        verify(usageService).recordUsage(10L, 99L, request.getUsage());
    }

    @Test
    void acceptsOpaqueTaskIdWithDispatchIdOverride() {
        when(authenticator.authenticate(99L, "tok"))
                .thenReturn(DaemonUploadAuthenticator.AuthResult.success(10L, 20L, 30L));
        TaskUsageReportRequest request = new TaskUsageReportRequest();
        TaskUsageReportRequest.TaskUsageEntry entry = new TaskUsageReportRequest.TaskUsageEntry();
        entry.setProvider("codex");
        entry.setModel("gpt-5");
        request.setUsage(List.of(entry));

        ResponseEntity<?> response = controller.reportUsage("task-x", "99", "tok", request, new MockHttpServletRequest());

        assertEquals(200, response.getStatusCode().value());
        verify(usageService).recordUsage(10L, 99L, request.getUsage());
    }

    @Test
    void legacyUsageReportRejectsMissingToken() {
        ResponseEntity<?> response = controller.reportUsage("99", null, null, new TaskUsageReportRequest(), new MockHttpServletRequest());

        assertEquals(401, response.getStatusCode().value());
        verifyNoInteractions(authenticator, usageService);
    }

    @Test
    void legacyUsageReportAcceptsEmptyBody() {
        when(authenticator.authenticate(99L, "tok"))
                .thenReturn(DaemonUploadAuthenticator.AuthResult.success(10L, 20L, 30L));

        ResponseEntity<?> response = controller.reportUsage("99", null, "tok", null, new MockHttpServletRequest());

        assertEquals(200, response.getStatusCode().value());
        verify(usageService).recordUsage(10L, 99L, null);
    }

    @Test
    void dispatchUsageReportFallsBackToBearerWhenQueryTokenIsBlank() {
        when(authenticator.authenticate(99L, "tok"))
                .thenReturn(DaemonUploadAuthenticator.AuthResult.success(10L, 20L, 30L));
        MockHttpServletRequest httpRequest = new MockHttpServletRequest();
        httpRequest.addHeader("Authorization", "Bearer tok");

        ResponseEntity<?> response = controller.reportDispatchUsage(99L, "  ", new TaskUsageReportRequest(), httpRequest);

        assertEquals(200, response.getStatusCode().value());
        verify(usageService).recordUsage(10L, 99L, null);
    }

    @Test
    void dispatchUsageReportRejectsBlankBearerToken() {
        MockHttpServletRequest httpRequest = new MockHttpServletRequest();
        httpRequest.addHeader("Authorization", "Bearer ");

        ResponseEntity<?> response = controller.reportDispatchUsage(99L, null, new TaskUsageReportRequest(), httpRequest);

        assertEquals(401, response.getStatusCode().value());
        verifyNoInteractions(authenticator, usageService);
    }

    @Test
    void rejectsInvalidTaskIdWithoutDispatchIdOverride() {
        ResponseEntity<?> response = controller.reportUsage("task-x", null, "tok", new TaskUsageReportRequest(), new MockHttpServletRequest());

        assertEquals(400, response.getStatusCode().value());
        verifyNoInteractions(authenticator, usageService);
    }

    @Test
    void dispatchUsageReportUsesQueryTokenAndBypassesBusinessMutationFence() {
        when(authenticator.authenticate(99L, "tok"))
                .thenReturn(DaemonUploadAuthenticator.AuthResult.success(10L, 20L, 30L));
        when(usageService.recordUsage(eq(10L), eq(99L), anyList())).thenReturn(2);
        TaskUsageReportRequest request = new TaskUsageReportRequest();
        request.setUsage(List.of(entry("qoder", "auto")));

        ResponseEntity<?> response = controller.reportDispatchUsage(99L, "tok", request, new MockHttpServletRequest());

        assertEquals(200, response.getStatusCode().value());
        assertEquals(2, ((Map<?, ?>) response.getBody()).get("entries"));
        verify(usageService).recordUsage(10L, 99L, request.getUsage());
        // Cancelled executions keep their collected credits reportable: the usage
        // route must not consult the business-artifact mutation fence.
        verify(authenticator, never()).isMutationFenced(anyLong());
    }

    @Test
    void dispatchUsageReportAcceptsEmptyBody() {
        when(authenticator.authenticate(99L, "tok"))
                .thenReturn(DaemonUploadAuthenticator.AuthResult.success(10L, 20L, 30L));

        ResponseEntity<?> response = controller.reportDispatchUsage(99L, "tok", null, new MockHttpServletRequest());

        assertEquals(200, response.getStatusCode().value());
        assertEquals(0, ((Map<?, ?>) response.getBody()).get("entries"));
        verify(usageService).recordUsage(10L, 99L, null);
    }

    @Test
    void dispatchUsageReportRejectsMissingToken() {
        ResponseEntity<?> response = controller.reportDispatchUsage(99L, null, new TaskUsageReportRequest(), new MockHttpServletRequest());

        assertEquals(401, response.getStatusCode().value());
        verifyNoInteractions(authenticator, usageService);
    }

    @Test
    void dispatchUsageReportRejectsForeignExecutorToken() {
        when(authenticator.authenticate(99L, "foreign")).thenReturn(DaemonUploadAuthenticator.AuthResult.fail());

        ResponseEntity<?> response = controller.reportDispatchUsage(99L, "foreign", new TaskUsageReportRequest(), new MockHttpServletRequest());

        assertEquals(401, response.getStatusCode().value());
        verifyNoInteractions(usageService);
    }

    @Test
    void dispatchUsageReportRejectsOversizedPayload() {
        when(authenticator.authenticate(99L, "tok"))
                .thenReturn(DaemonUploadAuthenticator.AuthResult.success(10L, 20L, 30L));
        TaskUsageReportRequest request = new TaskUsageReportRequest();
        request.setUsage(new java.util.ArrayList<>(
                java.util.Collections.nCopies(DaemonTaskUsageController.MAX_USAGE_ENTRIES + 1, entry("qoder", "auto"))));

        ResponseEntity<?> response = controller.reportDispatchUsage(99L, "tok", request, new MockHttpServletRequest());

        assertEquals(400, response.getStatusCode().value());
        verifyNoInteractions(usageService);
    }

    @Test
    void legacyUsageReportRejectsOversizedPayload() {
        when(authenticator.authenticate(99L, "tok"))
                .thenReturn(DaemonUploadAuthenticator.AuthResult.success(10L, 20L, 30L));
        TaskUsageReportRequest request = new TaskUsageReportRequest();
        request.setUsage(new java.util.ArrayList<>(
                java.util.Collections.nCopies(DaemonTaskUsageController.MAX_USAGE_ENTRIES + 1, entry("qoder", "auto"))));

        ResponseEntity<?> response = controller.reportUsage("99", null, "tok", request, new MockHttpServletRequest());

        assertEquals(400, response.getStatusCode().value());
        verifyNoInteractions(usageService);
    }

    @Test
    void bothUsageRoutesRequireManagedOriginAndReturnRecordedCount() {
        var worker = new com.aliyun.autowonder.dispatch.ExecutionWorkerAuthFilter.WorkerPrincipal(
                10L, 40L, 50L, 3L, "encrypted-worker");
        var auth = mock(DaemonUploadAuthenticator.AuthResult.class);
        when(auth.isSuccess()).thenReturn(true);
        when(auth.getManagedPrincipal()).thenReturn(worker);
        when(authenticator.authenticate(99L, "tok")).thenReturn(auth);
        var request = new TaskUsageReportRequest();
        request.setResultOriginCapsule("original-origin");
        request.setUsage(List.of(entry("qoder", "auto")));
        when(usageService.recordManagedTaskUsage(worker, 99L, "original-origin", request.getUsage()))
                .thenReturn(1);

        assertEquals(1, ((Map<?, ?>) controller.reportUsage("task-opaque", "99", "tok", request,
                new MockHttpServletRequest()).getBody()).get("entries"));
        assertEquals(1, ((Map<?, ?>) controller.reportDispatchUsage(99L, "tok", request,
                new MockHttpServletRequest()).getBody()).get("entries"));
        verify(usageService, times(2)).recordManagedTaskUsage(worker, 99L, "original-origin", request.getUsage());
        verify(usageService, never()).recordUsage(anyLong(), anyLong(), any());

        when(usageService.recordManagedTaskUsage(worker, 99L, null, request.getUsage()))
                .thenThrow(new SecurityException("managed origin required"));
        request.setResultOriginCapsule(null);
        assertEquals(403, controller.reportDispatchUsage(99L, "tok", request,
                new MockHttpServletRequest()).getStatusCodeValue());
        assertEquals(403, controller.reportUsage("99", null, "tok", request,
                new MockHttpServletRequest()).getStatusCodeValue());
        verify(usageService, never()).recordUsage(anyLong(), anyLong(), any());
    }

    @Test
    void bothManagedNativeRoutesPassFrozenScopesAndDoNotFallBackOnRejection() {
        var worker = new com.aliyun.autowonder.dispatch.ExecutionWorkerAuthFilter.WorkerPrincipal(10L, 40L, 50L, 4L, "worker");
        var auth = mock(DaemonUploadAuthenticator.AuthResult.class);
        when(auth.isSuccess()).thenReturn(true); when(auth.getManagedPrincipal()).thenReturn(worker);
        when(authenticator.authenticate(99L, "tok")).thenReturn(auth);
        var request = new TaskUsageReportRequest(); request.setResultOriginCapsule("original");
        request.setUsage(List.of(entry("qoder", "actual-model")));
        request.setNativeUsageScopes(List.of(new com.aliyun.autowonder.runtimeinstance.RuntimeWorkerLifecycleService.PendingNativeUsage(
                "a".repeat(64), "b".repeat(64), "original-call", "original-session", "c".repeat(64))));
        when(usageService.recordManagedNativeTaskUsage(worker, 99L, "original", request.getNativeUsageScopes(), request.getUsage())).thenReturn(1);
        assertEquals(1, ((Map<?,?>)controller.reportDispatchUsage(99L, "tok", request, new MockHttpServletRequest()).getBody()).get("entries"));
        assertEquals(1, ((Map<?,?>)controller.reportUsage("99", null, "tok", request, new MockHttpServletRequest()).getBody()).get("entries"));
        when(usageService.recordManagedNativeTaskUsage(worker, 99L, "original", request.getNativeUsageScopes(), request.getUsage()))
                .thenThrow(new SecurityException("scope mismatch"));
        assertEquals(403, controller.reportDispatchUsage(99L, "tok", request, new MockHttpServletRequest()).getStatusCodeValue());
        verify(usageService, never()).recordManagedTaskUsage(any(), anyLong(), any(), any());
        verify(usageService, never()).recordUsage(anyLong(), anyLong(), any());
    }

    @Test
    void daemonUsageRoutesPassUserFilterButStillRequireExecutorAuthentication() throws Exception {
        var filter = new com.aliyun.autowonder.auth.filter.AuthFilter(
                mock(com.aliyun.autowonder.auth.jwt.JwtService.class),
                mock(com.aliyun.autowonder.auth.session.SessionService.class),
                mock(com.aliyun.autowonder.workspace.WorkspaceMemberDao.class),
                mock(com.aliyun.autowonder.workspace.WorkspaceDao.class),
                mock(com.aliyun.autowonder.user.UserDao.class));
        var http = org.springframework.test.web.servlet.setup.MockMvcBuilders.standaloneSetup(controller)
                .addFilters(filter).build();
        when(authenticator.authenticate(99L, "tok"))
                .thenReturn(DaemonUploadAuthenticator.AuthResult.success(10L, 20L, 30L));
        when(authenticator.authenticate(99L, "foreign")).thenReturn(DaemonUploadAuthenticator.AuthResult.fail());
        for (String path : List.of("/api/daemon/tasks/99/usage", "/api/daemon/dispatches/99/usage")) {
            http.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post(path)
                            .header("Authorization", "Bearer tok"))
                    .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk());
            http.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post(path)
                            .param("token", "foreign"))
                    .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isUnauthorized());
            http.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post(path))
                    .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isUnauthorized());
        }
        verify(usageService, times(2)).recordUsage(10L, 99L, null);
        verifyNoMoreInteractions(usageService);
    }

    private TaskUsageReportRequest.TaskUsageEntry entry(String provider, String model) {
        TaskUsageReportRequest.TaskUsageEntry entry = new TaskUsageReportRequest.TaskUsageEntry();
        entry.setProvider(provider);
        entry.setModel(model);
        return entry;
    }
}
