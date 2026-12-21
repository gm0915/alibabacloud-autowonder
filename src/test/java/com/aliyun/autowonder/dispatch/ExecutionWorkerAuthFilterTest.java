package com.aliyun.autowonder.dispatch;

import com.aliyun.autowonder.executor.*;
import com.aliyun.autowonder.runtimeinstance.ManagedCompatibilityGate;
import com.aliyun.autowonder.workspace.WorkspaceDao;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.*;
import java.util.Set;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ExecutionWorkerAuthFilterTest {
    @Test void retiredQcaCredentialReachesOnlyContinuationReadback() throws Exception {
        var dao=mock(ExecutorDao.class); var tokens=mock(TokenService.class); var spaces=mock(WorkspaceDao.class);
        var row=new ExecutorDO(); row.setId(20L); row.setTenantId(7L); row.setManagementMode("managed");
        row.setProviderId("qca"); row.setIsDeleted(1); row.setWorkerGeneration(3L); row.setRuntimeInstanceId(10L); row.setTokenRef("encrypted-worker");
        when(dao.findDeletedQcaForCancellation(20L)).thenReturn(row);
        when(tokens.validate("encrypted-worker","worker-secret")).thenReturn(true); when(spaces.countUsable(7L)).thenReturn(1L);
        var filter=new ExecutionWorkerAuthFilter(dao,tokens,spaces,new ManagedCompatibilityGate(true,()->true,Set.of("v1")));
        for(String route:new String[]{"/continuations","/claim","/renew","/verify","/transfer","/recovery/prepare","/native-transport/admit","/native-transport/renew"}) {
            var req=new MockHttpServletRequest("POST",ExecutionWorkerAuthFilter.ROOT+route);
            req.addHeader("Authorization","Bearer worker-secret"); req.addHeader("X-Executor-Id","20");
            var response=new MockHttpServletResponse();
            filter.doFilter(req,response,(r,s)->{
                assertEquals("/continuations",route);
                assertEquals(new ExecutionWorkerAuthFilter.WorkerPrincipal(7,20,10,3,"encrypted-worker"),r.getAttribute(ExecutionWorkerAuthFilter.PRINCIPAL));
            });
            assertEquals(route.equals("/continuations")?200:401,response.getStatus());
        }
        verify(dao,times(1)).findDeletedQcaForCancellation(20L);
        when(tokens.validate("encrypted-worker","worker-secret")).thenReturn(false);
        var req=new MockHttpServletRequest("POST",ExecutionWorkerAuthFilter.ROOT+"/continuations");
        req.addHeader("Authorization","Bearer worker-secret"); req.addHeader("X-Executor-Id","20");
        var response=new MockHttpServletResponse();
        filter.doFilter(req,response,(r,s)->fail("invalid retired credential")); assertEquals(401,response.getStatus());
    }

    @Test void exactWorkerRouteAuthenticatesWorkerOnlyAndRejectsUnknownRoutes() throws Exception {
        var dao = mock(ExecutorDao.class); var tokens = mock(TokenService.class); var spaces = mock(WorkspaceDao.class);
        var row = new ExecutorDO(); row.setId(20L); row.setTenantId(7L); row.setAgentId(9L);
        row.setManagementMode("managed"); row.setWorkerGeneration(3L); row.setRuntimeInstanceId(10L); row.setTokenRef("encrypted-worker");
        when(dao.findById(20L)).thenReturn(row); when(tokens.validate("encrypted-worker", "worker-secret")).thenReturn(true);
        when(spaces.countUsable(7L)).thenReturn(1L);
        var filter = new ExecutionWorkerAuthFilter(dao, tokens, spaces, new ManagedCompatibilityGate(true, () -> true, Set.of("v1")));
        var req = new MockHttpServletRequest("POST", "/api/runtime-execution/v1/verify");
        req.addHeader("Authorization", "Bearer worker-secret"); req.addHeader("X-Executor-Id", "20");
        var response = new MockHttpServletResponse();
        filter.doFilter(req, response, (r, s) -> assertNotNull(r.getAttribute(ExecutionWorkerAuthFilter.PRINCIPAL)));
        assertEquals(200, response.getStatus());
        var oversized=new MockHttpServletRequest("POST","/api/runtime-execution/v1/verify");
        oversized.addHeader("Authorization","Bearer worker-secret"); oversized.addHeader("X-Executor-Id","20");
        oversized.setContent(new byte[16385]); var tooLarge=new MockHttpServletResponse();
        filter.doFilter(oversized,tooLarge,(r,s)->fail("oversized body")); assertEquals(413,tooLarge.getStatus());
        for (String bad : new String[]{"manager-secret", "user-jwt", "bootstrap-secret"}) {
            req = new MockHttpServletRequest("POST", "/api/runtime-execution/v1/verify");
            req.addHeader("Authorization", "Bearer " + bad); req.addHeader("X-Executor-Id", "20");
            response = new MockHttpServletResponse();
            filter.doFilter(req, response, (r, s) -> fail("must reject foreign credential"));
            assertEquals(401, response.getStatus());
        }
        req = new MockHttpServletRequest("POST", "/api/runtime-execution/v1/arbitrary");
        response = new MockHttpServletResponse(); filter.doFilter(req, response, (r,s) -> fail("unknown route"));
        assertEquals(404, response.getStatus());
    }

    @Test void continuationReadbackUsesExistingWorkerAuthenticationAndExactRoute() throws Exception {
        var dao=mock(ExecutorDao.class); var tokens=mock(TokenService.class); var spaces=mock(WorkspaceDao.class);
        var row=new ExecutorDO(); row.setId(20L); row.setTenantId(7L); row.setAgentId(9L);
        row.setManagementMode("managed"); row.setWorkerGeneration(3L); row.setRuntimeInstanceId(10L); row.setTokenRef("encrypted-worker");
        when(dao.findById(20L)).thenReturn(row); when(tokens.validate("encrypted-worker","worker-secret")).thenReturn(true);
        when(spaces.countUsable(7L)).thenReturn(1L);
        var filter=new ExecutionWorkerAuthFilter(dao,tokens,spaces,new ManagedCompatibilityGate(true,()->true,Set.of("v1")));
        var ownership=mock(ExecutionOwnershipService.class);
        var controller=new ExecutionHttpController(ownership,mock(DispatchRecoveryService.class));
        var page=new com.aliyun.autowonder.memory.store.ManagedMemoryContinuationService.ContinuationPage(java.util.List.of(),"0",false);
        when(ownership.continuations(any(),eq("original"),eq("0"),isNull(),isNull())).thenReturn(page);
        var request=new MockHttpServletRequest("POST","/api/runtime-execution/v1/continuations");
        request.addHeader("Authorization","Bearer worker-secret"); request.addHeader("X-Executor-Id","20");
        var response=new MockHttpServletResponse();
        filter.doFilter(request,response,(r,out)->{
            var principal=(ExecutionWorkerAuthFilter.WorkerPrincipal)r.getAttribute(ExecutionWorkerAuthFilter.PRINCIPAL);
            assertEquals(7L,principal.tenantId()); assertEquals(20L,principal.executorId()); assertEquals(3L,principal.generation());
            assertSame(page,controller.continuations((javax.servlet.http.HttpServletRequest)r,new ExecutionHttpController.ContinuationRequest("original","0")).getBody());
        });
        assertEquals(200,response.getStatus(),"registered continuation controller must be reachable through Worker filter");
        verify(ownership).continuations(any(),eq("original"),eq("0"),isNull(),isNull());
        for(String credential:new String[]{"", "Bearer manager-secret", "Bearer user-jwt"}) {
            var rejected=new MockHttpServletRequest("POST","/api/runtime-execution/v1/continuations");
            if(!credential.isEmpty()) rejected.addHeader("Authorization",credential);
            rejected.addHeader("X-Executor-Id","20");var denied=new MockHttpServletResponse();
            filter.doFilter(rejected,denied,(r,out)->fail("foreign credential reached continuation controller"));assertEquals(401,denied.getStatus());
        }
        var foreign=new MockHttpServletRequest("POST","/api/runtime-execution/v1/continuations");
        foreign.addHeader("Authorization","Bearer worker-secret");foreign.addHeader("X-Executor-Id","21");
        var denied=new MockHttpServletResponse();filter.doFilter(foreign,denied,(r,out)->fail("foreign executor reached controller"));assertEquals(401,denied.getStatus());
        when(spaces.countUsable(7L)).thenReturn(0L);
        var unavailable=new MockHttpServletRequest("POST",ExecutionWorkerAuthFilter.ROOT+"/continuations");
        unavailable.addHeader("Authorization","Bearer worker-secret");unavailable.addHeader("X-Executor-Id","20");
        var forbidden=new MockHttpServletResponse();filter.doFilter(unavailable,forbidden,(r,out)->fail("unusable workspace reached controller"));assertEquals(403,forbidden.getStatus());
        for(String route:new String[]{"/continuations/extra","/arbitrary"}) {
            var unknown=new MockHttpServletRequest("POST",ExecutionWorkerAuthFilter.ROOT+route);var missing=new MockHttpServletResponse();
            filter.doFilter(unknown,missing,(r,out)->fail("route prefix was widened"));assertEquals(404,missing.getStatus());
        }
        var wrongMethod=new MockHttpServletRequest("GET",ExecutionWorkerAuthFilter.ROOT+"/continuations");var missing=new MockHttpServletResponse();
        filter.doFilter(wrongMethod,missing,(r,out)->fail("wrong method admitted"));assertEquals(404,missing.getStatus());
    }
}
