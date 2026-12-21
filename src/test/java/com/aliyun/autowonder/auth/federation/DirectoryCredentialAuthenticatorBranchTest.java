package com.aliyun.autowonder.auth.federation;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.aliyun.autowonder.common.error.BizException;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

import javax.naming.NamingEnumeration;
import javax.naming.directory.*;

class DirectoryCredentialAuthenticatorBranchTest {

    @Test
    void authenticatorRejectsNonDirectoryProtocolsAndInvalidCredentials() {
        var auth = authenticator(mock(DirContext.class), mock(DirContext.class), new ArrayList<>());
        var oidc = connection("OIDC");
        assertThrows(BizException.class, () -> auth.authenticate(oidc, "alice", "pw"));

        var ldap = connection("LDAP");
        assertThrows(BizException.class, () -> auth.authenticate(ldap, null, "pw"));
        assertThrows(BizException.class, () -> auth.authenticate(ldap, "   ", "pw"));
        assertThrows(BizException.class, () -> auth.authenticate(ldap, "a".repeat(257), "pw"));
        assertThrows(BizException.class, () -> auth.authenticate(ldap, "alice", null));
        assertThrows(BizException.class, () -> auth.authenticate(ldap, "alice", "   "));
        assertThrows(BizException.class, () -> auth.authenticate(ldap, "alice", "p".repeat(4097)));
    }

    @Test
    void invalidConfigAndNonAllowlistedDirectoryHostNeverConnect() {
        List<String> binds = new ArrayList<>();
        var auth = authenticator(mock(DirContext.class), mock(DirContext.class), binds);
        var broken = connection("LDAP");
        broken.setProtocolConfig("{\"url\":\"http://ldap.internal:389\"}");
        assertThrows(BizException.class, () -> auth.authenticate(broken, "alice", "pw"));

        var p = new FederationProperties();
        var policy = new FederationEndpointPolicy(p);
        var blocked =
                new DirectoryCredentialAuthenticator(policy, p) {
                    @Override
                    DirContext connect(String url, String dn, String password) {
                        binds.add(dn);
                        return mock(DirContext.class);
                    }
                };
        var loopback = connection("LDAP");
        loopback.setProtocolConfig(
                "{\"url\":\"ldaps://127.0.0.1:636\",\"baseDn\":\"dc=example\",\"bindDn\":\"cn=reader\"}");
        assertThrows(
                BizException.class,
                () -> blocked.authenticate(loopback, "alice", "pw"));
        assertTrue(binds.isEmpty());
    }

    @Test
    void missingOrAmbiguousDirectoryEntryIsRejected() throws Exception {
        var search = mock(DirContext.class);
        List<String> binds = new ArrayList<>();
        var auth = authenticator(search, mock(DirContext.class), binds);
        when(search.search(anyString(), anyString(), any(SearchControls.class)))
                .thenReturn(enumeration(List.of()));
        assertThrows(BizException.class, () -> auth.authenticate(connection("LDAP"), "alice", "pw"));

        var attrs = new BasicAttributes(true);
        attrs.put("entryUUID", "stable");
        SearchResult noDn = new SearchResult("uid=a", null, attrs);
        when(search.search(anyString(), anyString(), any(SearchControls.class)))
                .thenReturn(enumeration(List.of(noDn)));
        assertThrows(BizException.class, () -> auth.authenticate(connection("LDAP"), "alice", "pw"));
    }

    @Test
    void ldapStableIdentifierMustBeSingleNonBlankString() throws Exception {
        for (BasicAttributes attrs : invalidLdapStableAttributes()) {
            var search = mock(DirContext.class);
            var result = new SearchResult("uid=a", null, attrs);
            result.setNameInNamespace("uid=a,dc=example");
            when(search.search(anyString(), anyString(), any(SearchControls.class)))
                    .thenReturn(enumeration(List.of(result)));
            var auth = authenticator(search, mock(DirContext.class), new ArrayList<>());
            assertThrows(
                    BizException.class,
                    () -> auth.authenticate(connection("LDAP"), "alice", "pw"));
        }
    }

    @Test
    void adObjectGuidMustBeExactlySixteenBytes() throws Exception {
        for (Object value : new Object[] {null, "not-bytes", new byte[15], new byte[17]}) {
            var attrs = new BasicAttributes(true);
            if (value != null) attrs.put("objectGUID", value);
            attrs.put("userAccountControl", "512");
            var result = new SearchResult("CN=a", null, attrs);
            result.setNameInNamespace("CN=a,DC=example");
            var search = mock(DirContext.class);
            when(search.search(anyString(), anyString(), any(SearchControls.class)))
                    .thenReturn(enumeration(List.of(result)));
            var auth = authenticator(search, mock(DirContext.class), new ArrayList<>());
            assertThrows(
                    BizException.class,
                    () -> auth.authenticate(connection("AD"), "alice", "pw"));
        }
    }

