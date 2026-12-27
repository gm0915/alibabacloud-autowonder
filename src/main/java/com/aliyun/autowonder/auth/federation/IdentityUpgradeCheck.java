package com.aliyun.autowonder.auth.federation;

import com.aliyun.autowonder.security.crypto.AesGcmSecretCrypto;
import com.aliyun.autowonder.security.crypto.SecretCryptoProperties;
import okhttp3.HttpUrl;
import org.springframework.boot.context.config.ConfigDataEnvironmentPostProcessor;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.env.SpringApplicationJsonEnvironmentPostProcessor;
import org.springframework.core.env.StandardEnvironment;

import java.io.PrintStream;
import java.net.Proxy;
import java.net.ProxySelector;
import java.net.URI;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Standalone pre-migration check. No application context, startup jobs, IdP requests,
 * policy updates or session creation. Keep the output safe for shared upgrade logs.
 */
public final class IdentityUpgradeCheck {
    private final FederationEndpointPolicy endpoints;
    private final AesGcmSecretCrypto crypto;
    private final ProxySelector proxy;
    private final PrintStream out;
    private boolean blocked;

    IdentityUpgradeCheck(FederationProperties settings, SecretCryptoProperties keys, ProxySelector proxy, PrintStream out) {
        this.endpoints = new FederationEndpointPolicy(settings);
        this.crypto = new AesGcmSecretCrypto(keys);
        this.proxy = proxy;
        this.out = out;
    }

    public static void main(String[] args) {
        boolean pass = false;
        try {
            if (args.length > 1) throw new IllegalArgumentException();
            var env = new StandardEnvironment();
            new SpringApplicationJsonEnvironmentPostProcessor().postProcessEnvironment(env, null);
            ConfigDataEnvironmentPostProcessor.applyTo(env);
            var binder = Binder.get(env);
            var check = new IdentityUpgradeCheck(
                    binder.bindOrCreate("autowonder.federation", FederationProperties.class),
                    binder.bindOrCreate("autowonder.security.secret-crypto", SecretCryptoProperties.class),
                    ProxySelector.getDefault(), System.out);
            String url = env.getRequiredProperty("spring.datasource.url");
            if (hasOverrides(binder) || !url.startsWith("jdbc:mysql://")) throw new IllegalArgumentException();
            try (Connection db = DriverManager.getConnection(url,
                    env.getRequiredProperty("spring.datasource.username"),
                    env.getRequiredProperty("spring.datasource.password"))) {
                pass = check.check(db, args.length == 0 ? null : args[0]);
            }
        } catch (Exception e) {
            // Do not print JDBC URLs, configuration values or exception messages.
            System.out.println("IDENTITY_BLOCK code=CHECK_FAILED");
            pass = false;
        }
        System.out.println(pass ? "IDENTITY_PREFLIGHT=PASS" : "IDENTITY_PREFLIGHT=BLOCKED");
        if (!pass) System.exit(1);
    }

    // DriverManager cannot reproduce a second set of pool-specific routing settings.
    static boolean hasOverrides(Binder binder) {
        for (String key : List.of("jndi-name", "type", "hikari.jdbc-url", "hikari.username", "hikari.password",
                "hikari.catalog", "hikari.schema", "hikari.connection-init-sql", "hikari.data-source-class-name",
                "hikari.data-source-jndi", "hikari.driver-class-name")) {
            if (binder.bind("spring.datasource." + key, String.class).isBound()) return true;
        }
        return binder.bind("spring.datasource.hikari.data-source-properties", Map.class).isBound();
    }

