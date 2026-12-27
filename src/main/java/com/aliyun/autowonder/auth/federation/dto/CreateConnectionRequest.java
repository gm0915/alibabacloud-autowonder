package com.aliyun.autowonder.auth.federation.dto;

import lombok.Getter;
import lombok.Setter;

/**
 * 新建协议连接。idpId + protocol 决定该连接的语义（哪套协议参数生效），
 * 二者在连接建立后不可修改。
 */
@Getter
@Setter
public class CreateConnectionRequest {
    private Long idpId;
    private String name;
    /** SAML2 或 OIDC。 */
    private String protocol;
    /** 新连接默认禁用；真实协议测试通过后单独启用。 */
    private Integer enabled;
    private String issuer;
    private String samlSsoUrl;
    private String samlCert;
    private String oidcAuthorizeUrl;
    private String oidcTokenUrl;
    private String oidcJwksUrl;
    private String clientId;
    private String clientSecret;
    /** Public protocol settings only. Credentials belong in clientSecret. */
    private java.util.Map<String, String> protocolConfig;
    private String scopes;
    private String subjectClaim;
    private String nameClaim;
    private String emailClaim;
    /** 认证结果中的 AutoWonder 用户名声明名；null 或空串表示默认跟随用户标识声明。 */
    private String usernameClaim;
    /** 认证结果中的飞书 user_id 属性名；null 或空串表示不同步。 */
    private String feishuUserIdClaim;
    /** 首次登录自动创建账号，null 默认关闭。 */
    private Integer autoProvision;
    /** 同名账号自动绑定（仅限尚无身份绑定的正常账号），null 默认关闭。 */
    private Integer bindExistingByUsername;
    /** 是否设为全平台默认登录连接；默认关闭。 */
    private Boolean defaultLogin;
    private String allowedTenants;
    private Integer sortOrder;
}
