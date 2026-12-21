package com.aliyun.autowonder.auth.federation;

import com.aliyun.autowonder.auth.federation.dto.PlatformAuthConfigVO;
import com.aliyun.autowonder.auth.federation.dto.SsoLoginConfigVO;
import com.aliyun.autowonder.auth.federation.dto.UpdatePlatformAuthConfigRequest;
import com.aliyun.autowonder.common.error.BizException;
import com.aliyun.autowonder.common.error.ErrorCode;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 平台级认证配置：公开注册开关与全平台唯一的默认 SSO 连接。
 * 默认连接只存一个 ID，连接列表中的 defaultLogin 由该 ID 派生，避免同一条连接各自维护默认标记。
 */
@Service
public class PlatformAuthConfigService {
    static final int ENABLED = 1;

    private final PlatformAuthConfigDao configDao;
    private final FederationConnectionDao connectionDao;
    private final FederationIdpDao idpDao;

    public PlatformAuthConfigService(PlatformAuthConfigDao configDao,
                                     FederationConnectionDao connectionDao,
                                     FederationIdpDao idpDao) {
        this.configDao = configDao;
        this.connectionDao = connectionDao;
        this.idpDao = idpDao;
    }

    /** 配置记录缺失时按注册开放处理，避免新装平台被误锁在注册入口外。 */
    public boolean registrationEnabled() {
        PlatformAuthConfigDO config = configDao.find();
        return config == null || !Integer.valueOf(0).equals(config.getRegistrationEnabled());
    }

    public Long defaultProviderId() {
        PlatformAuthConfigDO config = configDao.find();
        return config == null ? null : config.getDefaultProviderId();
    }

    /** 记录缺失或列值为空时按允许处理，保持升级前的密码登录行为。 */
    public boolean allowPasswordLogin() {
        PlatformAuthConfigDO config = configDao.find();
        return config == null || !Integer.valueOf(0).equals(config.getAllowPasswordLogin());
    }

    public boolean autoRedirectEnabled() {
        PlatformAuthConfigDO config = configDao.find();
        return config != null && Integer.valueOf(ENABLED).equals(config.getAutoRedirectEnabled());
    }

    public boolean isDefaultProvider(Long providerId) {
        return providerId != null && providerId.equals(defaultProviderId());
    }

    public PlatformAuthConfigVO current() {
        return toVO(configDao.find());
    }

    /**
     * 登录页公开配置：一次快照读取后组装，避免并发保存时把不同版本的开关拼在一起。
     */
    public SsoLoginConfigVO publicConfig() {
        PlatformAuthConfigDO config = configDao.find();
        SsoLoginConfigVO vo = new SsoLoginConfigVO();
        vo.setRegistrationEnabled(config == null || !Integer.valueOf(0).equals(config.getRegistrationEnabled()));
        vo.setAllowPasswordLogin(config == null || !Integer.valueOf(0).equals(config.getAllowPasswordLogin()));
        vo.setAutoRedirectEnabled(config != null && Integer.valueOf(ENABLED).equals(config.getAutoRedirectEnabled()));
        vo.setDefaultProviderId(config == null ? null : config.getDefaultProviderId());
        return vo;
    }

    @Transactional
    public PlatformAuthConfigVO update(UpdatePlatformAuthConfigRequest request) {
        PlatformAuthConfigDO config = lockOrCreate();
        if (request != null && request.getExpectedVersion() != null
                && !request.getExpectedVersion().equals(config.getVersion() == null ? 0L : config.getVersion())) {
            throw new BizException(ErrorCode.CONFLICT);
        }
        boolean wasPasswordLoginAllowed = !Integer.valueOf(0).equals(config.getAllowPasswordLogin());
        if (request != null && request.getRegistrationEnabled() != null) {
            config.setRegistrationEnabled(request.getRegistrationEnabled() ? 1 : 0);
        }
        if (request != null) {
            if (request.getAllowPasswordLogin() != null) {
                config.setAllowPasswordLogin(request.getAllowPasswordLogin() ? 1 : 0);
            }
            if (request.getAutoRedirectEnabled() != null) {
                config.setAutoRedirectEnabled(request.getAutoRedirectEnabled() ? 1 : 0);
            }
            if (Boolean.TRUE.equals(request.getClearDefaultProvider())) {
                config.setDefaultProviderId(null);
            } else if (request.getDefaultProviderId() != null) {
                requireUsableForDefault(request.getDefaultProviderId());
                config.setDefaultProviderId(request.getDefaultProviderId());
            }
        }
        // 自动跳转必须指向一个已启用且可发起浏览器认证的连接；关闭跳转时允许保留默认连接。
        // 仅在本次开启跳转、或跳转已开启但改动默认连接时校验，无关字段的保存不被历史悬空引用阻塞。
        boolean redirectToggledOn = request != null && Boolean.TRUE.equals(request.getAutoRedirectEnabled());
        boolean defaultTouched = request != null
                && (Boolean.TRUE.equals(request.getClearDefaultProvider())
                    || request.getDefaultProviderId() != null);
        if ((redirectToggledOn || defaultTouched)
                && Integer.valueOf(ENABLED).equals(config.getAutoRedirectEnabled())) {
            if (config.getDefaultProviderId() == null) {
                throw new BizException(ErrorCode.FEDERATION_AUTO_REDIRECT_REQUIRES_DEFAULT);
            }
            requireUsableForDefault(config.getDefaultProviderId());
        }
        // 关闭普通密码登录前必须至少保留一条可用的企业登录路径，否则全员（含平台管理员）都无法进入。
        // 平台管理员另有独立救援入口（/api/auth/emergency/login-policy）可用本地密码回滚策略，
        // 但该入口限流并审计，不应成为日常密码登录入口，因此这里仍要求保留企业登录路径。
        if (request != null && Boolean.FALSE.equals(request.getAllowPasswordLogin())
                && wasPasswordLoginAllowed
                && !FederationLoginPaths.hasUsable(connectionDao, idpDao, null, null)) {
            throw new BizException(ErrorCode.FEDERATION_PASSWORD_LOGIN_REQUIRES_LOGIN_PATH);
        }
        if (wasPasswordLoginAllowed && Integer.valueOf(0).equals(config.getAllowPasswordLogin())) {
            config.setPasswordResetGeneration(resetGeneration(config) + 1);
        }
        configDao.update(config);
        return toVO(configDao.find());
    }

