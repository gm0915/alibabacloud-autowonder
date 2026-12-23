package com.aliyun.autowonder.auth.federation;

import com.aliyun.autowonder.auth.directory.DirectorySourceDao;
import com.aliyun.autowonder.auth.federation.dto.CreateConnectionRequest;
import com.aliyun.autowonder.auth.federation.dto.CreateIdpRequest;
import com.aliyun.autowonder.auth.federation.dto.FederationConnectionVO;
import com.aliyun.autowonder.auth.federation.dto.FederationIdpVO;
import com.aliyun.autowonder.auth.federation.dto.FederationOverviewVO;
import com.aliyun.autowonder.auth.federation.dto.SsoProviderVO;
import com.aliyun.autowonder.auth.federation.dto.UpdateConnectionRequest;
import com.aliyun.autowonder.auth.federation.dto.UpdateIdpRequest;
import com.aliyun.autowonder.common.error.BizException;
import com.aliyun.autowonder.common.error.ErrorCode;
import com.aliyun.autowonder.security.crypto.SecretCrypto;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 连接注册表：既是登录/绑定流程读取连接配置的唯一入口（含密钥解密），
 * 也是平台管理员的配置 CRUD 入口。协议分支只存在于适配器，本类不识别厂商。
 */
@Service
public class FederationRegistryService {
    private static final int ENABLED = 1;
    private static final int DISABLED = 0;
    private static final int MAX_NAME_LENGTH = 64;
    private static final int MAX_CLAIM_LENGTH = 128;

    private final FederationIdpDao idpDao;
    private final FederationConnectionDao connectionDao;
    private final FederatedIdentityDao identityDao;
    private final DirectorySourceDao directorySourceDao;
    private final SecretCrypto secretCrypto;
    private final List<FederationProtocolAdapter> adapters;
    private final PlatformAuthConfigService authConfigService;

    public FederationRegistryService(FederationIdpDao idpDao, FederationConnectionDao connectionDao,
                                     FederatedIdentityDao identityDao, DirectorySourceDao directorySourceDao,
                                     SecretCrypto secretCrypto,
                                     List<FederationProtocolAdapter> adapters,
                                     PlatformAuthConfigService authConfigService) {
        this.idpDao = idpDao;
        this.connectionDao = connectionDao;
        this.identityDao = identityDao;
        this.directorySourceDao = directorySourceDao;
        this.secretCrypto = secretCrypto;
        this.adapters = adapters;
        this.authConfigService = authConfigService;
    }

    public FederationProtocolAdapter adapterFor(FederationProtocol protocol) {
        if (protocol != null) {
            for (FederationProtocolAdapter adapter : adapters) {
                if (adapter.protocol() == protocol) {
                    return adapter;
                }
            }
        }
        throw BizException.keyed(ErrorCode.FEDERATION_CONFIG_INVALID,
                ErrorCode.FEDERATION_CONFIG_INVALID.getMessageKey(), null,
                "no adapter registered for protocol " + protocol);
    }

    /** 登录页入口列表：只返回「连接启用且所属 IdP 也启用」的连接。 */
    public List<SsoProviderVO> listLoginProviders() {
        Map<Long, FederationIdpDO> idps = new HashMap<>();
        for (FederationIdpDO idp : idpDao.listAll()) {
            idps.put(idp.getId(), idp);
        }
        List<SsoProviderVO> providers = new ArrayList<>();
        for (FederationConnectionDO connection : connectionDao.listByEnabled(ENABLED)) {
            FederationIdpDO idp = idps.get(connection.getIdpId());
            if (idp == null || !Integer.valueOf(ENABLED).equals(idp.getEnabled())) {
                continue;
            }
            SsoProviderVO vo = new SsoProviderVO();
            vo.setProviderId(connection.getId());
            vo.setName(connection.getName());
            vo.setProtocol(connection.getProtocol());
            vo.setIdpName(idp.getName());
            providers.add(vo);
        }
        return providers;
    }

    /** 登录/回调入口：连接或其 IdP 任一未启用都按「不存在」处理，避免探测配置状态。 */
    public FederationConnectionDO requireEnabledConnection(Long providerId) {
        FederationConnectionDO connection = requireEnabledConnectionState(providerId);
        if (connection.getClientSecret() != null) {
            connection.setClientSecret(secretCrypto.decrypt(connection.getClientSecret()));
        }
        return connection;
    }

