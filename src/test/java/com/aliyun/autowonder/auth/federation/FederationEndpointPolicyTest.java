package com.aliyun.autowonder.auth.federation;

import static org.junit.jupiter.api.Assertions.*;

import com.aliyun.autowonder.common.error.BizException;

import org.junit.jupiter.api.Test;

import java.util.List;

class FederationEndpointPolicyTest {
    @Test
    void privateHttpsEndpointsRequireExplicitHostTrust() {
        var properties = new FederationProperties();
        var policy = new FederationEndpointPolicy(properties);
        assertThrows(BizException.class, () -> policy.requireHttps("https://127.0.0.1/token"));
        assertThrows(BizException.class, () -> policy.requireHttps("http://public.test/token"));
        assertThrows(
                BizException.class,
                () -> policy.requireHttps("https://user:secret@idp.test/token"));
        properties.setAllowedEndpointHosts(List.of("127.0.0.1"));
        assertDoesNotThrow(() -> policy.requireHttps("https://127.0.0.1/token"));
    }

    @Test
    void restrictedHttpAddressRangesDoNotChangeDirectoryPolicy() {
        var settings = new FederationProperties();
        var policy = new FederationEndpointPolicy(settings);
        for (String ip : List.of("0.1.2.3", "100.64.0.1", "100.127.255.255", "240.1.2.3")) {
            assertThrows(BizException.class, () -> policy.requireHttps("https://" + ip));
            assertDoesNotThrow(() -> policy.requireDirectory("ldaps://" + ip));
        }
        for (String ip : List.of("100.63.255.255", "100.128.0.1", "8.8.8.8")) {
            assertDoesNotThrow(() -> policy.requireHttps("https://" + ip));
        }
    }

    @Test
    void directoryCredentialEndpointsRequireLdapsAndPrivateHostsNeedExplicitTrust() {
        var properties = new FederationProperties();
        var policy = new FederationEndpointPolicy(properties);
        assertDoesNotThrow(() -> policy.requireDirectory("ldaps://8.8.8.8:636"));
        assertThrows(BizException.class, () -> policy.requireDirectory("ldaps://127.0.0.1:636"));
        assertThrows(BizException.class, () -> policy.requireDirectory("ldaps://10.0.0.5:636"));
        assertThrows(BizException.class, () -> policy.requireDirectory("ldaps://[fd00::1]:636"));
        assertThrows(BizException.class, () -> policy.requireDirectory("ldap://8.8.8.8:389"));
        assertThrows(BizException.class, () -> policy.requireDirectory("http://[::1"));
        assertThrows(BizException.class, () -> policy.requireDirectory("ldaps:///path"));
        assertThrows(BizException.class, () -> policy.requireDirectory(null));
        properties.setDirectoryAllowedHosts(List.of("10.0.0.5"));
        assertDoesNotThrow(() -> policy.requireDirectory("ldaps://10.0.0.5:636"));
        properties.setDirectoryAllowedHosts(List.of("LDAP.INTERNAL"));
        assertDoesNotThrow(() -> policy.requireDirectory("ldaps://ldap.internal:636"));
    }

    @Test
    void directoryHostAllowlistSkipsDnsResolutionForPrivateHostnames() {
        var properties = new FederationProperties();
        properties.setDirectoryAllowedHosts(List.of("ldap.internal"));
        var policy = new FederationEndpointPolicy(properties);
        assertDoesNotThrow(() -> policy.requireDirectory("ldaps://ldap.internal:636"));
        assertThrows(BizException.class, () -> policy.requireDirectory("ldap://ldap.internal:389"));
    }
}
