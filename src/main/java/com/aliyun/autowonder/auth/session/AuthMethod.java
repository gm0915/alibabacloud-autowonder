package com.aliyun.autowonder.auth.session;

/**
 * 服务端可信认证方式：只由受信签发流程写入，并随访问令牌与服务端刷新会话传递。
 * 存量凭据缺失该信息时按 {@link #PASSWORD} 处理，不获得企业邮箱豁免。
 */
public enum AuthMethod {
    /** 平台用户名 + 密码登录（含注册后的密码会话）。 */
    PASSWORD,
    /** 联合协议（OIDC/SAML/厂商/OAuth/CAS/网关）认证后的企业会话。 */
    SSO,
    /** 企业目录（LDAP/AD）凭据验证后的企业会话。 */
    DIRECTORY;

    /** 企业身份认证的会话邮箱由 IdP/目录维护，平台不要求补验或改绑。 */
    public boolean isEnterprise() {
        return this == SSO || this == DIRECTORY;
    }

    public static AuthMethod parse(String value) {
        if (value == null || value.isBlank()) {
            return PASSWORD;
        }
        for (AuthMethod method : values()) {
            if (method.name().equalsIgnoreCase(value.trim())) {
                return method;
            }
        }
        return PASSWORD;
    }
}