    /**
     * 仅校验连接与所属 IdP 的启用态，返回未解密的原始行。
     * 供会话换发等不需要 IdP 凭证的步骤复检：停用后未完成的登录/绑定立即失效。
     */
    public FederationConnectionDO requireEnabledConnectionState(Long providerId) {
        FederationConnectionDO connection = requireConnectionRow(providerId);
        FederationIdpDO idp = idpDao.findById(connection.getIdpId());
        if (!Integer.valueOf(ENABLED).equals(connection.getEnabled())
                || idp == null || !Integer.valueOf(ENABLED).equals(idp.getEnabled())) {
            throw new BizException(ErrorCode.FEDERATION_CONNECTION_NOT_FOUND);
        }
        return connection;
    }

    /** 适配器入口：不做启用态校验，解密密钥供协议校验使用。 */
    public FederationConnectionDO requireConnection(Long providerId) {
        FederationConnectionDO connection = requireConnectionRow(providerId);
        if (connection.getClientSecret() != null) {
            connection.setClientSecret(secretCrypto.decrypt(connection.getClientSecret()));
        }
        return connection;
    }

    /** 读取原始行：clientSecret 保持密文，由调用方决定是否解密，避免回写时把明文落库。 */
    private FederationConnectionDO requireConnectionRow(Long providerId) {
        if (providerId == null) {
            throw BizException.keyed(ErrorCode.PARAM_INVALID, "federation.provider_required", null,
                    "providerId 不能为空");
        }
        FederationConnectionDO connection = connectionDao.findById(providerId);
        if (connection == null) {
            throw new BizException(ErrorCode.FEDERATION_CONNECTION_NOT_FOUND);
        }
        return connection;
    }

    public List<FederationIdpVO> listIdps() {
        List<FederationIdpVO> result = new ArrayList<>();
        for (FederationIdpDO idp : idpDao.listAll()) {
            result.add(toIdpVO(idp));
        }
        return result;
    }

    public FederationIdpVO createIdp(CreateIdpRequest request, Long operatorId) {
        String name = requireName(request == null ? null : request.getName(), "federation.idp_name_required");
        FederationIdpDO idp = new FederationIdpDO();
        idp.setName(name);
        idp.setDescription(request.getDescription());
        idp.setEnabled(ENABLED);
        idp.setCreatedBy(operatorId);
        idpDao.insert(idp);
        return toIdpVO(idpDao.findById(idp.getId()));
    }

    @Transactional
    public FederationIdpVO updateIdp(Long id, UpdateIdpRequest request) {
        authConfigService.lockLoginConfiguration();
        FederationIdpDO idp = requireIdp(id);
        boolean disablingIdp = request != null && request.getEnabled() != null
                && normalizeEnabled(request.getEnabled()) == DISABLED;
        boolean hadUsableLoginPath = disablingIdp && hasUsableLoginPath();
        if (request != null && request.getName() != null) {
            idp.setName(requireName(request.getName(), "federation.idp_name_required"));
            idp.setDescription(request.getDescription());
        }
        if (request != null && request.getEnabled() != null) {
            idp.setEnabled(normalizeEnabled(request.getEnabled()));
        }
        if (disablingIdp) {
            requireLoginPathRemainsAfterRemoving(hadUsableLoginPath, null, idp.getId());
            for (FederationConnectionDO connection : connectionDao.listAll()) {
                if (idp.getId().equals(connection.getIdpId())) {
                    authConfigService.disableAutoRedirectIfDefault(connection.getId());
                }
            }
        }
        idpDao.update(idp);
        return toIdpVO(idpDao.findById(id));
    }

    @Transactional
    public void deleteIdp(Long id) {
        authConfigService.lockLoginConfiguration();
        requireIdp(id);
        if (connectionDao.countByIdp(id) > 0) {
            throw new BizException(ErrorCode.FEDERATION_IDP_IN_USE);
        }
        idpDao.deleteById(id);
    }

    public List<FederationConnectionVO> listConnections() {
        Map<Long, FederationIdpDO> idps = new HashMap<>();
        for (FederationIdpDO idp : idpDao.listAll()) {
            idps.put(idp.getId(), idp);
        }
        Long defaultProviderId = authConfigService.defaultProviderId();
        List<FederationConnectionVO> result = new ArrayList<>();
        for (FederationConnectionDO connection : connectionDao.listAll()) {
            result.add(toConnectionVO(connection, idps.get(connection.getIdpId()), defaultProviderId));
        }
        return result;
    }

