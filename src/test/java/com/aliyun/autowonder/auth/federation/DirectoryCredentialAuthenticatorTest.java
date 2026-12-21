package com.aliyun.autowonder.auth.federation;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.aliyun.autowonder.common.error.BizException;

import org.junit.jupiter.api.Test;

import java.util.*;

import javax.naming.NamingEnumeration;
import javax.naming.directory.*;

class DirectoryCredentialAuthenticatorTest {
    @Test
    void searchesWithEscapedInputAndBindsOnlyTheReturnedDn() throws Exception {
        var search = mock(DirContext.class);
        var bound = mock(DirContext.class);
        var attrs = new BasicAttributes(true);
        attrs.put("entryUUID", "stable-7");
        attrs.put("displayName", "Ada");
        attrs.put("uid", "alice");
        SearchResult result = new SearchResult("uid=alice", null, attrs);
        result.setNameInNamespace("uid=renamed,ou=People,dc=example");
        when(search.search(
                        eq("ou=People,dc=example"),
                        eq("(uid=a\\2a\\29\\28uid=\\2a\\29)"),
                        any(SearchControls.class)))
                .thenReturn(enumeration(List.of(result)));
        List<String> binds = new ArrayList<>();
        var auth = authenticator(search, bound, binds);
        ExternalIdentity identity = auth.authenticate(connection("LDAP"), "a*)(uid=*)", "password");
        assertEquals("stable-7", identity.subject());
        assertEquals(List.of("cn=reader,dc=example", "uid=renamed,ou=People,dc=example"), binds);
        verify(search).close();
        verify(bound).close();
    }

    @Test
    void rejectsEmptyPasswordsAmbiguousUsersAndDisabledAdBeforeUserBind() throws Exception {
        var search = mock(DirContext.class);
        List<String> binds = new ArrayList<>();
        var auth = authenticator(search, mock(DirContext.class), binds);
        assertThrows(BizException.class, () -> auth.authenticate(connection("LDAP"), "alice", " "));
        assertTrue(binds.isEmpty());
        var attrs = new BasicAttributes(true);
        attrs.put("entryUUID", "stable-7");
        var first = new SearchResult("a", null, attrs);
        first.setNameInNamespace("uid=a,dc=example");
        when(search.search(anyString(), anyString(), any(SearchControls.class)))
                .thenReturn(enumeration(List.of(first, first)));
        assertThrows(
                BizException.class,
                () -> auth.authenticate(connection("LDAP"), "alice", "password"));
        assertEquals(List.of("cn=reader,dc=example"), binds);
        binds.clear();
        var ad = new BasicAttributes(true);
        ad.put("objectGUID", new byte[16]);
        ad.put("userAccountControl", "514");
        var disabled = new SearchResult("a", null, ad);
        disabled.setNameInNamespace("CN=a,DC=example");
        when(search.search(anyString(), anyString(), any(SearchControls.class)))
                .thenReturn(enumeration(List.of(disabled)));
        assertThrows(
                BizException.class, () -> auth.authenticate(connection("AD"), "alice", "password"));
        assertEquals(List.of("cn=reader,dc=example"), binds);
    }

    @Test
    void adSubjectUsesRawObjectGuidAndPasswordFailuresNeverBecomeSuccessfulIdentity()
            throws Exception {
        var search = mock(DirContext.class);
        var attrs = new BasicAttributes(true);
        attrs.put("objectGUID", new byte[16]);
        attrs.put("userAccountControl", "512");
        var result = new SearchResult("a", null, attrs);
        result.setNameInNamespace("CN=a,DC=example");
        when(search.search(anyString(), anyString(), any(SearchControls.class)))
                .thenReturn(enumeration(List.of(result)));
        var auth = authenticator(search, mock(DirContext.class), new ArrayList<>());
        assertEquals(
                "AAAAAAAAAAAAAAAAAAAAAA",
                auth.authenticate(connection("AD"), "alice", "password").subject());
        when(search.search(anyString(), anyString(), any(SearchControls.class)))
                .thenReturn(enumeration(List.of(result)));
        var p = properties();
        var failure =
                new DirectoryCredentialAuthenticator(new FederationEndpointPolicy(p), p) {
                    @Override
                    DirContext connect(String url, String dn, String password) throws Exception {
                        if (dn.startsWith("cn=reader")) return search;
                        throw new javax.naming.AuthenticationException("rejected");
                    }
                };
        assertThrows(
                BizException.class, () -> failure.authenticate(connection("AD"), "alice", "wrong"));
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
