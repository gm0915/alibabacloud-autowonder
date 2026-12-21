package com.aliyun.autowonder.user;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.aliyun.autowonder.auth.directory.DirectoryLifecycleService;
import com.aliyun.autowonder.auth.federation.PlatformAuthConfigService;
import com.aliyun.autowonder.common.error.BizException;
import com.aliyun.autowonder.email.EmailCodeService;
import com.aliyun.autowonder.email.EmailVerificationPolicyService;
import com.aliyun.autowonder.email.EmailVerificationPurpose;
import com.aliyun.autowonder.email.EmailVerificationService;
import com.aliyun.autowonder.email.EmailVerificationTokenService;
import com.aliyun.autowonder.redis.RedisManager;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Date;
import java.util.HexFormat;

class PasswordResetServiceBranchTest {
    private static final long USER_ID = 77L;
    private static final String EMAIL = "alice@example.com";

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
        service =
                new PasswordResetService(
                        policyService,
                        verificationService,
                        tokenService,
                        userDao,
                        permissionService,
                        redisManager);
        when(policyService.verificationEnabled()).thenReturn(true);
        when(policyService.isEmailVerified(any())).thenReturn(true);
        when(redisManager.exIncrBy(anyString(), anyLong(), anyLong())).thenReturn(1L);
    }

    @Test
    void canSelfResetRequiresActiveLocalPasswordAccountWithMatchingVerifiedEmail() {
        assertFalse(service.canSelfReset(null, EMAIL));
        assertFalse(service.canSelfReset(eligible(), null));

        UserDO disabled = eligible();
        disabled.setStatus(1);
        disabled.setPasswordHash(null);
        assertFalse(service.canSelfReset(disabled, EMAIL));

        DirectoryLifecycleService lifecycle = mock(DirectoryLifecycleService.class);
        ReflectionTestUtils.setField(service, "directoryLifecycleService", lifecycle);
        when(lifecycle.isSuspended(USER_ID)).thenReturn(true);
        assertFalse(service.canSelfReset(eligible(), EMAIL));
        when(lifecycle.isSuspended(USER_ID)).thenReturn(false);

        UserDO blankUsername = eligible();
        blankUsername.setUsername("  ");
        assertFalse(service.canSelfReset(blankUsername, EMAIL));

        for (String hash :
                new String[] {null, " ", UserAccountStates.LEGACY_DEACTIVATED_HASH}) {
            UserDO user = eligible();
            user.setPasswordHash(hash);
            assertFalse(service.canSelfReset(user, EMAIL));
        }

        UserDO noEmail = eligible();
        noEmail.setEmail(null);
        assertFalse(service.canSelfReset(noEmail, EMAIL));

        UserDO wrongEmail = eligible();
        wrongEmail.setEmail("other@example.com");
        assertFalse(service.canSelfReset(wrongEmail, EMAIL));

        when(policyService.isEmailVerified(any())).thenReturn(false);
        assertFalse(service.canSelfReset(eligible(), EMAIL));
        when(policyService.isEmailVerified(any())).thenReturn(true);
        assertTrue(service.canSelfReset(eligible(), EMAIL.toUpperCase(java.util.Locale.ROOT)));
        assertTrue(service.canSelfReset(eligible(), EMAIL));
    }

    @Test
    void verifyCodeAcceptsLegacyZeroGenerationWithoutStoredKeys() {
        when(userDao.findActiveByEmail(EMAIL)).thenReturn(eligible());
        when(redisManager.get(any())).thenReturn(null);
        when(verificationService.verifyForProof(
                        eq(EmailVerificationPurpose.PASSWORD_RESET),
                        anyString(),
                        eq(USER_ID),
                        eq("challenge"),
                        eq("123456")))
                .thenReturn("proof-1");

        String proof = service.verifyCode(EMAIL, "challenge", "123456");

        assertEquals("proof-1", proof);
        verify(redisManager).set("aw:password-reset:generation:" + sha256("proof-1"), 0L, 86400);
        verify(redisManager)
                .set("aw:password-reset:generation:" + sha256("proof-1") + ":issued", 0L, 86400);
    }

    @Test
    void verifyCodeRejectsMismatchedGenerationAndSuspendedDirectoryUser() {
        when(userDao.findActiveByEmail(EMAIL)).thenReturn(eligible());
        PlatformAuthConfigService config = mock(PlatformAuthConfigService.class);
        when(config.lockPasswordResetGeneration()).thenReturn(2L);
        when(config.allowPasswordLogin()).thenReturn(true);
        ReflectionTestUtils.setField(service, "platformAuthConfigService", config);
        when(redisManager.get("aw:password-reset:generation:" + sha256("challenge")))
                .thenReturn(1L);
        assertEquals(
                "51008",
                assertThrows(BizException.class, () -> service.verifyCode(EMAIL, "challenge", "123456"))
                        .getCode());

        DirectoryLifecycleService lifecycle = mock(DirectoryLifecycleService.class);
        ReflectionTestUtils.setField(service, "directoryLifecycleService", lifecycle);
        when(lifecycle.isSuspended(USER_ID)).thenReturn(true);
        assertThrows(
                BizException.class, () -> service.verifyCode(EMAIL, "challenge", "123456"));

        when(lifecycle.isSuspended(USER_ID)).thenReturn(false);
        when(lifecycle.revoked(eq(USER_ID), any())).thenReturn(true);
        assertThrows(
                BizException.class, () -> service.verifyCode(EMAIL, "challenge", "123456"));
    }

    @Test
    void verifyCodeRejectsDisabledPasswordLoginAndVerificationAndBadEmail() {
        PlatformAuthConfigService config = mock(PlatformAuthConfigService.class);
        when(config.allowPasswordLogin()).thenReturn(false);
        ReflectionTestUtils.setField(service, "platformAuthConfigService", config);
        assertEquals(
                "36019",
                assertThrows(
                                BizException.class,
                                () -> service.verifyCode(EMAIL, "challenge", "123456"))
                        .getCode());

        ReflectionTestUtils.setField(service, "platformAuthConfigService", null);
        when(policyService.verificationEnabled()).thenReturn(false);
        assertEquals(
                "51018",
                assertThrows(
                                BizException.class, () -> service.sendCode(EMAIL, "127.0.0.1"))
                        .getCode());

        when(policyService.verificationEnabled()).thenReturn(true);
        assertEquals(
                "10001",
                assertThrows(
                                BizException.class, () -> service.verifyCode("  ", "challenge", "1"))
                        .getCode());
    }

    @Test
    void confirmResetValidatesPasswordAndPersistsGenerationCheckedProof() {
        assertCode(
                "10001",
                () -> service.confirmReset(EMAIL, "proof", null));
        assertCode(
                "10001",
                () -> service.confirmReset(EMAIL, "proof", "   "));
        assertEquals(
                "user.new_password_too_short",
                assertThrows(
                                BizException.class,
                                () -> service.confirmReset(EMAIL, "proof", "12345"))
                        .getMessageKey());

        when(userDao.findActiveByEmail(EMAIL)).thenReturn(eligible());
        DirectoryLifecycleService lifecycle = mock(DirectoryLifecycleService.class);
        ReflectionTestUtils.setField(service, "directoryLifecycleService", lifecycle);
        when(redisManager.get(any())).thenReturn(null);
        when(userDao.updatePasswordHashForReset(
                        eq(USER_ID), anyString(), eq(EMAIL), eq(EMAIL), anyString()))
                .thenReturn(1);

        String username = service.confirmReset(EMAIL, "proof", "newpass1");

        assertEquals("alice", username);
        verify(lifecycle).lockForCredentialOperation(eq(USER_ID), isNull());
        verify(tokenService)
                .consumeProof("proof", EmailVerificationPurpose.PASSWORD_RESET, USER_ID, EMAIL);
    }

    @Test
    void confirmResetRejectsStaleGenerationDisabledPolicyAndFailedUpdate() {
        when(userDao.findActiveByEmail(EMAIL)).thenReturn(eligible());
        when(redisManager.get(any())).thenReturn(null);
        when(userDao.updatePasswordHashForReset(
                        eq(USER_ID), anyString(), eq(EMAIL), eq(EMAIL), anyString()))
                .thenReturn(0);
        assertEquals(
                "51008",
                assertThrows(
                                BizException.class,
                                () -> service.confirmReset(EMAIL, "proof-fail", "newpass1"))
                        .getCode());

        PlatformAuthConfigService config = mock(PlatformAuthConfigService.class);
        when(config.lockPasswordResetGeneration()).thenReturn(1L);
        when(config.allowPasswordLogin()).thenReturn(true, false);
        ReflectionTestUtils.setField(service, "platformAuthConfigService", config);
        when(redisManager.get("aw:password-reset:generation:" + sha256("proof-recheck")))
                .thenReturn(1L);
        assertEquals(
                "36019",
                assertThrows(
                                BizException.class,
                                () ->
                                        service.confirmReset(
                                                EMAIL, "proof-recheck", "newpass1"))
                        .getCode());
    }

    @Test
    void sendCodeBindsGenerationAndCurrentTimestamp() {
        when(userDao.findActiveByEmail(EMAIL)).thenReturn(eligible());
        when(verificationService.sendCode(
                        eq(EmailVerificationPurpose.PASSWORD_RESET),
                        anyString(),
                        eq(USER_ID),
                        eq("127.0.0.1")))
                .thenReturn(new EmailCodeService.Challenge("challenge-1", new Date(), new Date()));

        long before = System.currentTimeMillis();
        service.sendCode(EMAIL, "127.0.0.1");
        long after = System.currentTimeMillis();

        verify(redisManager)
                .set("aw:password-reset:generation:" + sha256("challenge-1"), 0L, 86400);
        org.mockito.ArgumentCaptor<java.io.Serializable> issued =
                org.mockito.ArgumentCaptor.forClass(java.io.Serializable.class);
        verify(redisManager)
                .set(
                        eq("aw:password-reset:generation:" + sha256("challenge-1") + ":issued"),
                        issued.capture(),
                        eq(86400));
        long value = ((Number) issued.getValue()).longValue();
        assertTrue(value >= before && value <= after);
    }

    private static void assertCode(String code, Runnable action) {
        assertEquals(code, assertThrows(BizException.class, action::run).getCode());
    }

    private static String sha256(String value) {
        try {
            return HexFormat.of()
                    .formatHex(
                            MessageDigest.getInstance("SHA-256")
                                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static UserDO eligible() {
        UserDO user = new UserDO();
        user.setId(USER_ID);
        user.setUsername("alice");
        user.setEmail(EMAIL);
        user.setVerifiedEmail(EMAIL);
        user.setPasswordHash("$2a$10$0123456789012345678901234567890123456789012345678901");
        user.setStatus(UserAccountStates.STATUS_NORMAL);
        user.setIsDeleted(0);
        return user;
    }
}