    /**
     * 普通用户可读的 SSO 概览：白名单字段投影，只含名称/协议/启用态与「是否已配置密钥」，
     * 不回显端点、证书、声明映射、客户端 ID、密钥掩码等管理面信息。
     */
    public FederationOverviewVO overview() {
        Map<Long, FederationIdpDO> idps = new HashMap<>();
        List<FederationOverviewVO.Idp> idpSummaries = new ArrayList<>();
        for (FederationIdpDO idp : idpDao.listAll()) {
            idps.put(idp.getId(), idp);
            FederationOverviewVO.Idp summary = new FederationOverviewVO.Idp();
            summary.setId(idp.getId());
            summary.setName(idp.getName());
            summary.setEnabled(idp.getEnabled());
            idpSummaries.add(summary);
        }
        List<FederationOverviewVO.Connection> connectionSummaries = new ArrayList<>();
        for (FederationConnectionDO connection : connectionDao.listAll()) {
            FederationIdpDO idp = idps.get(connection.getIdpId());
            FederationOverviewVO.Connection summary = new FederationOverviewVO.Connection();
            summary.setId(connection.getId());
            summary.setIdpId(connection.getIdpId());
            summary.setIdpName(idp == null ? null : idp.getName());
            summary.setName(connection.getName());
            summary.setProtocol(connection.getProtocol());
            summary.setEnabled(connection.getEnabled());
            summary.setClientSecretConfigured(connection.getClientSecret() != null
                    && !connection.getClientSecret().isBlank());
            connectionSummaries.add(summary);
        }
        FederationOverviewVO overview = new FederationOverviewVO();
        overview.setIdps(idpSummaries);
        overview.setConnections(connectionSummaries);
        return overview;
    }

    /** Reserve an immutable provider ID for SP-first setup; disabled drafts never become login entries. */
    @Transactional
    public FederationConnectionVO reserveConnection(CreateConnectionRequest request) {
        if (request == null) throw new BizException(ErrorCode.PARAM_INVALID);
        FederationIdpDO idp = requireIdp(request.getIdpId());
        FederationProtocol protocol = parseProtocol(request.getProtocol());
        FederationConnectionDO connection = new FederationConnectionDO();
        connection.setIdpId(idp.getId());
        connection.setName(requireUniqueName(request.getName(), null));
        connection.setProtocol(protocol.name());
        connection.setAuthenticationVersion(1L);
        connection.setTestedVersion(0L);
        connection.setVerificationRequired(1);
        connection.setEnabled(DISABLED);
        // Legacy DDL declares issuer NOT NULL; an empty draft value never reaches protocol processing.
        connection.setIssuer("");
        connection.setProtocolConfig(FederationProtocolSettings.serialize(java.util.Map.of("strictIssuer", "true")));
        connection.setAutoProvision(0);
        connection.setBindExistingByUsername(0);
        connection.setSortOrder(0);
        connectionDao.insert(connection);
        connectionDao.recordAudit(connection.getId(),
                com.aliyun.autowonder.context.AutoWonderContext.get().getUserId(),
                "CONNECTION_CREATED", authenticationVersion(connection));
        return toConnectionVO(connectionDao.findById(connection.getId()), idp, authConfigService.defaultProviderId());
    }

