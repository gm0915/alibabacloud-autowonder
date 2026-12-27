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
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 登录页匿名找回密码：开关分流、邮箱精确查询、发码、验码与条件更新密码。
 *
 * <p>每一步都重新读取平台总开关并按服务端账号记录复核资格，避免依赖前端查询结果；
 * 普通密码登录关闭时所有入口（含确认落库前）按当前策略拒绝。找回验证码与重置凭据
 * 独立于注册和个人中心用途，且只消费一次；资格只依据本地恢复邮箱验证快照。
 */
@Service
public class PasswordResetService {

    static final int LOOKUP_EMAIL_LIMIT_PER_HOUR = 20;
    static final int LOOKUP_IP_LIMIT_PER_HOUR = 30;

    private static final String LOOKUP_EMAIL_KEY_PREFIX = "aw:password-reset:lookup:email:";
    private static final String LOOKUP_IP_KEY_PREFIX = "aw:password-reset:lookup:ip:";

    @Autowired(required = false)
    private com.aliyun.autowonder.auth.directory.DirectoryLifecycleService directoryLifecycleService;
    private final EmailVerificationPolicyService policyService;
    private final EmailVerificationService verificationService;
    private final EmailVerificationTokenService tokenService;
    private final UserDao userDao;
    private final WorkspaceCreationPermissionService permissionService;
    private final RedisManager redisManager;
    /**
     * 可选登录策略依赖：保留既有构造签名。缺失（旧测试/裁剪部署）时按允许普通密码登录处理；
     * 关闭普通密码登录时，普通找回的各入口都必须按当前策略拒绝。
     */
    @Autowired(required = false)
    private PlatformAuthConfigService platformAuthConfigService;

    public PasswordResetService(EmailVerificationPolicyService policyService,
                                EmailVerificationService verificationService,
                                EmailVerificationTokenService tokenService,
                                UserDao userDao,
                                WorkspaceCreationPermissionService permissionService,
                                RedisManager redisManager) {
        this.policyService = policyService;
        this.verificationService = verificationService;
        this.tokenService = tokenService;
        this.userDao = userDao;
        this.permissionService = permissionService;
        this.redisManager = redisManager;
    }

    public record LookupResult(boolean found, String username, boolean canReset) {
    }

    /** 邮箱验证码关闭时返回可用的平台管理员联系方式；开启时拒绝，避免扩大受控联系人下发面。 */
    public List<AdministratorContactVO> administratorContacts() {
        requirePasswordLoginAllowed();
        if (policyService.verificationEnabled()) {
            throw new BizException(ErrorCode.PASSWORD_RESET_ENABLED);
        }
        List<AdministratorContactVO> contacts = new ArrayList<>();
        for (AdministratorContactVO contact : permissionService.availableAdministratorContacts()) {
            if (contact != null && contact.getEmail() != null && !contact.getEmail().isBlank()) {
                contacts.add(contact);
            }
        }
        return contacts;
    }

    /**
     * 按完整邮箱精确查询未删除账号：命中即返回登录用户名，能否自助重置单独标记。
     * 未命中与不合格都不触发发信。
     */
    public LookupResult lookupAccount(String email, String ip) {
        requirePasswordLoginAllowed();
        requireVerificationEnabled();
        String target = normalizeEmail(email);
        if (target == null) {
            throw new BizException(ErrorCode.PARAM_INVALID);
        }
        enforceLookupRateLimits(target, ip);
        UserDO user = userDao.findActiveByEmail(target);
        if (user == null) {
            return new LookupResult(false, null, false);
        }
        return new LookupResult(true, user.getUsername(), canSelfReset(user, target));
    }

    @Transactional
    public EmailCodeService.Challenge sendCode(String email, String ip) {
        long issuedAt = System.currentTimeMillis();
        long generation = resetGeneration();
        requirePasswordLoginAllowed();
        requireVerificationEnabled();
        UserDO user = requireEligibleUser(email);
        EmailCodeService.Challenge challenge = verificationService.sendCode(EmailVerificationPurpose.PASSWORD_RESET,
                serverEmail(user), user.getId(), ip);
        bindGeneration(generation, challenge.challengeId(), issuedAt);
        return challenge;
    }

    @Transactional
    public String verifyCode(String email, String challengeId, String code) {
        long generation = resetGeneration();
        requirePasswordLoginAllowed();
        requireVerificationEnabled();
        UserDO user = requireEligibleUser(email);
        java.util.Date originalIssuedAt = issuedAt(challengeId);
        String proof = verificationService.verifyForProof(EmailVerificationPurpose.PASSWORD_RESET,
                serverEmail(user), user.getId(), requireGeneration(generation, challengeId, user.getId()), code);
        return bindGeneration(generation, proof, originalIssuedAt == null ? 0L : originalIssuedAt.getTime());
    }

    /** 重读账号与各类资格后消费一次性凭据，再用账户状态、邮箱、验证状态与原密码哈希做条件更新。 */
    @Transactional
    public String confirmReset(String email, String resetProof, String newPassword) {
        long generation = resetGeneration();
        requirePasswordLoginAllowed();
        requireVerificationEnabled();
        validateNewPassword(newPassword);
        UserDO user = requireEligibleUser(email);
        if (directoryLifecycleService != null) {
            directoryLifecycleService.lockForCredentialOperation(user.getId(), issuedAt(resetProof));
        }
        String target = serverEmail(user);
        // 落库前再次读取当前策略：关闭开关已提交后，关闭前取得的 challenge/proof 不得完成密码更新。
        requirePasswordLoginAllowed();
        tokenService.consumeProof(requireGeneration(generation, resetProof, user.getId()), EmailVerificationPurpose.PASSWORD_RESET, user.getId(), target);
        String encoded = PasswordEncoderUtil.encode(newPassword);
        int updated = userDao.updatePasswordHashForReset(user.getId(), encoded, target,
                user.getVerifiedEmail(), user.getPasswordHash());
        if (updated != 1) {
            throw new BizException(ErrorCode.EMAIL_VERIFICATION_PROOF_INVALID);
        }
        return user.getUsername();
    }

