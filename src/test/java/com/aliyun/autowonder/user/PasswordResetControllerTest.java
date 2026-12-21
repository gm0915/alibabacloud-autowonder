package com.aliyun.autowonder.user;

import com.aliyun.autowonder.common.result.Result;
import com.aliyun.autowonder.email.EmailCodeService;
import com.aliyun.autowonder.email.dto.SendEmailCodeResponse;
import com.aliyun.autowonder.user.dto.AdministratorContactVO;
import com.aliyun.autowonder.user.dto.PasswordResetAccountLookupRequest;
import com.aliyun.autowonder.user.dto.PasswordResetAccountLookupVO;
import com.aliyun.autowonder.user.dto.PasswordResetAdministratorContactsVO;
import com.aliyun.autowonder.user.dto.PasswordResetConfirmRequest;
import com.aliyun.autowonder.user.dto.PasswordResetConfirmResponse;
import com.aliyun.autowonder.user.dto.PasswordResetSendCodeRequest;
import com.aliyun.autowonder.user.dto.PasswordResetVerifyRequest;
import com.aliyun.autowonder.user.dto.PasswordResetVerifyResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.util.Date;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class PasswordResetControllerTest {

    private PasswordResetService service;
    private PasswordResetController controller;

    @BeforeEach
    void setUp() {
        service = mock(PasswordResetService.class);
        controller = new PasswordResetController(service);
    }

    private MockHttpServletRequest request(String path) {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", path);
        request.setRemoteAddr("10.0.0.9");
        return request;
    }

    @Test
    void administratorContactsReturnsTheServiceListWithoutCaching() {
        when(service.administratorContacts()).thenReturn(List.of(
                new AdministratorContactVO("Lin", "lin@example.com")));
        MockHttpServletResponse response = new MockHttpServletResponse();

        Result<PasswordResetAdministratorContactsVO> result = controller.administratorContacts(response);

        assertEquals("no-store", response.getHeader("Cache-Control"));
        assertEquals(1, result.getData().getAdministratorContacts().size());
        assertEquals("lin@example.com", result.getData().getAdministratorContacts().get(0).getEmail());
    }

    @Test
    void lookupIsAnonymousAndNeverCacheable() {
        PasswordResetAccountLookupRequest body = new PasswordResetAccountLookupRequest();
        body.setEmail("user@example.com");
        when(service.lookupAccount("user@example.com", "10.0.0.9"))
                .thenReturn(new PasswordResetService.LookupResult(true, "user", true));
        MockHttpServletResponse response = new MockHttpServletResponse();

        Result<PasswordResetAccountLookupVO> result = controller.lookupAccount(
                body, request("/api/auth/password-reset/account-lookup"), response);

        assertEquals("no-store", response.getHeader("Cache-Control"));
        assertEquals(true, result.getData().isFound());
        assertEquals("user", result.getData().getUsername());
        assertEquals(true, result.getData().isCanReset());
    }

    @Test
    void lookupToleratesAMissingBody() {
        when(service.lookupAccount(isNull(), eq("10.0.0.9")))
                .thenReturn(new PasswordResetService.LookupResult(false, null, false));

        Result<PasswordResetAccountLookupVO> result = controller.lookupAccount(
                null, request("/api/auth/password-reset/account-lookup"), new MockHttpServletResponse());

        assertEquals(false, result.getData().isFound());
        assertNull(result.getData().getUsername());
    }

    @Test
    void sendCodeReturnsTheChallengeWindows() {
        PasswordResetSendCodeRequest body = new PasswordResetSendCodeRequest();
        body.setEmail("user@example.com");
        Date now = new Date();
        when(service.sendCode("user@example.com", "10.0.0.9"))
                .thenReturn(new EmailCodeService.Challenge("challenge-1", now, now));

        Result<SendEmailCodeResponse> result = controller.sendCode(
                body, request("/api/auth/password-reset/codes"));

        assertEquals("challenge-1", result.getData().getChallengeId());
        assertEquals(now, result.getData().getResendAt());
    }

    @Test
    void sendCodeToleratesAMissingBody() {
        Date now = new Date();
        when(service.sendCode(isNull(), eq("10.0.0.9")))
                .thenReturn(new EmailCodeService.Challenge("challenge-2", now, now));

        Result<SendEmailCodeResponse> result = controller.sendCode(
                null, request("/api/auth/password-reset/codes"));

        assertEquals("challenge-2", result.getData().getChallengeId());
    }

    @Test
    void verifyReturnsTheResetProof() {
        PasswordResetVerifyRequest body = new PasswordResetVerifyRequest();
        body.setEmail("user@example.com");
        body.setChallengeId("challenge-1");
        body.setCode("123456");
        when(service.verifyCode("user@example.com", "challenge-1", "123456")).thenReturn("awevp_reset");

        Result<PasswordResetVerifyResponse> result = controller.verify(body);

        assertEquals("awevp_reset", result.getData().getResetProof());
    }

    @Test
    void verifyToleratesAMissingBody() {
        when(service.verifyCode(isNull(), isNull(), isNull())).thenReturn("awevp_reset");

        Result<PasswordResetVerifyResponse> result = controller.verify(null);

        assertEquals("awevp_reset", result.getData().getResetProof());
    }

    @Test
    void confirmReturnsTheUsernameForTheSuccessDialog() {
        PasswordResetConfirmRequest body = new PasswordResetConfirmRequest();
        body.setEmail("user@example.com");
        body.setResetProof("awevp_reset");
        body.setNewPassword("newpass1");
        when(service.confirmReset("user@example.com", "awevp_reset", "newpass1")).thenReturn("user");

        Result<PasswordResetConfirmResponse> result = controller.confirm(body);

        assertEquals("user", result.getData().getUsername());
        verify(service).confirmReset("user@example.com", "awevp_reset", "newpass1");
    }

    @Test
    void confirmToleratesAMissingBody() {
        when(service.confirmReset(isNull(), isNull(), isNull())).thenReturn("user");

        Result<PasswordResetConfirmResponse> result = controller.confirm(null);

        assertEquals("user", result.getData().getUsername());
    }
}