    boolean check(Connection db, String expectedDatabase) throws SQLException {
        db.setReadOnly(true);
        db.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ);
        db.setAutoCommit(false);
        try {
            if (expectedDatabase != null && !expectedDatabase.equals(
                    scalar(db, "SELECT CONCAT(@@server_uuid, '/', DATABASE())"))) {
                block("DATABASE_MISMATCH");
                return false;
            }
            Set<String> columns = new HashSet<>();
            try (var stmt = db.createStatement();
                 var rows = stmt.executeQuery("""
                         SELECT CONCAT(table_name,'.',column_name) FROM information_schema.columns
                         WHERE table_schema=DATABASE() AND table_name IN ('platform_auth_config',
                         'federation_connection','federation_idp','directory_user_suspension','user')
                         """)) {
                while (rows.next()) columns.add(rows.getString(1));
            }
            if (!columns.contains("user.id")) {
                block("DATABASE_MISMATCH");
                return false;
            }
            // Releases before federation have neither table. A partial schema is not a fresh install.
            if (!columns.contains("federation_connection.id") && !columns.contains("platform_auth_config.id")
                    && !columns.contains("federation_idp.id")) return true;
            inspect(db, columns);
            return !blocked;
        } finally {
            db.rollback();
        }
    }

    private void inspect(Connection db, Set<String> columns) throws SQLException {
        // Mirror V142 for the 1.4.1 schema before any ALTER TABLE or history write.
        String password = columns.contains("platform_auth_config.allow_password_login") ? "allow_password_login" : "1";
        String redirect = columns.contains("platform_auth_config.auto_redirect_enabled")
                ? "auto_redirect_enabled" : "(default_provider_id IS NOT NULL)";
        Long defaultId = null;
        boolean passwordOff = false;
        boolean autoRedirect = false;
        try (var stmt = db.createStatement();
             var row = stmt.executeQuery("SELECT default_provider_id," + password + "," + redirect
                     + " FROM platform_auth_config WHERE id=1")) {
            if (row.next()) {
                defaultId = row.getObject(1, Long.class);
                passwordOff = row.getInt(2) == 0;
                autoRedirect = row.getBoolean(3);
            }
        }
        if (passwordOff) warn("PASSWORD_DISABLED");
        if (autoRedirect) warn("DEFAULT_REDIRECT");
        boolean active = false;
        boolean defaultAvailable = false;
        String config = columns.contains("federation_connection.protocol_config") ? "c.protocol_config" : "NULL";
        try (var stmt = db.createStatement();
             var rows = stmt.executeQuery("""
                     SELECT c.id,c.protocol,c.oidc_authorize_url,c.oidc_token_url,c.oidc_jwks_url,c.client_secret,
                     c.issuer,c.client_id,c.saml_sso_url,c.saml_cert,c.subject_claim,c.name_claim,c.email_claim,
                     c.username_claim,c.bind_existing_by_username,
                     """ + config + """
                      AS protocol_config
                      FROM federation_connection c JOIN federation_idp i ON i.id=c.idp_id
                      WHERE c.enabled=1 AND i.enabled=1 ORDER BY c.id
                     """)) {
            while (rows.next()) {
                long id = rows.getLong(1);
                FederationProtocol protocol = FederationProtocol.parse(rows.getString(2));
                if (protocol == null) {
                    block("UNKNOWN_PROTOCOL", id, "PROTOCOL");
                    continue;
                }
                active = true;
                if (protocol.browserRedirect() && Long.valueOf(id).equals(defaultId)) defaultAvailable = true;
                inspectConnection(rows, id, protocol);
            }
        }
        if (autoRedirect && !defaultAvailable) block("DEFAULT_UNAVAILABLE");
        if (passwordOff && !active) block("NO_ENTERPRISE_LOGIN");
        if (active || passwordOff || autoRedirect) {
            if (hasRecoveryAdmin(db, columns)) warn("CHECK_ADMIN_PASSWORD");
            else block("NO_RECOVERY_ADMIN");
        }
    }

    private static boolean hasRecoveryAdmin(Connection db, Set<String> columns) throws SQLException {
        // Check eligibility, not knowledge of the password. Never retrieve hashes or names.
        String suspension = columns.contains("directory_user_suspension.user_id")
                ? " AND NOT EXISTS (SELECT 1 FROM directory_user_suspension s WHERE s.user_id=u.id AND s.active=1)" : "";
        return "1".equals(scalar(db, """
                SELECT EXISTS(SELECT 1 FROM user u WHERE u.is_admin=1 AND u.is_deleted=0 AND u.status=0
                 AND TRIM(u.username)<>'' AND u.username=TRIM(u.username)
                 AND REGEXP_LIKE(u.password_hash,'^[$]2[aby]?[$](0[4-9]|[12][0-9]|3[01])[$][./A-Za-z0-9]{53}$','c')
                """ + suspension + ")"));
    }

    private void inspectConnection(ResultSet row, long id, FederationProtocol protocol) throws SQLException {
        FederationConnectionDO settings = new FederationConnectionDO();
        settings.setProtocolConfig(row.getString("protocol_config"));
        settings.setIssuer(row.getString("issuer"));
        settings.setClientId(row.getString("client_id"));
        settings.setSamlSsoUrl(row.getString("saml_sso_url"));
        settings.setSamlCert(row.getString("saml_cert"));
        settings.setSubjectClaim(row.getString("subject_claim"));
        settings.setNameClaim(row.getString("name_claim"));
        settings.setEmailClaim(row.getString("email_claim"));
        settings.setUsernameClaim(row.getString("username_claim"));
        settings.setBindExistingByUsername(row.getInt("bind_existing_by_username"));
        settings.setOidcAuthorizeUrl(row.getString("oidc_authorize_url"));
        settings.setOidcTokenUrl(row.getString("oidc_token_url"));
        settings.setOidcJwksUrl(row.getString("oidc_jwks_url"));
        String secret = row.getString("client_secret");
        settings.setClientSecret(secret);
        try {
            if (secret == null ? protocol == FederationProtocol.OIDC : crypto.decrypt(secret).isBlank()) {
                block("CREDENTIAL_UNREADABLE", id, "CLIENT_SECRET");
            }
        } catch (IllegalArgumentException | IllegalStateException e) {
            block("CREDENTIAL_UNREADABLE", id, "CLIENT_SECRET");
        }
        try {
            FederationRegistryService.requireCompleteConfig(settings, protocol);
            if (protocol == FederationProtocol.SAML2
                    && "true".equals(FederationProtocolSettings.get(settings, "strictIssuer", "false"))) {
                FederationProtocolSettings.https(settings.getSamlSsoUrl());
            }
        } catch (RuntimeException invalid) {
            block("CONNECTION_INVALID", id, "PROTOCOL");
        }
        switch (protocol) {
            case OIDC, OAUTH2, CAS -> {
                if (protocol != FederationProtocol.OIDC
                        || "true".equals(FederationProtocolSettings.get(settings, "strictIssuer", "false"))) {
                    endpoint(id, "AUTHORIZE", settings.getOidcAuthorizeUrl(), false);
                }
                endpoint(id, protocol == FederationProtocol.CAS ? "VALIDATE" : "TOKEN", settings.getOidcTokenUrl(), true);
                if (protocol == FederationProtocol.OIDC) endpoint(id, "JWKS", settings.getOidcJwksUrl(), true);
                if (protocol == FederationProtocol.OAUTH2) {
                    endpoint(id, "USERINFO", FederationProtocolSettings.get(settings, "userInfoUrl", null), true);
                }
            }
            case FEISHU -> endpoint(id, "FEISHU", "https://open.feishu.cn", true);
            case DINGTALK -> {
                endpoint(id, "DINGTALK", "https://api.dingtalk.com", true);
                endpoint(id, "DINGTALK_LEGACY", "https://oapi.dingtalk.com", true);
            }
            case WECOM -> endpoint(id, "WECOM", "https://qyapi.weixin.qq.com", true);
            case SAML2 -> { /* Browser redirect only. */ }
            case LDAP, AD -> {
                try {
                    endpoints.requireDirectory(FederationProtocolSettings.get(settings, "url", null));
                } catch (RuntimeException invalid) {
                    block("ADDRESS_OR_DNS", id, "DIRECTORY");
                }
            }
        }
    }

    private void endpoint(long id, String field, String url, boolean outbound) {
        URI uri;
        try {
            uri = FederationProtocolSettings.https(url);
            // Match the transport's URL parser, including its port range and host normalization.
            if (outbound) {
                HttpUrl target = HttpUrl.get(uri);
                String host = uri.getHost();
                if (target == null || (!host.startsWith("[") && !host.equalsIgnoreCase(target.host()))) {
                    block("HTTPS_REQUIRED", id, field);
                    return;
                }
            }
        } catch (RuntimeException invalid) {
            block("HTTPS_REQUIRED", id, field);
            return;
        }
        if (outbound && !endpoints.trustedHttpHost(uri.getHost()) && proxy != null
                && proxy.select(uri).stream().anyMatch(p -> p.type() != Proxy.Type.DIRECT)) {
            block("PROXY_TARGET", id, field);
            return;
        }
        try {
            endpoints.requireHttps(url);
        } catch (RuntimeException rejected) {
            block("ADDRESS_OR_DNS", id, field);
        }
    }

    private static String scalar(Connection db, String sql) throws SQLException {
        try (var stmt = db.createStatement(); var row = stmt.executeQuery(sql)) {
            if (!row.next()) throw new SQLException();
            return row.getString(1);
        }
    }

    private void warn(String code) {
        out.println("IDENTITY_WARN code=" + code);
    }

    private void block(String code) {
        blocked = true;
        out.println("IDENTITY_BLOCK code=" + code);
    }

    private void block(String code, long id, String field) {
        block(code + " connection=" + id + " field=" + field);
    }
}
