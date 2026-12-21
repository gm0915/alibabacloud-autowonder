package com.aliyun.autowonder.user;

import com.aliyun.autowonder.auth.federation.PlatformAuthConfigService;
import com.aliyun.autowonder.common.crypto.PasswordEncoderUtil;
import com.aliyun.autowonder.common.error.BizException;
import com.aliyun.autowonder.common.error.ErrorCode;
import com.aliyun.autowonder.email.EmailCodeService;
import com.aliyun.autowonder.email.EmailVerificationPolicyService;
import com.aliyun.autowonder.email.EmailVerificationPurpose;
import com.aliyun.autowonder.email.EmailVerificationService;
import com.aliyun.autowonder.email.EmailVerificationTokenService;
import com.aliyun.autowonder.redis.RedisManager;
import com.aliyun.autowonder.user.dto.AdministratorContactVO;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Date;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class PasswordResetServiceTest {

    private static final long USER_ID = 77L;
    private static final String EMAIL = "alice@example.com";
    private static final String OLD_HASH = "$2a$10$0123456789012345678901234567890123456789012345678901";

    private EmailVerificationPolicyService policyService;
    private EmailVerificationService verificationService;
    private EmailVerificationTokenService tokenService;
    private UserDao userDao;
    private WorkspaceCreationPermissionService permissionService;
    private RedisManager redisManager;
    private PasswordResetService service;

    @BeforeEach
    void setUp() {
        policyService = mock(EmailVerificationPolicyService.class);
        verificationService = mock(EmailVerificationService.class);
        tokenService = mock(EmailVerificationTokenService.class);
        userDao = mock(UserDao.class);
        permissionService = mock(WorkspaceCreationPermissionService.class);
        redisManager = mock(RedisManager.class);
        service = new PasswordResetService(policyService, verificationService, tokenService, userDao,
                permissionService, redisManager);
        when(policyService.verificationEnabled()).thenReturn(true);
        when(policyService.isEmailVerified(any())).thenReturn(true);
        when(redisManager.exIncrBy(anyString(), anyLong(), anyLong())).thenReturn(1L);
    }

    private UserDO eligibleUser() {
        UserDO user = new UserDO();
        user.setId(USER_ID);
        user.setUsername("alice");
        user.setEmail(EMAIL);
        user.setVerifiedEmail(EMAIL);
        user.setPasswordHash(OLD_HASH);
        user.setStatus(UserAccountStates.STATUS_NORMAL);
        user.setIsDeleted(0);
        return user;
    }

    // ---- administrator contacts ----

    @Test
    void directorySuspensionPreventsRecoveryCodeIssuance() {
        var lifecycle = mock(com.aliyun.autowonder.auth.directory.DirectoryLifecycleService.class);
        ReflectionTestUtils.setField(service, "directoryLifecycleService", lifecycle);
        when(lifecycle.isSuspended(USER_ID)).thenReturn(true);
        when(userDao.findActiveByEmail(EMAIL)).thenReturn(eligibleUser());
        assertThrows(BizException.class, () -> service.sendCode(EMAIL, "127.0.0.1"));
        org.mockito.Mockito.verifyNoInteractions(verificationService);
    }

    @Test
    void administratorContactsRejectsWhenEmailVerificationIsEnabled() {
        BizException ex = assertThrows(BizException.class, () -> service.administratorContacts());
        assertEquals(ErrorCode.PASSWORD_RESET_ENABLED.getCode(), ex.getCode());
    }

    @Test
    void administratorContactsKeepsOnlyContactsWithAnEmail() {
        when(policyService.verificationEnabled()).thenReturn(false);
        when(permissionService.availableAdministratorContacts()).thenReturn(java.util.Arrays.asList(
                new AdministratorContactVO("Lin", "lin@example.com"),
                null,
                new AdministratorContactVO("NoMail", null),
                new AdministratorContactVO("Blank", "  ")));

        List<AdministratorContactVO> contacts = service.administratorContacts();

        assertEquals(1, contacts.size());
        assertEquals("lin@example.com", contacts.get(0).getEmail());
    }

    // ---- account lookup ----

    @Test
    void lookupIsRejectedWhenEmailVerificationIsOff() {
        when(policyService.verificationEnabled()).thenReturn(false);

        BizException ex = assertThrows(BizException.class, () -> service.lookupAccount(EMAIL, "1.1.1.1"));

        assertEquals(ErrorCode.PASSWORD_RESET_DISABLED.getCode(), ex.getCode());
        verify(userDao, never()).findActiveByEmail(anyString());
    }

    @Test
    void lookupRequiresAnEmailAndDoesNotTouchTheDatabaseOrRedisForBlankInput() {
        BizException ex = assertThrows(BizException.class, () -> service.lookupAccount("   ", "1.1.1.1"));

        assertEquals(ErrorCode.PARAM_INVALID.getCode(), ex.getCode());
        verify(userDao, never()).findActiveByEmail(anyString());
        verify(redisManager, never()).exIncrBy(anyString(), anyLong(), anyLong());
    }

    @Test
    void lookupIsRateLimitedPerTargetEmail() {
        when(redisManager.exIncrBy(anyString(), anyLong(), anyLong())).thenReturn(21L);

        BizException ex = assertThrows(BizException.class, () -> service.lookupAccount(EMAIL, "1.1.1.1"));

        assertEquals(ErrorCode.RATE_LIMITED.getCode(), ex.getCode());
        verify(userDao, never()).findActiveByEmail(anyString());
    }

    @Test
    void lookupIsRateLimitedPerSourceIp() {
        when(redisManager.exIncrBy(anyString(), anyLong(), anyLong())).thenReturn(1L, 31L);

        BizException ex = assertThrows(BizException.class, () -> service.lookupAccount(EMAIL, "9.9.9.9"));

        assertEquals(ErrorCode.RATE_LIMITED.getCode(), ex.getCode());
        verify(userDao, never()).findActiveByEmail(anyString());
    }

    @Test
    void lookupSkipsTheIpBucketWhenNoSourceIpIsAvailable() {
        when(userDao.findActiveByEmail(EMAIL)).thenReturn(null);

        PasswordResetService.LookupResult result = service.lookupAccount(EMAIL, " ");

        assertFalse(result.found());
        assertNull(result.username());
        assertFalse(result.canReset());
        verify(redisManager).exIncrBy("aw:password-reset:lookup:email:alice@example.com", 1, 3600);
        verify(redisManager, never()).exIncrBy(eq("aw:password-reset:lookup:ip: "), anyLong(), anyLong());
    }

    @Test
    void lookupReturnsUsernameAndResetEligibilityWhenFound() {
        when(userDao.findActiveByEmail(anyString())).thenReturn(eligibleUser());

        PasswordResetService.LookupResult result = service.lookupAccount(" Alice@Example.com ", "1.1.1.1");

        assertTrue(result.found());
        assertEquals("alice", result.username());
        assertTrue(result.canReset());
    }

    @Test
    void lookupStillReturnsTheUsernameWhenTheAccountCannotSelfReset() {
        UserDO pending = eligibleUser();
        pending.setStatus(UserAccountStates.STATUS_PENDING_REVIEW);
        when(userDao.findActiveByEmail(EMAIL)).thenReturn(pending);

        PasswordResetService.LookupResult result = service.lookupAccount(EMAIL, "1.1.1.1");

        assertTrue(result.found());
        assertEquals("alice", result.username());
        assertFalse(result.canReset());
    }

    // ---- send / verify ----

    @Test
    void sendCodeRejectsUnknownAccountsWithoutSendingMail() {
        when(userDao.findActiveByEmail(EMAIL)).thenReturn(null);

        BizException ex = assertThrows(BizException.class, () -> service.sendCode(EMAIL, "1.1.1.1"));

        assertEquals(ErrorCode.PASSWORD_RESET_NOT_ALLOWED.getCode(), ex.getCode());
        verify(verificationService, never()).sendCode(any(), anyString(), anyLong(), anyString());
    }

    @Test
    void sendCodeRejectsWhenEmailVerificationIsOff() {
        when(policyService.verificationEnabled()).thenReturn(false);

        BizException ex = assertThrows(BizException.class, () -> service.sendCode(EMAIL, "1.1.1.1"));

        assertEquals(ErrorCode.PASSWORD_RESET_DISABLED.getCode(), ex.getCode());
        verify(userDao, never()).findActiveByEmail(anyString());
        verify(verificationService, never()).sendCode(any(), anyString(), anyLong(), anyString());
    }

    @Test
    void sendCodeRequiresAnEmail() {
        BizException ex = assertThrows(BizException.class, () -> service.sendCode(" ", "1.1.1.1"));

        assertEquals(ErrorCode.PARAM_INVALID.getCode(), ex.getCode());
        verify(verificationService, never()).sendCode(any(), anyString(), anyLong(), anyString());
    }

    @Test
    void verifyRejectsWhenEmailVerificationIsOff() {
        when(policyService.verificationEnabled()).thenReturn(false);

        BizException ex = assertThrows(BizException.class,
                () -> service.verifyCode(EMAIL, "challenge", "123456"));

        assertEquals(ErrorCode.PASSWORD_RESET_DISABLED.getCode(), ex.getCode());
        verify(verificationService, never()).verifyForProof(any(), anyString(), anyLong(), anyString(), anyString());
    }

    @Test
    void verifyRejectsIneligibleAccounts() {
        when(userDao.findActiveByEmail(EMAIL)).thenReturn(null);

        BizException ex = assertThrows(BizException.class,
                () -> service.verifyCode(EMAIL, "challenge", "123456"));

        assertEquals(ErrorCode.PASSWORD_RESET_NOT_ALLOWED.getCode(), ex.getCode());
        verify(verificationService, never()).verifyForProof(any(), anyString(), anyLong(), anyString(), anyString());
    }

    @Test
    void sendCodeRejectsAccountsThatCannotSelfReset() {
        UserDO unverified = eligibleUser();
        when(policyService.isEmailVerified(unverified)).thenReturn(false);
        when(userDao.findActiveByEmail(EMAIL)).thenReturn(unverified);

        BizException ex = assertThrows(BizException.class, () -> service.sendCode(EMAIL, "1.1.1.1"));

        assertEquals(ErrorCode.PASSWORD_RESET_NOT_ALLOWED.getCode(), ex.getCode());
        verify(verificationService, never()).sendCode(any(), anyString(), anyLong(), anyString());
    }

    @Test
    void sendCodeUsesTheServerEmailAndAccountId() {
        when(userDao.findActiveByEmail(anyString())).thenReturn(eligibleUser());
        EmailCodeService.Challenge challenge = new EmailCodeService.Challenge("challenge", new Date(), new Date());
        when(verificationService.sendCode(EmailVerificationPurpose.PASSWORD_RESET, EMAIL, USER_ID, "1.1.1.1"))
                .thenReturn(challenge);

        assertSame(challenge, service.sendCode(" ALICE@example.com ", "1.1.1.1"));
        verify(verificationService).sendCode(EmailVerificationPurpose.PASSWORD_RESET, EMAIL, USER_ID, "1.1.1.1");
    }

    @Test
    void verifyDelegatesWithTheAccountBoundPurpose() {
        when(userDao.findActiveByEmail(EMAIL)).thenReturn(eligibleUser());
        when(verificationService.verifyForProof(
                EmailVerificationPurpose.PASSWORD_RESET, EMAIL, USER_ID, "challenge", "123456"))
                .thenReturn("awevp_reset");

        assertEquals("awevp_reset", service.verifyCode(EMAIL, "challenge", "123456"));
    }

    // ---- confirm ----

    @Test
    void confirmRejectsANullPasswordBeforeTouchingTheAccount() {
        BizException ex = assertThrows(BizException.class, () -> service.confirmReset(EMAIL, "proof", null));

        assertEquals(ErrorCode.PARAM_INVALID.getCode(), ex.getCode());
        assertEquals("user.new_password_required", ex.getMessageKey());
        assertEquals("user.new_password_required", assertThrows(BizException.class,
                () -> service.confirmReset(EMAIL, "proof", "   ")).getMessageKey());
        verify(tokenService, never()).consumeProof(anyString(), any(), anyLong(), anyString());
    }

    @Test
    void confirmRejectsAPasswordBelowTheAdminResetFloor() {
        BizException ex = assertThrows(BizException.class, () -> service.confirmReset(EMAIL, "proof", "12345"));

        assertEquals(ErrorCode.PARAM_INVALID.getCode(), ex.getCode());
        assertEquals("user.new_password_too_short", ex.getMessageKey());
        assertEquals(6, ex.getMessageArgs()[0]);
        verify(tokenService, never()).consumeProof(anyString(), any(), anyLong(), anyString());
    }

    @Test
    void confirmRejectsIneligibleAccountsBeforeConsumingTheProof() {
        when(userDao.findActiveByEmail(EMAIL)).thenReturn(null);

        BizException ex = assertThrows(BizException.class,
                () -> service.confirmReset(EMAIL, "proof", "newpass1"));

        assertEquals(ErrorCode.PASSWORD_RESET_NOT_ALLOWED.getCode(), ex.getCode());
        verify(tokenService, never()).consumeProof(anyString(), any(), anyLong(), anyString());
        verify(userDao, never()).updatePasswordHashForReset(anyLong(), anyString(), anyString(), anyString(), anyString());
    }

    @Test
    void confirmPropagatesARejectedOrExpiredProof() {
        when(userDao.findActiveByEmail(EMAIL)).thenReturn(eligibleUser());
        doThrow(new BizException(ErrorCode.EMAIL_VERIFICATION_PROOF_INVALID))
                .when(tokenService).consumeProof("proof", EmailVerificationPurpose.PASSWORD_RESET, USER_ID, EMAIL);

        BizException ex = assertThrows(BizException.class,
                () -> service.confirmReset(EMAIL, "proof", "newpass1"));

        assertEquals(ErrorCode.EMAIL_VERIFICATION_PROOF_INVALID.getCode(), ex.getCode());
        verify(userDao, never()).updatePasswordHashForReset(anyLong(), anyString(), anyString(), anyString(), anyString());
    }

    @Test
    void confirmReportsAConcurrentAccountChangeAsAnInvalidProof() {
        when(userDao.findActiveByEmail(EMAIL)).thenReturn(eligibleUser());
        when(userDao.updatePasswordHashForReset(eq(USER_ID), anyString(), eq(EMAIL), eq(EMAIL), eq(OLD_HASH)))
                .thenReturn(0);

        BizException ex = assertThrows(BizException.class,
                () -> service.confirmReset(EMAIL, "proof", "newpass1"));

        assertEquals(ErrorCode.EMAIL_VERIFICATION_PROOF_INVALID.getCode(), ex.getCode());
    }

    @Test
    void confirmConsumesTheProofAndWritesAHashedPasswordUnderTheOriginalHashGuard() {
        when(userDao.findActiveByEmail(anyString())).thenReturn(eligibleUser());
        when(userDao.updatePasswordHashForReset(eq(USER_ID), anyString(), eq(EMAIL), eq(EMAIL), eq(OLD_HASH)))
                .thenReturn(1);

        assertEquals("alice", service.confirmReset(" Alice@Example.com ", "proof", "newpass1"));

        verify(tokenService).consumeProof("proof", EmailVerificationPurpose.PASSWORD_RESET, USER_ID, EMAIL);
        ArgumentCaptor<String> hash = ArgumentCaptor.forClass(String.class);
        verify(userDao).updatePasswordHashForReset(eq(USER_ID), hash.capture(), eq(EMAIL), eq(EMAIL), eq(OLD_HASH));
        assertFalse("newpass1".equals(hash.getValue()));
        assertTrue(PasswordEncoderUtil.matches("newpass1", hash.getValue()));
    }

    @Test
    void confirmRejectsAPasswordWhenEmailVerificationTurnsOffMidFlow() {
        when(policyService.verificationEnabled()).thenReturn(false);

        BizException ex = assertThrows(BizException.class,
                () -> service.confirmReset(EMAIL, "proof", "newpass1"));

        assertEquals(ErrorCode.PASSWORD_RESET_DISABLED.getCode(), ex.getCode());
        verify(userDao, never()).findActiveByEmail(anyString());
    }

    // ---- qualification ----

    @Test
    void selfResetRequiresANormalLocalAccountWithAUsernamePasswordAndVerifiedMatchingEmail() {
        UserDO user = eligibleUser();
        assertTrue(service.canSelfReset(user, EMAIL));
        assertFalse(service.canSelfReset(null, EMAIL));
        assertFalse(service.canSelfReset(user, null));

        user.setIsDeleted(1);
        assertFalse(service.canSelfReset(user, EMAIL));
        user.setIsDeleted(0);

        user.setStatus(UserAccountStates.STATUS_PENDING_REVIEW);
        assertFalse(service.canSelfReset(user, EMAIL));
        user.setStatus(UserAccountStates.STATUS_NORMAL);

        user.setUsername("  ");
        assertFalse(service.canSelfReset(user, EMAIL));
        user.setUsername("alice");

        user.setPasswordHash(null);
        assertFalse(service.canSelfReset(user, EMAIL));
        user.setPasswordHash("  ");
        assertFalse(service.canSelfReset(user, EMAIL));
        user.setPasswordHash(UserAccountStates.LEGACY_DEACTIVATED_HASH);
        assertFalse(service.canSelfReset(user, EMAIL));
        user.setPasswordHash(OLD_HASH);

        user.setEmail("other@example.com");
        assertFalse(service.canSelfReset(user, EMAIL));
        user.setEmail(null);
        assertFalse(service.canSelfReset(user, EMAIL));
        user.setEmail(EMAIL);

        when(policyService.isEmailVerified(user)).thenReturn(false);
        assertFalse(service.canSelfReset(user, EMAIL));
    }

    @Test
    void selfResetRejectsLegacyDeactivatedAccountsEvenWithAUsername() {
        UserDO user = eligibleUser();
        user.setStatus(1);
        user.setPasswordHash(null);

        assertFalse(service.canSelfReset(user, EMAIL));
    }

    // ---- null inputs and source guard ----

    @Test
    void lookupRejectsANullEmailBeforeRateLimiting() {
        BizException ex = assertThrows(BizException.class, () -> service.lookupAccount(null, "1.1.1.1"));

        assertEquals(ErrorCode.PARAM_INVALID.getCode(), ex.getCode());
        verify(redisManager, never()).exIncrBy(anyString(), anyLong(), anyLong());
    }

    @Test
    void lookupSkipsTheIpBucketWhenTheSourceIpIsNull() {
        when(userDao.findActiveByEmail(EMAIL)).thenReturn(null);

        PasswordResetService.LookupResult result = service.lookupAccount(EMAIL, null);

        assertFalse(result.found());
        verify(redisManager).exIncrBy("aw:password-reset:lookup:email:" + EMAIL, 1, 3600);
    }

    @Test
    void sendCodeRejectsANullEmail() {
        BizException ex = assertThrows(BizException.class, () -> service.sendCode(null, "1.1.1.1"));

        assertEquals(ErrorCode.PARAM_INVALID.getCode(), ex.getCode());
        verify(verificationService, never()).sendCode(any(), anyString(), anyLong(), anyString());
    }

    @Test
    void verifyRejectsANullEmail() {
        BizException ex = assertThrows(BizException.class, () -> service.verifyCode(null, "challenge", "123456"));

        assertEquals(ErrorCode.PARAM_INVALID.getCode(), ex.getCode());
        verify(verificationService, never()).verifyForProof(any(), anyString(), anyLong(), anyString(), anyString());
    }

    @Test
    void confirmRejectsANullEmailBeforeConsumingTheProof() {
        BizException ex = assertThrows(BizException.class,
                () -> service.confirmReset(null, "proof", "newpass1"));

        assertEquals(ErrorCode.PARAM_INVALID.getCode(), ex.getCode());
        verify(userDao, never()).findActiveByEmail(anyString());
        verify(tokenService, never()).consumeProof(anyString(), any(), anyLong(), anyString());
    }

    // ---- v0.25：关闭普通密码登录时找回入口整体拒绝 ----

    private PlatformAuthConfigService disablePasswordLogin() {
        PlatformAuthConfigService authConfig = mock(PlatformAuthConfigService.class);
        when(authConfig.allowPasswordLogin()).thenReturn(false);
        ReflectionTestUtils.setField(service, "platformAuthConfigService", authConfig);
        return authConfig;
    }

    @Test
    void everyResetEntryRejectsBeforeTouchingAccountsOrSendingWhenPasswordLoginIsDisabled() {
        disablePasswordLogin();

        assertEquals(ErrorCode.FEDERATION_PASSWORD_LOGIN_DISABLED.getCode(),
                assertThrows(BizException.class, () -> service.administratorContacts()).getCode());
        assertEquals(ErrorCode.FEDERATION_PASSWORD_LOGIN_DISABLED.getCode(),
                assertThrows(BizException.class, () -> service.lookupAccount(EMAIL, "10.0.0.1")).getCode());
        assertEquals(ErrorCode.FEDERATION_PASSWORD_LOGIN_DISABLED.getCode(),
                assertThrows(BizException.class, () -> service.sendCode(EMAIL, "10.0.0.1")).getCode());
        assertEquals(ErrorCode.FEDERATION_PASSWORD_LOGIN_DISABLED.getCode(),
                assertThrows(BizException.class, () -> service.verifyCode(EMAIL, "challenge", "123456")).getCode());
        assertEquals(ErrorCode.FEDERATION_PASSWORD_LOGIN_DISABLED.getCode(),
                assertThrows(BizException.class, () -> service.confirmReset(EMAIL, "proof", "newpass1")).getCode());

        verify(userDao, never()).findActiveByEmail(anyString());
        verify(verificationService, never()).sendCode(any(), anyString(), anyLong(), anyString());
        verify(verificationService, never()).verifyForProof(any(), anyString(), anyLong(), anyString(), anyString());
        verify(tokenService, never()).consumeProof(anyString(), any(), anyLong(), anyString());
        verify(userDao, never()).updatePasswordHashForReset(anyLong(), anyString(), anyString(), any(), any());
    }

    @Test
    void confirmRechecksTheSwitchBeforeConsumingAProofIssuedWhileEnabled() {
        PlatformAuthConfigService authConfig = mock(PlatformAuthConfigService.class);
        when(authConfig.allowPasswordLogin()).thenReturn(true, false);
        ReflectionTestUtils.setField(service, "platformAuthConfigService", authConfig);
        when(userDao.findActiveByEmail(EMAIL)).thenReturn(eligibleUser());

        BizException ex = assertThrows(BizException.class,
                () -> service.confirmReset(EMAIL, "proof", "newpass1"));

        assertEquals(ErrorCode.FEDERATION_PASSWORD_LOGIN_DISABLED.getCode(), ex.getCode());
        verify(tokenService, never()).consumeProof(anyString(), any(), anyLong(), anyString());
        verify(userDao, never()).updatePasswordHashForReset(anyLong(), anyString(), anyString(), any(), any());
    }

    @Test
    void selfResetUsesTheLocalVerifiedEmailNotTheEnterpriseProjection() {
        UserDO user = eligibleUser();
        user.setEnterpriseEmail("alice@idp.example.com");

        assertTrue(service.canSelfReset(user, EMAIL));
        assertFalse(service.canSelfReset(user, "alice@idp.example.com"));
    }

    @Test
    void pureSsoAccountCannotUseResetEvenWhenAnEnterpriseEmailIsPresent() {
        UserDO user = new UserDO();
        user.setId(USER_ID);
        user.setUsername("alice");
        user.setEmail("alice@idp.example.com");
        user.setEnterpriseEmail("alice@idp.example.com");
        user.setVerifiedEmail("alice@idp.example.com");
        user.setPasswordHash(null);
        user.setStatus(UserAccountStates.STATUS_NORMAL);
        user.setIsDeleted(0);

        assertFalse(service.canSelfReset(user, "alice@idp.example.com"));
    }

    @Test
    void closedAndReopenedPolicyRejectsPreviousProofBeforeConsumption() {
        PlatformAuthConfigService auth = mock(PlatformAuthConfigService.class);
        ReflectionTestUtils.setField(service, "platformAuthConfigService", auth);
        when(auth.allowPasswordLogin()).thenReturn(true);
        when(auth.lockPasswordResetGeneration()).thenReturn(2L);
        when(userDao.findActiveByEmail(EMAIL)).thenReturn(eligibleUser());

        BizException error = assertThrows(BizException.class,
                () -> service.confirmReset(EMAIL, "1:old-proof", "newpass1"));

        assertEquals(ErrorCode.EMAIL_VERIFICATION_PROOF_INVALID.getCode(), error.getCode());
        verify(tokenService, never()).consumeProof(anyString(), any(), anyLong(), anyString());
    }

    @Test
    void generationIsBoundToBothChallengeAndProof() {
        PlatformAuthConfigService auth = mock(PlatformAuthConfigService.class);
        ReflectionTestUtils.setField(service, "platformAuthConfigService", auth);
        when(auth.allowPasswordLogin()).thenReturn(true);
        when(auth.lockPasswordResetGeneration()).thenReturn(3L);
        when(userDao.findActiveByEmail(EMAIL)).thenReturn(eligibleUser());
        when(verificationService.verifyForProof(EmailVerificationPurpose.PASSWORD_RESET,
                EMAIL, USER_ID, "challenge", "123456")).thenReturn("proof");

        when(redisManager.get(anyString())).thenReturn(3L);
        assertEquals("proof", service.verifyCode(EMAIL, "challenge", "123456"));
        when(redisManager.get(anyString())).thenReturn(2L);
        assertThrows(BizException.class, () -> service.verifyCode(EMAIL, "challenge", "123456"));
    }

    @Test
    void resetProofRetainsOriginalChallengeTimeAcrossVerification() {
        when(userDao.findActiveByEmail(EMAIL)).thenReturn(eligibleUser());
        when(redisManager.get(anyString())).thenAnswer(invocation ->
                invocation.getArgument(0, String.class).endsWith(":issued") ? 12345L : 0L);
        when(verificationService.verifyForProof(EmailVerificationPurpose.PASSWORD_RESET,
                EMAIL, USER_ID, "challenge", "123456")).thenReturn("proof");

        assertEquals("proof", service.verifyCode(EMAIL, "challenge", "123456"));
        verify(redisManager).set(org.mockito.ArgumentMatchers.argThat(key -> key.toString().endsWith(":issued")), eq(12345L), eq(86400));
    }

    @Test
    void revokedProofIsRejectedUnderLifecycleLockBeforeConsumption() {
        var lifecycle = mock(com.aliyun.autowonder.auth.directory.DirectoryLifecycleService.class);
        ReflectionTestUtils.setField(service, "directoryLifecycleService", lifecycle);
        when(userDao.findActiveByEmail(EMAIL)).thenReturn(eligibleUser());
        when(redisManager.get(anyString())).thenReturn(0L);
        doThrow(new BizException(ErrorCode.DEACTIVATION_ACCOUNT_DISABLED))
                .when(lifecycle).lockForCredentialOperation(eq(USER_ID), any(Date.class));

        assertThrows(BizException.class, () -> service.confirmReset(EMAIL, "proof", "newpass1"));
        verify(tokenService, never()).consumeProof(anyString(), any(), anyLong(), anyString());
        verify(userDao, never()).updatePasswordHashForReset(anyLong(), anyString(), anyString(), anyString(), anyString());
    }
}