    @Transactional
    public FederationConnectionVO createConnection(CreateConnectionRequest request) {
        if (request == null) {
            throw BizException.keyed(ErrorCode.PARAM_INVALID, "federation.provider_required", null,
                    "请求不能为空");
        }
        FederationIdpDO idp = requireIdp(request.getIdpId());
        FederationProtocol protocol = parseProtocol(request.getProtocol());
        FederationConnectionDO connection = new FederationConnectionDO();
        connection.setIdpId(idp.getId());
        connection.setProtocol(protocol.name());
        connection.setAuthenticationVersion(1L);
        connection.setTestedVersion(0L);
        connection.setVerificationRequired(1);
        connection.setName(requireUniqueName(request.getName(), null));
        if (request.getEnabled() != null && normalizeEnabled(request.getEnabled()) == ENABLED) {
            throw loginTestRequired();
        }
        connection.setEnabled(DISABLED);
        connection.setIssuer(trimToNull(request.getIssuer()));
        connection.setSamlSsoUrl(trimToNull(request.getSamlSsoUrl()));
        connection.setSamlCert(trimToNull(request.getSamlCert()));
        connection.setOidcAuthorizeUrl(trimToNull(request.getOidcAuthorizeUrl()));
        connection.setOidcTokenUrl(trimToNull(request.getOidcTokenUrl()));
        connection.setOidcJwksUrl(trimToNull(request.getOidcJwksUrl()));
        connection.setClientId(trimToNull(request.getClientId()));
        java.util.Map<String, String> settings = new java.util.LinkedHashMap<>();
        if (request.getProtocolConfig() != null) {
            settings.putAll(request.getProtocolConfig());
        }
        settings.put("strictIssuer", "true");
        connection.setProtocolConfig(FederationProtocolSettings.serialize(settings));
        connection.setScopes(trimToNull(request.getScopes()));
        connection.setSubjectClaim(trimToNull(request.getSubjectClaim()));
        connection.setNameClaim(trimToNull(request.getNameClaim()));
        connection.setEmailClaim(trimToNull(request.getEmailClaim()));
        // 新连接默认跟随用户标识声明；既有连接行不会被重写，升级后仍保持原映射或随机用户名行为。
        String usernameClaim = requireClaimName(request.getUsernameClaim());
        connection.setUsernameClaim(usernameClaim == null
                ? defaultUsernameClaim(protocol, connection.getSubjectClaim())
                : usernameClaim);
        connection.setFeishuUserIdClaim(requireClaimName(request.getFeishuUserIdClaim()));
        connection.setAutoProvision(normalizeAutoProvision(request.getAutoProvision()));
        connection.setBindExistingByUsername(normalizeBindExisting(request.getBindExistingByUsername()));
        connection.setAllowedTenants(trimToNull(request.getAllowedTenants()));
        connection.setSortOrder(request.getSortOrder() == null ? 0 : request.getSortOrder());
        String clientSecret = requireClientSecret(request.getClientSecret(), protocol);
        connection.setClientSecret(clientSecret == null ? null : secretCrypto.encrypt(clientSecret));
        requireCompleteConfig(connection, protocol);
        connectionDao.insert(connection);
        connectionDao.recordAudit(connection.getId(),
                com.aliyun.autowonder.context.AutoWonderContext.get().getUserId(),
                "CONNECTION_CREATED", authenticationVersion(connection));
        if (Boolean.TRUE.equals(request.getDefaultLogin())) {
            if (!Integer.valueOf(ENABLED).equals(connection.getEnabled())) {
                throw paramInvalid("federation.default_login_requires_enabled",
                        "默认登录连接及其身份提供方必须处于启用状态");
            }
            authConfigService.setDefaultProvider(connection.getId());
        }
        return toConnectionVO(connectionDao.findById(connection.getId()), idp, authConfigService.defaultProviderId());
    }

