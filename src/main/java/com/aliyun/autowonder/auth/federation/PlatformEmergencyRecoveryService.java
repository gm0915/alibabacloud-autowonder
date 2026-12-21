package com.aliyun.autowonder.auth.federation;

import com.aliyun.autowonder.auth.federation.dto.PlatformAuthConfigVO;
import com.aliyun.autowonder.auth.federation.dto.UpdatePlatformAuthConfigRequest;
import com.aliyun.autowonder.common.crypto.PasswordEncoderUtil;
import com.aliyun.autowonder.common.error.BizException;
import com.aliyun.autowonder.common.error.ErrorCode;
import com.aliyun.autowonder.redis.RedisManager;
import com.aliyun.autowonder.user.UserAccountStates;
import com.aliyun.autowonder.user.UserDO;
import com.aliyun.autowonder.user.UserDao;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.Locale;

/**
 * 平台管理员救援：普通密码登录关闭且企业 IdP 不可达时，用平台管理员的本地密码把登录策略
 * 回滚到可用状态（重新允许普通密码登录、关闭自动跳转）。不签发通用会话，避免成为普通密码旁路；
 * 每次尝试按用户名与来源 IP 限流，成功与失败均审计。
 */
@Service
public class PlatformEmergencyRecoveryService {

    static final int USER_ATTEMPT_LIMIT_PER_HOUR = 5;
    static final int IP_ATTEMPT_LIMIT_PER_HOUR = 20;
    private static final String USER_KEY_PREFIX = "aw:auth:emergency-recovery:user:";
    private static final String IP_KEY_PREFIX = "aw:auth:emergency-recovery:ip:";
    private static final long LIMIT_WINDOW_SECONDS = 3600;

    private static final Logger log = LoggerFactory.getLogger(PlatformEmergencyRecoveryService.class);

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.aliyun.autowonder.auth.directory.DirectoryLifecycleService directoryLifecycleService;
    private final UserDao userDao;
    private final PlatformAuthConfigService authConfigService;
    private final RedisManager redisManager;
    private final PlatformAuthAudit authAudit;

    public PlatformEmergencyRecoveryService(UserDao userDao,
                                            PlatformAuthConfigService authConfigService,
                                            RedisManager redisManager,
                                            PlatformAuthAudit authAudit) {
        this.userDao = userDao;
        this.authConfigService = authConfigService;
        this.redisManager = redisManager;
        this.authAudit = authAudit;
    }

    public PlatformAuthConfigVO recoverPasswordLogin(String username, String password, String ip) {
        String normalizedUsername = username == null ? "" : username.trim();
        if (normalizedUsername.isEmpty() || password == null || password.isEmpty()) {
            throw new BizException(ErrorCode.PARAM_INVALID);
        }
        enforceRateLimits(normalizedUsername, ip);
        UserDO user = userDao.findByUsername(normalizedUsername);
        if (!isRecoverableAdmin(user, password)
                || (directoryLifecycleService != null && directoryLifecycleService.isSuspended(user.getId()))) {
            log.warn("platform emergency recovery rejected username={}", normalizedUsername);
            authAudit.record(user == null ? null : user.getId(),
                    PlatformAuthAudit.ACTION_EMERGENCY_RECOVERY, null, null,
                    PlatformAuthAudit.RESULT_REJECTED,
                    ErrorCode.FEDERATION_EMERGENCY_RECOVERY_REJECTED.getCode());
            throw new BizException(ErrorCode.FEDERATION_EMERGENCY_RECOVERY_REJECTED);
        }
        PlatformAuthConfigVO before = authConfigService.current();
        UpdatePlatformAuthConfigRequest request = new UpdatePlatformAuthConfigRequest();
        request.setAllowPasswordLogin(true);
        request.setAutoRedirectEnabled(false);
        PlatformAuthConfigVO after = authConfigService.update(request);
        authAudit.record(user.getId(), PlatformAuthAudit.ACTION_EMERGENCY_RECOVERY,
                before, after, PlatformAuthAudit.RESULT_SUCCEEDED, null);
        return after;
    }

    private void enforceRateLimits(String username, String ip) {
        String userKey = USER_KEY_PREFIX + username.toLowerCase(Locale.ROOT);
        if (redisManager.exIncrBy(userKey, 1, LIMIT_WINDOW_SECONDS) > USER_ATTEMPT_LIMIT_PER_HOUR) {
            throw new BizException(ErrorCode.RATE_LIMITED);
        }
        if (ip != null && !ip.isBlank()
                && redisManager.exIncrBy(IP_KEY_PREFIX + ip, 1, LIMIT_WINDOW_SECONDS)
                > IP_ATTEMPT_LIMIT_PER_HOUR) {
            throw new BizException(ErrorCode.RATE_LIMITED);
        }
    }

    private static boolean isRecoverableAdmin(UserDO user, String password) {
        if (user == null || !Integer.valueOf(1).equals(user.getIsAdmin())
                || user.getPasswordHash() == null
                || UserAccountStates.isLegacyDeactivated(user)
                || UserAccountStates.isDeleted(user)
                || UserAccountStates.isPendingReview(user)) {
            return false;
        }
        return PasswordEncoderUtil.matches(password, user.getPasswordHash());
    }
}