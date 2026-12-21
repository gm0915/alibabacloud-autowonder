package com.aliyun.autowonder.dispatch;
import com.aliyun.autowonder.runtimeinstance.*;
import com.aliyun.autowonder.workspace.WorkspaceDao;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
class ExecutionControlRouteTest {
    @Test void onlyExactManagerPostCanSubmitPreparationOrStopProof() throws Exception {
        var service=mock(RuntimeInstanceService.class); var spaces=mock(WorkspaceDao.class);
        when(spaces.countUsable(7L)).thenReturn(1L);
        when(service.authenticate("manager")).thenReturn(new RuntimeCredentialService.InstanceAuth(7,10,7,RuntimeCredentialService.Scope.MANAGER));
        when(service.authenticate("bootstrap")).thenReturn(new RuntimeCredentialService.InstanceAuth(7,10,7,RuntimeCredentialService.Scope.BOOTSTRAP));
        var filter=new RuntimeMachineAuthFilter(service,spaces);
        for(String path:new String[]{"/admissions/prepared","/executions/stop-receipts"}) {
            var request=new MockHttpServletRequest("POST",RuntimeMachineAuthFilter.ROOT+path);
            request.addHeader("Authorization","Bearer manager");
            var response=new MockHttpServletResponse(); var called=new java.util.concurrent.atomic.AtomicBoolean();
            filter.doFilter(request,response,(r,s)->called.set(true));
            assertEquals(200,response.getStatus()); assertTrue(called.get());
            request=new MockHttpServletRequest("POST",RuntimeMachineAuthFilter.ROOT+path);
            request.addHeader("Authorization","Bearer bootstrap"); response=new MockHttpServletResponse();
            filter.doFilter(request,response,(r,s)->fail("bootstrap cannot attest")); assertEquals(403,response.getStatus());
        }
    }
}
