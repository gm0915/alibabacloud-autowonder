package com.aliyun.autowonder.auth.federation;

public enum FederationProtocol {
    SAML2,
    OIDC,
    DINGTALK,
    FEISHU,
    WECOM,
    OAUTH2,
    CAS,
    LDAP,
    AD;

    /** LDAP/AD use a separate enterprise credential form and cannot start a browser redirect. */
    public boolean browserRedirect() {
        return this != LDAP && this != AD;
    }

    public static FederationProtocol parse(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        for (FederationProtocol protocol : values()) {
            if (protocol.name().equalsIgnoreCase(value.trim())) {
                return protocol;
            }
        }
        return null;
    }
}
