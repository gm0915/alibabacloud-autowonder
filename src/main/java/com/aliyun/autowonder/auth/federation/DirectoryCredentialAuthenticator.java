package com.aliyun.autowonder.auth.federation;

import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.Base64;
import java.util.Hashtable;

import javax.naming.Context;
import javax.naming.NamingEnumeration;
import javax.naming.directory.*;
import javax.naming.ldap.InitialLdapContext;

/**
 * LDAPS search-then-bind. No anonymous fallback, no referrals, no DN constructed from user input.
 */
@Component
public class DirectoryCredentialAuthenticator {
    private final FederationEndpointPolicy policy;
    private final FederationProperties properties;

    public DirectoryCredentialAuthenticator(
            FederationEndpointPolicy policy, FederationProperties properties) {
        this.policy = policy;
        this.properties = properties;
    }

    public ExternalIdentity authenticate(
            FederationConnectionDO c, String username, String password) {
        FederationProtocol type = FederationProtocol.parse(c.getProtocol());
        if (type != FederationProtocol.LDAP && type != FederationProtocol.AD)
            throw FederationProtocolSettings.invalid(
                    "connection does not accept directory credentials");
        if (username == null
                || username.isBlank()
                || username.length() > 256
                || password == null
                || password.isBlank()
                || password.length() > 4096)
            throw FederationProtocolSettings.rejected(
                    "directory credentials are missing or invalid");
        FederationProtocolSettings.validate(c, type);
        String url = FederationProtocolSettings.get(c, "url", null);
        policy.requireDirectory(url);
        DirContext search = null;
        DirContext user = null;
        NamingEnumeration<SearchResult> results = null;
        try {
            search =
                    connect(
                            url,
                            FederationProtocolSettings.get(c, "bindDn", null),
                            c.getClientSecret());
            String stable = type == FederationProtocol.AD ? "objectGUID" : "entryUUID";
            String name = FederationProtocolSettings.get(c, "nameAttribute", "displayName");
            String mail = FederationProtocolSettings.get(c, "mailAttribute", "mail");
            String login =
                    FederationProtocolSettings.get(
                            c,
                            "usernameAttribute",
                            type == FederationProtocol.AD ? "sAMAccountName" : "uid");
            SearchControls controls = new SearchControls();
            controls.setSearchScope(SearchControls.SUBTREE_SCOPE);
            controls.setCountLimit(2);
            controls.setTimeLimit(Math.max(1, properties.getHttpTimeoutSeconds()) * 1000);
            controls.setReturningAttributes(
                    new String[] {
                        stable,
                        name,
                        mail,
                        login,
                        "userAccountControl",
                        "msDS-User-Account-Control-Computed",
                        "accountExpires",
                        "nsAccountLock",
                        "pwdAccountLockedTime",
                        "shadowExpire"
                    });
            String template =
                    FederationProtocolSettings.get(
                            c,
                            "userFilter",
                            type == FederationProtocol.AD ? "(sAMAccountName={0})" : "(uid={0})");
            results =
                    search.search(
                            FederationProtocolSettings.get(c, "baseDn", null),
                            template.replace("{0}", escapeFilter(username)),
                            controls);
            if (!results.hasMore())
                throw FederationProtocolSettings.rejected("directory credentials rejected");
            SearchResult result = results.next();
            if (results.hasMore())
                throw FederationProtocolSettings.rejected("directory identity is ambiguous");
            Attributes attributes = result.getAttributes();
            requireActive(attributes, type);
            String subject = stableValue(attributes.get(stable), type);
            String dn = result.getNameInNamespace();
            if (dn == null || dn.isBlank())
                throw FederationProtocolSettings.rejected("directory identity DN is missing");
            user =
                    connect(
                            url, dn,
                            password); // successful bind is the sole authentication evidence
            return new ExternalIdentity(
                    c.getId(),
                    c.getIssuer(),
                    subject,
                    string(attributes, name),
                    string(attributes, mail),
                    null,
                    string(attributes, login));
        } catch (com.aliyun.autowonder.common.error.BizException e) {
            throw e;
        } catch (Exception e) {
            throw FederationProtocolSettings.rejected("directory authentication failed");
        } finally {
            if (results != null)
                try {
                    results.close();
                } catch (Exception ignored) {
                }
            close(user);
            close(search);
        }
    }

