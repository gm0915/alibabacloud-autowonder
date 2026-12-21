package com.aliyun.autowonder.auth.session;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AuthMethodTest {

    @Test
    void enterpriseMethodsCoverSsoAndDirectoryButNotPassword() {
        assertTrue(AuthMethod.SSO.isEnterprise());
        assertTrue(AuthMethod.DIRECTORY.isEnterprise());
        assertFalse(AuthMethod.PASSWORD.isEnterprise());
    }

    @Test
    void parseAcceptsKnownNamesCaseInsensitively() {
        assertEquals(AuthMethod.SSO, AuthMethod.parse("sso"));
        assertEquals(AuthMethod.DIRECTORY, AuthMethod.parse(" Directory "));
        assertEquals(AuthMethod.PASSWORD, AuthMethod.parse("password"));
    }

    @Test
    void blankAndUnknownValuesFallBackToPassword() {
        assertEquals(AuthMethod.PASSWORD, AuthMethod.parse(null));
        assertEquals(AuthMethod.PASSWORD, AuthMethod.parse("   "));
        assertEquals(AuthMethod.PASSWORD, AuthMethod.parse("kerberos"));
    }
}