    @Transactional
    public FederationConnectionVO updateConnection(Long id, UpdateConnectionRequest request) {
        authConfigService.lockLoginConfiguration();
        // 必须读原始密文行：若先解密再由 update 回写，未改密钥的更新会把明文落库。
        FederationConnectionDO connection = requireConnectionRow(id);
        Long defaultProviderId = authConfigService.defaultProviderId();
        if (request == null) {
            return toConnectionVO(connection, idpDao.findById(connection.getIdpId()), defaultProviderId);
        }
        if (request.getExpectedVersion() != null
                && !request.getExpectedVersion().equals(connection.getVersion() == null ? 0L : connection.getVersion())) {
            throw new BizException(ErrorCode.CONFLICT);
        }
        boolean authenticationChanged = authenticationChanged(connection, request);
        boolean clearingSecret = Boolean.TRUE.equals(request.getClearClientSecret());
        if (clearingSecret && request.getClientSecret() != null && !request.getClientSecret().isBlank()) {
            throw new BizException(ErrorCode.PARAM_INVALID);
        }
        boolean disablingConnection = authenticationChanged || clearingSecret || (request.getEnabled() != null
                && normalizeEnabled(request.getEnabled()) == DISABLED);
        boolean hadUsableLoginPath = disablingConnection && hasUsableLoginPath();
        if (request.getName() != null) {
            connection.setName(requireUniqueName(request.getName(), id));
        }
        if (request.getEnabled() != null) {
            connection.setEnabled(normalizeEnabled(request.getEnabled()));
        }
        connection.setIssuer(overwrite(connection.getIssuer(), request.getIssuer()));
        connection.setSamlSsoUrl(overwrite(connection.getSamlSsoUrl(), request.getSamlSsoUrl()));
        connection.setSamlCert(overwrite(connection.getSamlCert(), request.getSamlCert()));
        connection.setOidcAuthorizeUrl(overwrite(connection.getOidcAuthorizeUrl(), request.getOidcAuthorizeUrl()));
        connection.setOidcTokenUrl(overwrite(connection.getOidcTokenUrl(), request.getOidcTokenUrl()));
        connection.setOidcJwksUrl(overwrite(connection.getOidcJwksUrl(), request.getOidcJwksUrl()));
        connection.setClientId(overwrite(connection.getClientId(), request.getClientId()));
        if (request.getProtocolConfig() != null) {
            if ("true".equals(FederationProtocolSettings.get(connection, "strictIssuer", "false"))
                    && request.getProtocolConfig().containsKey("strictIssuer")
                    && !"true".equals(request.getProtocolConfig().get("strictIssuer"))) {
                throw FederationProtocolSettings.invalid("new connections cannot downgrade issuer or endpoint validation");
            }
            java.util.Map<String, String> settings = new java.util.LinkedHashMap<>(FederationProtocolSettings.read(connection));
            settings.putAll(request.getProtocolConfig());
            connection.setProtocolConfig(FederationProtocolSettings.serialize(settings));
        }
        connection.setScopes(overwrite(connection.getScopes(), request.getScopes()));
        connection.setSubjectClaim(overwrite(connection.getSubjectClaim(), request.getSubjectClaim()));
        connection.setNameClaim(overwrite(connection.getNameClaim(), request.getNameClaim()));
        connection.setEmailClaim(overwrite(connection.getEmailClaim(), request.getEmailClaim()));
        connection.setUsernameClaim(overwriteClaimName(connection.getUsernameClaim(),
                request.getUsernameClaim()));
        connection.setFeishuUserIdClaim(overwriteClaimName(connection.getFeishuUserIdClaim(),
                request.getFeishuUserIdClaim()));
        if (request.getAutoProvision() != null) {
            connection.setAutoProvision(normalizeAutoProvision(request.getAutoProvision()));
        }
        if (request.getBindExistingByUsername() != null) {
            connection.setBindExistingByUsername(normalizeBindExisting(request.getBindExistingByUsername()));
        }
        connection.setAllowedTenants(overwrite(connection.getAllowedTenants(), request.getAllowedTenants()));
        if (request.getSortOrder() != null) {
            connection.setSortOrder(request.getSortOrder());
        }
        if (request.getClientSecret() != null && !request.getClientSecret().isBlank()) {
            connection.setClientSecret(secretCrypto.encrypt(request.getClientSecret().trim()));
        }
        if (authenticationChanged || clearingSecret) {
            connection.setAuthenticationVersion(authenticationVersion(connection) + 1);
            connection.setVerificationRequired(1);
            connection.setTestedVersion(null);
            connection.setEnabled(DISABLED);
        }
        if (Integer.valueOf(ENABLED).equals(request.getEnabled())
                && (Integer.valueOf(1).equals(connection.getVerificationRequired()))
                && (authenticationChanged || !java.util.Objects.equals(connection.getTestedVersion(), connection.getAuthenticationVersion()))) {
            throw loginTestRequired();
        }
        if (Integer.valueOf(ENABLED).equals(request.getEnabled())
                && "OIDC".equals(connection.getProtocol())) {
            requireClientSecret(connection.getClientSecret(), FederationProtocol.OIDC);
        }
        if (clearingSecret) {
            connection.setClientSecret(null);
            connection.setEnabled(DISABLED);
        } else {
            requireCompleteConfig(connection, parseProtocol(connection.getProtocol()));
        }
        boolean wasDefault = id.equals(defaultProviderId);
        boolean wantsDefault = Boolean.TRUE.equals(request.getDefaultLogin());
        // 已生效的默认连接允许随连接一起停用并保留引用；只有「新设为默认」才要求启用态。
        if (wantsDefault && !wasDefault && !Integer.valueOf(ENABLED).equals(connection.getEnabled())) {
            throw paramInvalid("federation.default_login_requires_enabled",
                    "默认登录连接及其身份提供方必须处于启用状态");
        }
        if (disablingConnection) {
            requireLoginPathRemainsAfterRemoving(hadUsableLoginPath, id, null);
            authConfigService.disableAutoRedirectIfDefault(id);
        }
        if (request.getExpectedVersion() != null) {
            connection.setVersion(request.getExpectedVersion());
            if (connectionDao.updateVersioned(connection) != 1) {
                throw new BizException(ErrorCode.CONFLICT);
            }
        } else {
            connectionDao.update(connection);
        }
        if (clearingSecret || Boolean.FALSE.equals(request.getDefaultLogin())) {
            authConfigService.clearDefaultProviderIfMatches(id);
        } else if (wantsDefault && !wasDefault) {
            // 已是默认连接时保持原引用：允许随连接停用而保留，重新启用后恢复自动发起。
            authConfigService.setDefaultProvider(id);
        }
        connectionDao.recordAudit(id, com.aliyun.autowonder.context.AutoWonderContext.get().getUserId(),
                clearingSecret ? "CLIENT_SECRET_REVOKED" : "CONNECTION_UPDATED", authenticationVersion(connection));
        return toConnectionVO(connectionDao.findById(id), idpDao.findById(connection.getIdpId()),
                authConfigService.defaultProviderId());
    }

    /** 删除类操作的审计快照；连接不存在时返回 null，且不解密密钥。 */
    public FederationConnectionVO snapshotConnection(Long id) {
        FederationConnectionDO connection = id == null ? null : connectionDao.findById(id);
        return connection == null ? null
                : toConnectionVO(connection, idpDao.findById(connection.getIdpId()),
                        authConfigService.defaultProviderId());
    }