    DirContext connect(String url, String dn, String password) throws Exception {
        Hashtable<String, Object> env = new Hashtable<>();
        env.put(Context.INITIAL_CONTEXT_FACTORY, "com.sun.jndi.ldap.LdapCtxFactory");
        env.put(Context.PROVIDER_URL, url);
        env.put(Context.SECURITY_AUTHENTICATION, "simple");
        env.put(Context.SECURITY_PRINCIPAL, dn);
        env.put(Context.SECURITY_CREDENTIALS, password);
        env.put(Context.REFERRAL, "throw");
        env.put("com.sun.jndi.ldap.connect.pool", "false");
        env.put(
                "com.sun.jndi.ldap.connect.timeout",
                String.valueOf(Math.max(1, properties.getHttpTimeoutSeconds()) * 1000));
        env.put(
                "com.sun.jndi.ldap.read.timeout",
                String.valueOf(Math.max(1, properties.getHttpTimeoutSeconds()) * 1000));
        env.put("java.naming.ldap.attributes.binary", "objectGUID");
        return new InitialLdapContext(env, null);
    }

    private static void requireActive(Attributes a, FederationProtocol type) throws Exception {
        if (type == FederationProtocol.AD) {
            String raw = string(a, "userAccountControl");
            if (raw == null || (Long.parseLong(raw) & 2L) != 0)
                throw FederationProtocolSettings.rejected("AD account is disabled");
            String computed = string(a, "msDS-User-Account-Control-Computed");
            if (computed != null && (Long.parseLong(computed) & 16L) != 0)
                throw FederationProtocolSettings.rejected("AD account is locked");
            String expires = string(a, "accountExpires");
            if (expires != null) {
                long value = Long.parseLong(expires);
                if (value != 0
                        && value != Long.MAX_VALUE
                        && value / 10000L - 11644473600000L <= System.currentTimeMillis())
                    throw FederationProtocolSettings.rejected("AD account has expired");
            }
        }
        if ("true".equalsIgnoreCase(string(a, "nsAccountLock"))
                || string(a, "pwdAccountLockedTime") != null)
            throw FederationProtocolSettings.rejected("directory account is locked");
        String expiry = string(a, "shadowExpire");
        if (expiry != null
                && Long.parseLong(expiry) > 0
                && Long.parseLong(expiry) <= Instant.now().getEpochSecond() / 86400)
            throw FederationProtocolSettings.rejected("directory account has expired");
    }

    private static String stableValue(Attribute attribute, FederationProtocol type)
            throws Exception {
        if (attribute == null || attribute.size() != 1)
            throw FederationProtocolSettings.rejected("immutable directory identity is missing");
        Object value = attribute.get();
        if (type == FederationProtocol.AD) {
            if (!(value instanceof byte[] bytes) || bytes.length != 16)
                throw FederationProtocolSettings.rejected("AD objectGUID is invalid");
            return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        }
        if (!(value instanceof String text) || text.isBlank())
            throw FederationProtocolSettings.rejected("LDAP entryUUID is invalid");
        return value.toString();
    }

    static String escapeFilter(String value) {
        StringBuilder result = new StringBuilder();
        for (char c : value.toCharArray())
            switch (c) {
                case '\\' -> result.append("\\5c");
                case '*' -> result.append("\\2a");
                case '(' -> result.append("\\28");
                case ')' -> result.append("\\29");
                case '\0' -> result.append("\\00");
                default -> result.append(c);
            }
        return result.toString();
    }

    private static String string(Attributes a, String key) throws Exception {
        Attribute value = a.get(key);
        return value == null || value.size() != 1 || !(value.get() instanceof String text)
                ? null
                : text;
    }

    private static void close(DirContext context) {
        if (context != null)
            try {
                context.close();
            } catch (Exception ignored) {
            }
    }
}
