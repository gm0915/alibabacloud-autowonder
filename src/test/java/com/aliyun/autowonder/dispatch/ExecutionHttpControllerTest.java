package com.aliyun.autowonder.dispatch;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
class ExecutionHttpControllerTest {
    @Test void workerEndpointRequiresValidatedWorkerPrincipal() {
        var controller = new ExecutionHttpController(mock(ExecutionOwnershipService.class),mock(DispatchRecoveryService.class));
        assertThrows(SecurityException.class,()->controller.continuations(new MockHttpServletRequest(),new ExecutionHttpController.ContinuationRequest("capsule","0")));
        assertThrows(SecurityException.class, () -> controller.verify(new MockHttpServletRequest(),new ExecutionHttpController.GrantRequest(null)));
    }
}