    @Transactional
    public void deleteConnection(Long id) {
        authConfigService.lockLoginConfiguration();
        FederationConnectionDO connection = requireConnectionRow(id);
        if (identityDao.countByProvider(connection.getId()) > 0) {
            throw new BizException(ErrorCode.FEDERATION_CONNECTION_IN_USE);
        }
        // 目录来源通过 connection_id 关联连接（含停用来源），物理删除会留下悬空引用，必须显式解除。
        if (directorySourceDao.findByConnectionId(connection.getId()) != null) {
            throw new BizException(ErrorCode.FEDERATION_CONNECTION_LINKED_TO_DIRECTORY);
        }
        requireLoginPathRemainsAfterRemoving(hasUsableLoginPath(), id, null);
        connectionDao.deleteById(id);
        // 删除默认连接后清除引用，避免平台配置指向不存在的连接。
        authConfigService.clearDefaultProviderIfMatches(id);
    }

    private boolean hasUsableLoginPath() {
        return FederationLoginPaths.hasUsable(connectionDao, idpDao, null, null);
    }

    /**
     * 关闭密码登录后，停用/删除最后一条可用登录连接或其 IdP 会把平台锁死。
     * 仅在本次变更确实移除了一条当前可用路径时拒绝，历史零路径状态不阻塞无关运维操作。
     */
    private void requireLoginPathRemainsAfterRemoving(boolean hadUsablePathBefore,
                                                      Long excludingConnectionId, Long excludingIdpId) {
        if (authConfigService.allowPasswordLogin()) {
            return;
        }
        if (hadUsablePathBefore
                && !FederationLoginPaths.hasUsable(connectionDao, idpDao, excludingConnectionId, excludingIdpId)) {
            throw new BizException(ErrorCode.FEDERATION_PASSWORD_LOGIN_REQUIRES_LOGIN_PATH);
        }
    }

    // 连接级校验：按协议要求必填项，缺一不可，避免把半配置连接暴露到登录页。
    static void requireCompleteConfig(FederationConnectionDO connection, FederationProtocol protocol) {
        if (connection.getIssuer() == null || connection.getIssuer().isBlank()) {
            throw paramInvalid("federation.issuer_required", "issuer 不能为空");
        }
        // 按用户名绑定必须能取到用户名映射；否则开关永远不生效，属于不可解释的半配置。
        if (Integer.valueOf(1).equals(connection.getBindExistingByUsername())
                && (connection.getUsernameClaim() == null || connection.getUsernameClaim().isBlank())) {
            throw paramInvalid("federation.bind_existing_requires_username_claim",
                    "同名账号自动绑定需要同时配置用户名声明");
        }
        FederationProtocolSettings.validate(connection, protocol);
        if (protocol == FederationProtocol.SAML2) {
            if (connection.getSamlSsoUrl() == null || connection.getSamlSsoUrl().isBlank()
                    || connection.getSamlCert() == null || connection.getSamlCert().isBlank()) {
                throw paramInvalid("federation.saml_config_required", "SAML 连接缺少 SSO 地址或签名证书");
            }
        } else if (protocol == FederationProtocol.OIDC) {
            if (connection.getOidcAuthorizeUrl() == null || connection.getOidcAuthorizeUrl().isBlank()
                    || connection.getOidcTokenUrl() == null || connection.getOidcTokenUrl().isBlank()
                    || connection.getOidcJwksUrl() == null || connection.getOidcJwksUrl().isBlank()
                    || connection.getClientId() == null || connection.getClientId().isBlank()) {
                throw paramInvalid("federation.oidc_config_required", "OIDC 连接缺少必需端点或客户端 ID");
            }
        }
    }

    public FederationConnectionDO requireConnectionForTest(Long id) {
        FederationConnectionDO connection = requireConnectionRow(id);
        requireCompleteConfig(connection, parseProtocol(connection.getProtocol()));
        if (connection.getClientSecret() != null) {
            connection.setClientSecret(secretCrypto.decrypt(connection.getClientSecret()));
        }
        return connection;
    }

    @Transactional
    public void markLoginTested(Long id, Long expectedAuthenticationVersion) {
        markLoginTested(id, expectedAuthenticationVersion,
                com.aliyun.autowonder.context.AutoWonderContext.get().getUserId());
    }

    @Transactional
    public void markLoginTested(Long id, Long expectedAuthenticationVersion, Long administratorId) {
        if (expectedAuthenticationVersion == null
                || connectionDao.markLoginTested(id, expectedAuthenticationVersion) != 1) {
            throw new BizException(ErrorCode.CONFLICT);
        }
        connectionDao.recordAudit(id, administratorId, "LOGIN_TEST_SUCCEEDED", expectedAuthenticationVersion);
    }