    /** 设为唯一默认连接：连接与其 IdP 都必须启用，否则登录页不会自动发起。 */
    @Transactional
    public PlatformAuthConfigVO setDefaultProvider(Long providerId) {
        PlatformAuthConfigDO config = lockOrCreate();
        requireUsableForDefault(providerId);
        config.setDefaultProviderId(providerId);
        configDao.update(config);
        return toVO(configDao.find());
    }

    /** 删除连接时清除悬空引用；停用连接保留引用，重新启用后恢复自动发起。 */
    @Transactional
    public void clearDefaultProviderIfMatches(Long providerId) {
        if (providerId == null) {
            return;
        }
        PlatformAuthConfigDO config = lockOrCreate();
        if (!providerId.equals(config.getDefaultProviderId())) {
            return;
        }
        config.setDefaultProviderId(null);
        config.setAutoRedirectEnabled(0);
        configDao.update(config);
    }

    /** Call within the reset transaction so policy closure and password writes share the row lock. */
    public long lockPasswordResetGeneration() {
        PlatformAuthConfigDO config = lockOrCreate();
        if (Integer.valueOf(0).equals(config.getAllowPasswordLogin())) {
            throw new BizException(ErrorCode.FEDERATION_PASSWORD_LOGIN_DISABLED);
        }
        return resetGeneration(config);
    }

    private long resetGeneration(PlatformAuthConfigDO config) {
        return config.getPasswordResetGeneration() == null ? 0L : config.getPasswordResetGeneration();
    }

    @Transactional
    public void disableAutoRedirectIfDefault(Long providerId) {
        PlatformAuthConfigDO config = lockOrCreate();
        if (providerId != null && providerId.equals(config.getDefaultProviderId())
                && Integer.valueOf(ENABLED).equals(config.getAutoRedirectEnabled())) {
            config.setAutoRedirectEnabled(0);
            configDao.update(config);
        }
    }

    /** Serialize every login-path mutation before its first consistent read. */
    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.MANDATORY)
    public void lockLoginConfiguration() {
        lockOrCreate();
    }

    private PlatformAuthConfigDO lockOrCreate() {
        PlatformAuthConfigDO config = configDao.lock();
        if (config != null) {
            return config;
        }
        PlatformAuthConfigDO created = new PlatformAuthConfigDO();
        created.setId(PlatformAuthConfigDO.SINGLETON_ID);
        created.setRegistrationEnabled(1);
        created.setPasswordResetGeneration(0L);
        created.setVersion(0L);
        created.setAllowPasswordLogin(1);
        created.setAutoRedirectEnabled(0);
        created.setDefaultProviderId(null);
        try {
            configDao.insert(created);
        } catch (DuplicateKeyException e) {
            // 并发首次写入：另一事务已建行，重新加锁读回即可。
            PlatformAuthConfigDO raced = configDao.lock();
            if (raced == null) {
                throw e;
            }
            return raced;
        }
        return created;
    }

    private void requireUsableForDefault(Long providerId) {
        if (providerId == null) {
            throw paramInvalid("federation.default_login_required", "默认登录连接不能为空");
        }
        FederationConnectionDO connection = connectionDao.findById(providerId);
        if (connection == null) {
            throw new BizException(ErrorCode.FEDERATION_CONNECTION_NOT_FOUND);
        }
        FederationProtocol protocol = FederationProtocol.parse(connection.getProtocol());
        if (protocol == null || !protocol.browserRedirect()) {
            throw new BizException(ErrorCode.FEDERATION_CONFIG_INVALID);
        }
        FederationIdpDO idp = idpDao.findById(connection.getIdpId());
        if (!Integer.valueOf(ENABLED).equals(connection.getEnabled())
                || idp == null || !Integer.valueOf(ENABLED).equals(idp.getEnabled())) {
            throw paramInvalid("federation.default_login_requires_enabled",
                    "默认登录连接及其身份提供方必须处于启用状态");
        }
    }

    private BizException paramInvalid(String messageKey, String diagnostic) {
        return BizException.keyed(ErrorCode.PARAM_INVALID, messageKey, null, diagnostic);
    }

    private static PlatformAuthConfigVO toVO(PlatformAuthConfigDO config) {
        PlatformAuthConfigVO vo = new PlatformAuthConfigVO();
        vo.setVersion(config == null || config.getVersion() == null ? 0L : config.getVersion());
        vo.setRegistrationEnabled(config == null || !Integer.valueOf(0).equals(config.getRegistrationEnabled()));
        vo.setAllowPasswordLogin(config == null || !Integer.valueOf(0).equals(config.getAllowPasswordLogin()));
        vo.setAutoRedirectEnabled(config != null && Integer.valueOf(ENABLED).equals(config.getAutoRedirectEnabled()));
        vo.setDefaultProviderId(config == null ? null : config.getDefaultProviderId());
        return vo;
    }
}
