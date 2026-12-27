package com.aliyun.autowonder.auth.federation;

import com.aliyun.autowonder.auth.federation.dto.PlatformAuthConfigVO;
import com.aliyun.autowonder.auth.federation.dto.UpdatePlatformAuthConfigRequest;
import com.aliyun.autowonder.common.crypto.PasswordEncoderUtil;
import com.aliyun.autowonder.common.error.BizException;
import com.aliyun.autowonder.redis.RedisManager;
import com.aliyun.autowonder.user.UserAccountStates;
import com.aliyun.autowonder.user.UserDO;
import com.aliyun.autowonder.user.UserDao;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class PlatformEmergencyRecoveryServiceTest {

    private static final String USERNAME = "admin";
    private static final String PASSWORD = "secret";
    private static final long USER_ID = 10000L;
    private static final String IP = "10.0.0.1";

    private UserDao userDao;
    private PlatformAuthConfigService authConfigService;
    private RedisManager redisManager;
    private PlatformAuthAudit authAudit;
    private PlatformEmergencyRecoveryService service;

    @BeforeEach
    void setUp() {
        userDao = mock(UserDao.class);
        authConfigService = mock(PlatformAuthConfigService.class);
        redisManager = mock(RedisManager.class);
        authAudit = mock(PlatformAuthAudit.class);
        service = new PlatformEmergencyRecoveryService(userDao, authConfigService, redisManager, authAudit);
        when(redisManager.exIncrBy(anyString(), anyLong(), anyLong())).thenReturn(1L);
    }

    @Test
    void suspendedAdministratorCannotChangeLoginPolicyThroughRecovery() {
        var lifecycle = mock(com.aliyun.autowonder.auth.directory.DirectoryLifecycleService.class);
        org.springframework.test.util.ReflectionTestUtils.setField(service, "directoryLifecycleService", lifecycle);
        when(userDao.findByUsername(USERNAME)).thenReturn(admin(PasswordEncoderUtil.encode(PASSWORD)));
        when(lifecycle.isSuspended(USER_ID)).thenReturn(true);
        assertThrows(BizException.class, () -> service.recoverPasswordLogin(USERNAME, PASSWORD, IP));
        verify(authConfigService, never()).update(any());
    }

    @Test
    void validAdminPasswordRestoresPasswordLoginAndTurnsOffAutoRedirect() {
        when(userDao.findByUsername(USERNAME)).thenReturn(admin(PasswordEncoderUtil.encode(PASSWORD)));
        PlatformAuthConfigVO before = config(false, false, true);
        PlatformAuthConfigVO after = config(false, true, false);
        when(authConfigService.current()).thenReturn(before);
        when(authConfigService.update(any())).thenReturn(after);

        PlatformAuthConfigVO result = service.recoverPasswordLogin(" " + USERNAME + " ", PASSWORD, IP);

        assertEquals(after, result);
        ArgumentCaptor<UpdatePlatformAuthConfigRequest> request =
                ArgumentCaptor.forClass(UpdatePlatformAuthConfigRequest.class);
        verify(authConfigService).update(request.capture());
        assertEquals(Boolean.TRUE, request.getValue().getAllowPasswordLogin());
        assertEquals(Boolean.FALSE, request.getValue().getAutoRedirectEnabled());
        verify(authAudit).record(USER_ID, PlatformAuthAudit.ACTION_EMERGENCY_RECOVERY, before, after,
                PlatformAuthAudit.RESULT_SUCCEEDED, null);
    }

    @Test
    void nonAdminIsRejectedAndAudited() {
        UserDO user = admin(PasswordEncoderUtil.encode(PASSWORD));
        user.setIsAdmin(0);
        when(userDao.findByUsername(USERNAME)).thenReturn(user);

        BizException error = assertThrows(BizException.class,
                () -> service.recoverPasswordLogin(USERNAME, PASSWORD, IP));

        assertEquals("36024", error.getCode());
        verify(authConfigService, never()).update(any());
        verify(authAudit).record(USER_ID, PlatformAuthAudit.ACTION_EMERGENCY_RECOVERY, null, null,
                PlatformAuthAudit.RESULT_REJECTED, "36024");
    }

    @Test
    void wrongPasswordUnknownUserAndUnusableAccountsAreRejected() {
        when(userDao.findByUsername(USERNAME)).thenReturn(admin(PasswordEncoderUtil.encode(PASSWORD)));
        assertEquals("36024", assertThrows(BizException.class,
                () -> service.recoverPasswordLogin(USERNAME, "wrong", IP)).getCode());

        when(userDao.findByUsername("ghost")).thenReturn(null);
        assertEquals("36024", assertThrows(BizException.class,
                () -> service.recoverPasswordLogin("ghost", PASSWORD, IP)).getCode());
        verify(authAudit).record(isNull(), eq(PlatformAuthAudit.ACTION_EMERGENCY_RECOVERY), isNull(),
                isNull(), eq(PlatformAuthAudit.RESULT_REJECTED), eq("36024"));

        UserDO withoutPassword = admin(null);
        when(userDao.findByUsername("nopass")).thenReturn(withoutPassword);
        assertEquals("36024", assertThrows(BizException.class,
                () -> service.recoverPasswordLogin("nopass", PASSWORD, IP)).getCode());

        UserDO deleted = admin(PasswordEncoderUtil.encode(PASSWORD));
        deleted.setIsDeleted(1);
        when(userDao.findByUsername("deleted")).thenReturn(deleted);
        assertEquals("36024", assertThrows(BizException.class,
                () -> service.recoverPasswordLogin("deleted", PASSWORD, IP)).getCode());

        UserDO deactivated = admin(UserAccountStates.LEGACY_DEACTIVATED_HASH);
        deactivated.setStatus(1);
        when(userDao.findByUsername("deactivated")).thenReturn(deactivated);
        assertEquals("36024", assertThrows(BizException.class,
                () -> service.recoverPasswordLogin("deactivated", PASSWORD, IP)).getCode());

        UserDO pending = admin(PasswordEncoderUtil.encode(PASSWORD));
        pending.setStatus(UserAccountStates.STATUS_PENDING_REVIEW);
        when(userDao.findByUsername("pending")).thenReturn(pending);
        assertEquals("36024", assertThrows(BizException.class,
                () -> service.recoverPasswordLogin("pending", PASSWORD, IP)).getCode());

        verify(authConfigService, never()).update(any());
    }

    @Test
    void perUsernameRateLimitBlocksBeforeAnyCredentialCheck() {
        when(redisManager.exIncrBy(anyString(), anyLong(), anyLong()))
                .thenReturn((long) PlatformEmergencyRecoveryService.USER_ATTEMPT_LIMIT_PER_HOUR + 1);

        assertEquals("10429", assertThrows(BizException.class,
                () -> service.recoverPasswordLogin(USERNAME, PASSWORD, IP)).getCode());
        verifyNoInteractions(userDao, authConfigService, authAudit);
    }

    @Test
    void perIpRateLimitBlocksAfterTheUsernameWindowPasses() {
        when(redisManager.exIncrBy(anyString(), anyLong(), anyLong()))
                .thenReturn(1L)
                .thenReturn((long) PlatformEmergencyRecoveryService.IP_ATTEMPT_LIMIT_PER_HOUR + 1);

        assertEquals("10429", assertThrows(BizException.class,
                () -> service.recoverPasswordLogin(USERNAME, PASSWORD, IP)).getCode());
        verifyNoInteractions(userDao, authConfigService, authAudit);
    }

    @Test
    void blankCredentialsAreParamInvalid() {
        assertEquals("10001", assertThrows(BizException.class,
                () -> service.recoverPasswordLogin("  ", PASSWORD, IP)).getCode());
        assertEquals("10001", assertThrows(BizException.class,
                () -> service.recoverPasswordLogin(USERNAME, "", IP)).getCode());
        assertEquals("10001", assertThrows(BizException.class,
                () -> service.recoverPasswordLogin(null, null, IP)).getCode());
        verifyNoInteractions(redisManager, userDao, authConfigService, authAudit);
    }

    @Test
    void aBlankOrMissingSourceIpSkipsTheIpWindow() {
        when(userDao.findByUsername(USERNAME)).thenReturn(admin(PasswordEncoderUtil.encode(PASSWORD)));
        when(authConfigService.current()).thenReturn(config(true, false, true));
        when(authConfigService.update(any())).thenReturn(config(true, true, false));

        service.recoverPasswordLogin(USERNAME, PASSWORD, " ");
        service.recoverPasswordLogin(USERNAME, PASSWORD, null);

        verify(redisManager, org.mockito.Mockito.times(2)).exIncrBy(anyString(), eq(1L), anyLong());
    }

    private static UserDO admin(String passwordHash) {
        UserDO user = new UserDO();
        user.setId(USER_ID);
        user.setUsername(USERNAME);
        user.setIsAdmin(1);
        user.setStatus(0);
        user.setPasswordHash(passwordHash);
        return user;
    }

    private static PlatformAuthConfigVO config(boolean registration, boolean password,
                                               boolean autoRedirect) {
        PlatformAuthConfigVO vo = new PlatformAuthConfigVO();
        vo.setRegistrationEnabled(registration);
        vo.setAllowPasswordLogin(password);
        vo.setAutoRedirectEnabled(autoRedirect);
        return vo;
    }
}