    private static long authenticationVersion(FederationConnectionDO connection) {
        return connection.getAuthenticationVersion() == null ? 0L : connection.getAuthenticationVersion();
    }

    private static boolean authenticationChanged(FederationConnectionDO current, UpdateConnectionRequest update) {
        return changed(current.getIssuer(), update.getIssuer())
                || changed(current.getSamlSsoUrl(), update.getSamlSsoUrl())
                || changed(current.getSamlCert(), update.getSamlCert())
                || changed(current.getOidcAuthorizeUrl(), update.getOidcAuthorizeUrl())
                || changed(current.getOidcTokenUrl(), update.getOidcTokenUrl())
                || changed(current.getOidcJwksUrl(), update.getOidcJwksUrl())
                || changed(current.getClientId(), update.getClientId())
                || (update.getClientSecret() != null && !update.getClientSecret().isBlank())
                || changed(current.getScopes(), update.getScopes())
                || changed(current.getSubjectClaim(), update.getSubjectClaim())
                || changed(current.getUsernameClaim(), update.getUsernameClaim())
                || changed(current.getNameClaim(), update.getNameClaim())
                || changed(current.getEmailClaim(), update.getEmailClaim())
                || changed(current.getAllowedTenants(), update.getAllowedTenants())
                || changed(current.getFeishuUserIdClaim(), update.getFeishuUserIdClaim())
                || (update.getAutoProvision() != null && !java.util.Objects.equals(current.getAutoProvision(), update.getAutoProvision()))
                || (update.getBindExistingByUsername() != null && !java.util.Objects.equals(current.getBindExistingByUsername(), update.getBindExistingByUsername()))
                || (update.getProtocolConfig() != null && update.getProtocolConfig().entrySet().stream()
                    .anyMatch(entry -> !java.util.Objects.equals(FederationProtocolSettings.read(current).get(entry.getKey()), entry.getValue())));
    }

    private static boolean changed(String current, String update) {
        return update != null && !java.util.Objects.equals(current, update.trim().isEmpty() ? null : update.trim());
    }

    private static BizException loginTestRequired() {
        return BizException.keyed(ErrorCode.FEDERATION_CONFIG_INVALID, "federation.login_test_required", null,
                "Login test must succeed for the current authentication configuration before enabling it");
    }

    private String requireClientSecret(String clientSecret, FederationProtocol protocol) {
        if (protocol == FederationProtocol.OIDC && (clientSecret == null || clientSecret.isBlank())) {
            throw paramInvalid("federation.client_secret_required", "OIDC 连接必须提供客户端密钥");
        }
        return clientSecret == null ? null : trimToNull(clientSecret);
    }

    private FederationProtocol parseProtocol(String value) {
        FederationProtocol protocol = FederationProtocol.parse(value);
        if (protocol == null) {
            throw paramInvalid("federation.protocol_invalid", "不支持的联合登录协议: " + value);
        }
        return protocol;
    }

    private FederationIdpDO requireIdp(Long id) {
        if (id == null) {
            throw paramInvalid("federation.idp_required", "idpId 不能为空");
        }
        FederationIdpDO idp = idpDao.findById(id);
        if (idp == null) {
            throw new BizException(ErrorCode.FEDERATION_IDP_NOT_FOUND);
        }
        return idp;
    }

    private String requireUniqueName(String name, Long selfId) {
        String value = requireName(name, "federation.name_required");
        FederationConnectionDO existing = connectionDao.findByName(value);
        if (existing != null && !existing.getId().equals(selfId)) {
            throw new BizException(ErrorCode.FEDERATION_CONNECTION_NAME_CONFLICT);
        }
        return value;
    }

    private String requireName(String name, String messageKey) {
        String value = trimToNull(name);
        if (value == null) {
            throw paramInvalid(messageKey, "名称不能为空");
        }
        if (value.length() > MAX_NAME_LENGTH) {
            throw BizException.keyed(ErrorCode.PARAM_INVALID, "federation.name_too_long",
                    new Object[]{MAX_NAME_LENGTH}, "名称不能超过 " + MAX_NAME_LENGTH + " 个字符");
        }
        return value;
    }

    private int normalizeEnabled(Integer enabled) {
        return enabled != null && enabled == DISABLED ? DISABLED : ENABLED;
    }

    private String overwrite(String current, String incoming) {
        return incoming == null ? current : trimToNull(incoming);
    }

    private String overwriteClaimName(String current, String incoming) {
        return incoming == null ? current : requireClaimName(incoming);
    }

