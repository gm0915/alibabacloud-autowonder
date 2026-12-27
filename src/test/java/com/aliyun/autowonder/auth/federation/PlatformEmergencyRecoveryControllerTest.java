package com.aliyun.autowonder.auth.federation;

import com.aliyun.autowonder.auth.federation.dto.EmergencyRecoveryRequest;
import com.aliyun.autowonder.auth.federation.dto.PlatformAuthConfigVO;
import com.aliyun.autowonder.common.result.Result;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

import static org.junit.jupiter.api.Assertions.assertSame;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class PlatformEmergencyRecoveryControllerTest {

    private final PlatformEmergencyRecoveryService recoveryService =
            mock(PlatformEmergencyRecoveryService.class);
    private final PlatformEmergencyRecoveryController controller =
            new PlatformEmergencyRecoveryController(recoveryService);

    @Test
    void forwardsCredentialsAndClientIpToTheRecoveryService() {
        EmergencyRecoveryRequest request = new EmergencyRecoveryRequest();
        request.setUsername("admin");
        request.setPassword("secret");
        MockHttpServletRequest httpRequest = new MockHttpServletRequest();
        httpRequest.setRemoteAddr("10.1.2.3");
        PlatformAuthConfigVO recovered = new PlatformAuthConfigVO();
        recovered.setAllowPasswordLogin(true);
        when(recoveryService.recoverPasswordLogin("admin", "secret", "10.1.2.3")).thenReturn(recovered);

        Result<PlatformAuthConfigVO> result = controller.recoverLoginPolicy(request, httpRequest);

        assertSame(recovered, result.getData());
        verify(recoveryService).recoverPasswordLogin("admin", "secret", "10.1.2.3");
    }

    @Test
    void missingBodyStillDelegatesWithNullCredentials() {
        controller.recoverLoginPolicy(null, new MockHttpServletRequest());

        verify(recoveryService).recoverPasswordLogin(null, null, "127.0.0.1");
    }
}