    /**
     * 自助重置资格：正常本地账号、有登录用户名和本地密码、当前邮箱已验证且与输入邮箱匹配、
     * 满足现行邮箱后缀策略。纯 SSO、待审、已注销、已删除或邮箱失真的账号一律不通过。
     */
    boolean canSelfReset(UserDO user, String email) {
        if (user == null || email == null) {
            return false;
        }
        if (!UserAccountStates.isActive(user)
                || (directoryLifecycleService != null && directoryLifecycleService.isSuspended(user.getId()))) {
            return false;
        }
        if (user.getUsername() == null || user.getUsername().isBlank()) {
            return false;
        }
        String passwordHash = user.getPasswordHash();
        if (passwordHash == null || passwordHash.isBlank()
                || UserAccountStates.LEGACY_DEACTIVATED_HASH.equals(passwordHash)) {
            return false;
        }
        if (user.getEmail() == null || !user.getEmail().equalsIgnoreCase(email)) {
            return false;
        }
        return policyService.isEmailVerified(user);
    }

    private UserDO requireEligibleUser(String email) {
        String target = normalizeEmail(email);
        if (target == null) {
            throw new BizException(ErrorCode.PARAM_INVALID);
        }
        UserDO user = userDao.findActiveByEmail(target);
        if (user == null || !canSelfReset(user, target)) {
            throw new BizException(ErrorCode.PASSWORD_RESET_NOT_ALLOWED);
        }
        return user;
    }

    private void validateNewPassword(String newPassword) {
        if (newPassword == null || newPassword.isBlank()) {
            throw BizException.keyed(ErrorCode.PARAM_INVALID, "user.new_password_required", null,
                    "新密码不能为空");
        }
        if (newPassword.length() < UserService.MIN_PASSWORD_LENGTH) {
            throw BizException.keyed(ErrorCode.PARAM_INVALID, "user.new_password_too_short",
                    new Object[]{UserService.MIN_PASSWORD_LENGTH},
                    "新密码至少 " + UserService.MIN_PASSWORD_LENGTH + " 位");
        }
    }

    private void requireVerificationEnabled() {
        if (!policyService.verificationEnabled()) {
            throw new BizException(ErrorCode.PASSWORD_RESET_DISABLED);
        }
    }

    /**
     * 普通密码登录关闭时，普通找回的全部入口（含管理员联系方式）一并拒绝；
     * 该判断先于账号查询，避免在关闭期间下发账号信息、发信或签发凭据。
     */
    private void requirePasswordLoginAllowed() {
        if (platformAuthConfigService != null && !platformAuthConfigService.allowPasswordLogin()) {
            throw new BizException(ErrorCode.FEDERATION_PASSWORD_LOGIN_DISABLED);
        }
    }

    private long resetGeneration() {
        return platformAuthConfigService == null ? 0L : platformAuthConfigService.lockPasswordResetGeneration();
    }

    private String bindGeneration(long generation, String token, long issuedAt) {
        redisManager.set(generationKey(token), generation, 86400);
        redisManager.set(generationKey(token) + ":issued", issuedAt, 86400);
        return token;
    }

    private java.util.Date issuedAt(String token) {
        Number issued = token == null ? null : redisManager.get(generationKey(token) + ":issued");
        return issued == null ? null : new java.util.Date(issued.longValue());
    }

    private String requireGeneration(long generation, String token, Long userId) {
        java.util.Date issued = issuedAt(token);
        if (directoryLifecycleService != null
                && (directoryLifecycleService.isSuspended(userId)
                    || directoryLifecycleService.revoked(userId, issued))) {
            throw new BizException(ErrorCode.EMAIL_VERIFICATION_PROOF_INVALID);
        }
        Number issuedGeneration = token == null ? null : redisManager.get(generationKey(token));
        // Generation zero accepts pre-upgrade tokens until the first policy closure.
        if ((issuedGeneration == null && generation == 0)
                || (issuedGeneration != null && issuedGeneration.longValue() == generation)) {
            return token;
        }
        throw new BizException(ErrorCode.EMAIL_VERIFICATION_PROOF_INVALID);
    }

    private String generationKey(String token) {
        try {
            byte[] digest = java.security.MessageDigest.getInstance("SHA-256")
                    .digest(token.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            return "aw:password-reset:generation:" + java.util.HexFormat.of().formatHex(digest);
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private void enforceLookupRateLimits(String email, String ip) {
        String emailKey = LOOKUP_EMAIL_KEY_PREFIX + email.toLowerCase(Locale.ROOT);
        if (redisManager.exIncrBy(emailKey, 1, 3600) > LOOKUP_EMAIL_LIMIT_PER_HOUR) {
            throw new BizException(ErrorCode.RATE_LIMITED);
        }
        if (ip != null && !ip.isBlank()
                && redisManager.exIncrBy(LOOKUP_IP_KEY_PREFIX + ip, 1, 3600) > LOOKUP_IP_LIMIT_PER_HOUR) {
            throw new BizException(ErrorCode.RATE_LIMITED);
        }
    }

    /** 发信地址与凭据邮箱以服务端记录为准，不使用前端传入的大小写或空格。 */
    private String serverEmail(UserDO user) {
        return user.getEmail().trim();
    }

    private String normalizeEmail(String email) {
        if (email == null) {
            return null;
        }
        String trimmed = email.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