    /**
     * 新连接的用户名默认来源：跟随用户标识声明。SAML 取 subjectClaim（缺省 NameID），
     * OIDC 取单一 subjectClaim（缺省或组合式 subject 如 tid:oid 时回退到 sub）。
     * 仅创建时生效；更新时留空仍表示沿用原有随机用户名行为。
     */
    private static String defaultUsernameClaim(FederationProtocol protocol, String subjectClaim) {
        String claim = trimToNull(subjectClaim);
        if (protocol == FederationProtocol.OIDC) {
            return claim == null || claim.indexOf(':') >= 0 ? "sub" : claim;
        }
        if (protocol == FederationProtocol.SAML2) return claim == null ? "nameid" : claim;
        return claim;
    }

    private String requireClaimName(String value) {
        String trimmed = trimToNull(value);
        if (trimmed != null && trimmed.length() > MAX_CLAIM_LENGTH) {
            throw BizException.keyed(ErrorCode.PARAM_INVALID, "federation.claim_name_too_long",
                    new Object[]{MAX_CLAIM_LENGTH}, "属性名不能超过 " + MAX_CLAIM_LENGTH + " 个字符");
        }
        return trimmed;
    }

    private int normalizeAutoProvision(Integer value) {
        return value != null && value == 1 ? 1 : 0;
    }

    private int normalizeBindExisting(Integer value) {
        return value != null && value == 1 ? 1 : 0;
    }

    private static BizException paramInvalid(String messageKey, String diagnostic) {
        return BizException.keyed(ErrorCode.PARAM_INVALID, messageKey, null, diagnostic);
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private FederationIdpVO toIdpVO(FederationIdpDO idp) {
        FederationIdpVO vo = new FederationIdpVO();
        vo.setId(idp.getId());
        vo.setName(idp.getName());
        vo.setDescription(idp.getDescription());
        vo.setEnabled(idp.getEnabled());
        vo.setCreatedBy(idp.getCreatedBy());
        vo.setGmtCreate(idp.getGmtCreate());
        vo.setGmtModified(idp.getGmtModified());
        return vo;
    }

    private FederationConnectionVO toConnectionVO(FederationConnectionDO connection, FederationIdpDO idp,
                                                 Long defaultProviderId) {
        FederationConnectionVO vo = new FederationConnectionVO();
        vo.setId(connection.getId());
        vo.setIdpId(connection.getIdpId());
        vo.setIdpName(idp == null ? null : idp.getName());
        vo.setName(connection.getName());
        vo.setProtocol(connection.getProtocol());
        vo.setEnabled(connection.getEnabled());
        vo.setIssuer(connection.getIssuer());
        vo.setSamlSsoUrl(connection.getSamlSsoUrl());
        vo.setSamlCert(connection.getSamlCert());
        vo.setOidcAuthorizeUrl(connection.getOidcAuthorizeUrl());
        vo.setOidcTokenUrl(connection.getOidcTokenUrl());
        vo.setOidcJwksUrl(connection.getOidcJwksUrl());
        vo.setClientId(connection.getClientId());
        boolean secretConfigured = connection.getClientSecret() != null && !connection.getClientSecret().isBlank();
        vo.setClientSecretConfigured(secretConfigured);
        vo.setClientSecretMasked(secretConfigured ? secretCrypto.mask("secret") : null);
        vo.setVersion(connection.getVersion() == null ? 0L : connection.getVersion());
        vo.setAuthenticationVersion(authenticationVersion(connection));
        vo.setTestedVersion(connection.getTestedVersion());
        vo.setVerificationRequired(connection.getVerificationRequired() == null ? 0 : connection.getVerificationRequired());
        vo.setProtocolConfig(FederationProtocolSettings.read(connection));
        vo.setScopes(connection.getScopes());
        vo.setSubjectClaim(connection.getSubjectClaim());
        vo.setNameClaim(connection.getNameClaim());
        vo.setEmailClaim(connection.getEmailClaim());
        vo.setUsernameClaim(connection.getUsernameClaim());
        vo.setFeishuUserIdClaim(connection.getFeishuUserIdClaim());
        vo.setAutoProvision(Integer.valueOf(1).equals(connection.getAutoProvision()));
        vo.setBindExistingByUsername(Integer.valueOf(1).equals(connection.getBindExistingByUsername()));
        vo.setDefaultLogin(connection.getId() != null && connection.getId().equals(defaultProviderId));
        vo.setAllowedTenants(connection.getAllowedTenants());
        vo.setSortOrder(connection.getSortOrder());
        vo.setGmtCreate(connection.getGmtCreate());
        vo.setGmtModified(connection.getGmtModified());
        return vo;
    }
}