    @Test
    void adAccountStateRejectsDisabledLockedAndExpiredAccounts() throws Exception {
        for (BasicAttributes attrs : invalidAdAccountAttributes()) {
            var search = mock(DirContext.class);
            var result = new SearchResult("CN=a", null, attrs);
            result.setNameInNamespace("CN=a,DC=example");
            when(search.search(anyString(), anyString(), any(SearchControls.class)))
                    .thenReturn(enumeration(List.of(result)));
            List<String> binds = new ArrayList<>();
            var auth = authenticator(search, mock(DirContext.class), binds);
            assertThrows(
                    BizException.class,
                    () -> auth.authenticate(connection("AD"), "alice", "pw"));
            assertEquals(1, binds.size());
        }
    }

    @Test
    void adAccountWithBoundaryExpiryValuesIsAccepted() throws Exception {
        for (String expires : new String[] {"0", String.valueOf(Long.MAX_VALUE)}) {
            var attrs = new BasicAttributes(true);
            attrs.put("objectGUID", new byte[16]);
            attrs.put("userAccountControl", "512");
            attrs.put("msDS-User-Account-Control-Computed", "0");
            attrs.put("accountExpires", expires);
            attrs.put("shadowExpire", "0");
            var result = new SearchResult("CN=a", null, attrs);
            result.setNameInNamespace("CN=a,DC=example");
            var search = mock(DirContext.class);
            when(search.search(anyString(), anyString(), any(SearchControls.class)))
                    .thenReturn(enumeration(List.of(result)));
            var auth = authenticator(search, mock(DirContext.class), new ArrayList<>());
            ExternalIdentity identity =
                    auth.authenticate(connection("AD"), "alice", "pw");
            assertEquals(7L, identity.providerId());
        }
    }

    @Test
    void directoryLockAttributesAndShadowExpiryRejectLockedOrExpiredAccounts() throws Exception {
        for (BasicAttributes attrs : lockedLdapAttributes()) {
            var search = mock(DirContext.class);
            var result = new SearchResult("uid=a", null, attrs);
            result.setNameInNamespace("uid=a,dc=example");
            when(search.search(anyString(), anyString(), any(SearchControls.class)))
                    .thenReturn(enumeration(List.of(result)));
            var auth = authenticator(search, mock(DirContext.class), new ArrayList<>());
            assertThrows(
                    BizException.class,
                    () -> auth.authenticate(connection("LDAP"), "alice", "pw"));
        }
    }

    @Test
    void attributesWithDuplicateValuesAreIgnoredAsStrings() throws Exception {
        var attrs = new BasicAttributes(true);
        attrs.put("entryUUID", "stable-1");
        Attribute names = new BasicAttribute("displayName");
        names.add("First");
        names.add("Second");
        attrs.put(names);
        attrs.put("mail", "alice@example.com");
        for (String key : new String[] {"uid", "userAccountControl", "shadowExpire"}) {
            Attribute duplicate = new BasicAttribute(key);
            duplicate.add("a");
            duplicate.add("b");
            attrs.put(duplicate);
        }
        var result = new SearchResult("uid=a", null, attrs);
        result.setNameInNamespace("uid=a,dc=example");
        var search = mock(DirContext.class);
        when(search.search(anyString(), anyString(), any(SearchControls.class)))
                .thenReturn(enumeration(List.of(result)));
        var auth = authenticator(search, mock(DirContext.class), new ArrayList<>());

        ExternalIdentity identity =
                auth.authenticate(connection("LDAP"), "alice", "pw");

        assertEquals("stable-1", identity.subject());
        assertNull(identity.displayName());
        assertEquals("alice@example.com", identity.email());
        assertNull(identity.username());
    }

    @Test
    void escapingCoversAllFilterMetacharacters() {
        assertEquals("\\5c\\2a\\28\\29\\00", DirectoryCredentialAuthenticator.escapeFilter("\\*()\u0000"));
        assertEquals("alice", DirectoryCredentialAuthenticator.escapeFilter("alice"));
    }

    @Test
    void resultEnumerationCloseFailureIsIgnored() throws Exception {
        var attrs = new BasicAttributes(true);
        attrs.put("entryUUID", "stable-7");
        var result = new SearchResult("uid=a", null, attrs);
        result.setNameInNamespace("uid=a,dc=example");
        var search = mock(DirContext.class);
        when(search.search(anyString(), anyString(), any(SearchControls.class)))
                .thenReturn(
                        new NamingEnumeration<SearchResult>() {
                            final Iterator<SearchResult> iterator =
                                    List.of(result).iterator();

                            public boolean hasMore() {
                                return iterator.hasNext();
                            }

                            public SearchResult next() {
                                return iterator.next();
                            }

                            public boolean hasMoreElements() {
                                return hasMore();
                            }

                            public SearchResult nextElement() {
                                return next();
                            }

                            public void close() {
                                throw new IllegalStateException("close failure");
                            }
                        });
        var auth = authenticator(search, mock(DirContext.class), new ArrayList<>());
        ExternalIdentity identity =
                auth.authenticate(connection("LDAP"), "alice", "pw");
        assertEquals("stable-7", identity.subject());
    }

    private static List<BasicAttributes> invalidLdapStableAttributes() {
        List<BasicAttributes> list = new ArrayList<>();
        list.add(new BasicAttributes(true));
        BasicAttributes multi = new BasicAttributes(true);
        Attribute attribute = new BasicAttribute("entryUUID");
        attribute.add("a");
        attribute.add("b");
        multi.put(attribute);
        list.add(multi);
        BasicAttributes bytes = new BasicAttributes(true);
        bytes.put("entryUUID", new byte[] {1, 2});
        list.add(bytes);
        BasicAttributes blank = new BasicAttributes(true);
        blank.put("entryUUID", "   ");
        list.add(blank);
        return list;
    }

    private static List<BasicAttributes> invalidAdAccountAttributes() {
        List<BasicAttributes> list = new ArrayList<>();
        list.add(adAttributes(null, null, null));
        list.add(adAttributes("514", null, null));
        list.add(adAttributes("512", "16", null));
        list.add(adAttributes("512", "0", "1"));
        return list;
    }

    private static BasicAttributes adAttributes(
            String userAccountControl, String computed, String accountExpires) {
        BasicAttributes attrs = new BasicAttributes(true);
        attrs.put("objectGUID", new byte[16]);
        if (userAccountControl != null) attrs.put("userAccountControl", userAccountControl);
        if (computed != null) attrs.put("msDS-User-Account-Control-Computed", computed);
        if (accountExpires != null) attrs.put("accountExpires", accountExpires);
        return attrs;
    }

    private static List<BasicAttributes> lockedLdapAttributes() {
        List<BasicAttributes> list = new ArrayList<>();
        BasicAttributes nsLock = new BasicAttributes(true);
        nsLock.put("entryUUID", "stable");
        nsLock.put("nsAccountLock", "TRUE");
        list.add(nsLock);
        BasicAttributes pwdLock = new BasicAttributes(true);
        pwdLock.put("entryUUID", "stable");
        pwdLock.put("pwdAccountLockedTime", "20200101000000Z");
        list.add(pwdLock);
        BasicAttributes shadow = new BasicAttributes(true);
        shadow.put("entryUUID", "stable");
        shadow.put("shadowExpire", "1");
        list.add(shadow);
        return list;
    }

    private static DirectoryCredentialAuthenticator authenticator(
            DirContext search, DirContext bound, List<String> binds) {
        var p = properties();
        return new DirectoryCredentialAuthenticator(new FederationEndpointPolicy(p), p) {
            @Override
            DirContext connect(String url, String dn, String password) {
                binds.add(dn);
                return binds.size() == 1 ? search : bound;
            }
        };
    }

    private static FederationProperties properties() {
        var p = new FederationProperties();
        p.setDirectoryAllowedHosts(List.of("ldap.internal"));
        return p;
    }

    private static FederationConnectionDO connection(String type) {
        var c = new FederationConnectionDO();
        c.setId(7L);
        c.setProtocol(type);
        c.setIssuer("directory");
        c.setClientSecret("reader-secret");
        c.setProtocolConfig(
                "{\"url\":\"ldaps://ldap.internal:636\",\"baseDn\":\"ou=People,dc=example\",\"bindDn\":\"cn=reader,dc=example\"}");
        return c;
    }

    private static <T> NamingEnumeration<T> enumeration(List<T> values) {
        Iterator<T> iterator = values.iterator();
        return new NamingEnumeration<>() {
            public boolean hasMore() {
                return iterator.hasNext();
            }

            public T next() {
                return iterator.next();
            }

            public boolean hasMoreElements() {
                return hasMore();
            }

            public T nextElement() {
                return next();
            }

            public void close() {}
        };
    }
}
