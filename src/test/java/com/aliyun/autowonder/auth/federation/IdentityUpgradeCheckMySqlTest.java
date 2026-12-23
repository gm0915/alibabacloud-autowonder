package com.aliyun.autowonder.auth.federation;

import com.aliyun.autowonder.common.crypto.PasswordEncoderUtil;
import com.aliyun.autowonder.security.crypto.AesGcmSecretCrypto;
import com.aliyun.autowonder.security.crypto.SecretCryptoProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.net.InetSocketAddress;
import java.net.ProxySelector;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.util.Base64;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

@Testcontainers(disabledWithoutDocker = true)
class IdentityUpgradeCheckMySqlTest {
    @Container
    static final MySQLContainer<?> MYSQL = new MySQLContainer<>("mysql:8.4.4");
    private final FederationProperties settings = new FederationProperties();
    private final SecretCryptoProperties keys = new SecretCryptoProperties();
    private final ByteArrayOutputStream output = new ByteArrayOutputStream();
    private JdbcTemplate db;
    private ProxySelector proxy = ProxySelector.of(null);

    @BeforeEach
    void legacySchema() {
        db = new JdbcTemplate(new DriverManagerDataSource(MYSQL.getJdbcUrl(), MYSQL.getUsername(), MYSQL.getPassword()));
        db.execute("DROP TABLE IF EXISTS platform_auth_config, federation_idp, federation_connection, user, directory_user_suspension");
        db.execute("CREATE TABLE platform_auth_config (id INT, default_provider_id BIGINT)");
        db.execute("CREATE TABLE federation_idp (id BIGINT, enabled INT)");
        db.execute("""
                CREATE TABLE federation_connection (id BIGINT, idp_id BIGINT, enabled INT, protocol VARCHAR(20),
                  oidc_authorize_url TEXT, oidc_token_url TEXT, oidc_jwks_url TEXT, client_secret TEXT,
                  issuer VARCHAR(64) DEFAULT 'issuer', client_id VARCHAR(64) DEFAULT 'client',
                  saml_sso_url TEXT, saml_cert TEXT, subject_claim TEXT, name_claim TEXT, email_claim TEXT,
                  username_claim TEXT, bind_existing_by_username INT DEFAULT 0)
                """);
        db.execute("CREATE TABLE user (id BIGINT, username VARCHAR(64), is_admin INT, is_deleted INT, status INT, password_hash TEXT)");
        db.execute("INSERT INTO platform_auth_config VALUES (1, 42)");
        db.execute("INSERT INTO federation_idp VALUES (6, 1)");
        keys.setMasterKey(Base64.getEncoder().encodeToString(new byte[32]));
        db.update("INSERT INTO user VALUES (8, 'private-admin', 1, 0, 0, ?)", PasswordEncoderUtil.encode("synthetic"));
        db.update("""
                INSERT INTO federation_connection (id,idp_id,enabled,protocol,oidc_authorize_url,oidc_token_url,
                oidc_jwks_url,client_secret) VALUES (42, 6, 1, 'OIDC',
                'http://browser.example/login','https://localhost/token','https://localhost/keys', ?)
                """, new AesGcmSecretCrypto(keys).encrypt("fixture-client"));
        settings.setAllowedEndpointHosts(List.of("localhost"));
    }

    private String check(boolean expected) throws Exception {
        output.reset();
        try (Connection c = db.getDataSource().getConnection()) {
            boolean result = new IdentityUpgradeCheck(settings, keys, proxy, new PrintStream(output))
                    .check(c, null);
            String log = output.toString(StandardCharsets.UTF_8);
            assertEquals(expected, result, log);
            assertFalse(log.contains("private-admin") || log.contains("fixture-client")
                    || log.contains("enc:v1:") || log.contains("://") || log.contains("sensitive"));
            return log;
        }
    }

    @Test
    void legacyDefaultRedirectRequiresBothHttpsEndpointsEvenForListedHosts() throws Exception {
        db.execute("UPDATE federation_connection SET oidc_token_url='http://localhost/token?sensitive', oidc_jwks_url='http://localhost/jwks'");
        var snapshot = db.queryForMap("SELECT * FROM federation_connection");
        String log = check(false);
        assertTrue(log.contains("code=HTTPS_REQUIRED connection=42 field=TOKEN"));
        assertTrue(log.contains("code=HTTPS_REQUIRED connection=42 field=JWKS"));
        assertTrue(log.contains("DEFAULT_REDIRECT"));
        assertEquals(snapshot, db.queryForMap("SELECT * FROM federation_connection"));
        db.execute("UPDATE federation_connection SET oidc_token_url='https://localhost/t',oidc_jwks_url='https://localhost/j'");
        assertTrue(check(true).contains("CHECK_ADMIN_PASSWORD"));
    }

    @Test
    void rejectTransportIncompatiblePortsEvenOnListedTargets() throws Exception {
        for (int port : List.of(0, 65536)) {
            db.update("UPDATE federation_connection SET oidc_token_url=?", "https://localhost:" + port + "/token");
            assertTrue(check(false).contains("field=TOKEN"));
        }
    }

    @Test
    void privateTargetsAndProxiesRequireExactHost() throws Exception {
        settings.setAllowedEndpointHosts(List.of("host"));
        assertTrue(check(false).contains("ADDRESS_OR_DNS"));
        proxy = ProxySelector.of(InetSocketAddress.createUnresolved("proxy.invalid", 3128));
        db.execute("UPDATE federation_connection SET oidc_token_url='https://203.0.113.1/t'");
        assertTrue(check(false).contains("PROXY_TARGET"));
        settings.setAllowedEndpointHosts(List.of("203.0.113.1", "LOCALHOST"));
        check(true);
    }

    @Test
    void disabledConnectionsDoNotPreventPlainPasswordInstallButStaleDefaultDoes() throws Exception {
        db.execute("UPDATE federation_idp SET enabled=0");
        db.execute("DELETE FROM user");
        assertTrue(check(false).contains("DEFAULT_UNAVAILABLE"));
        db.execute("UPDATE platform_auth_config SET default_provider_id=NULL");
        check(true);
        db.execute("UPDATE federation_idp SET enabled=1");
        db.execute("UPDATE federation_connection SET enabled=0");
        check(true);
    }

    @Test
    void neverCountPureSsoOrInactiveAdminsAsRecovery() throws Exception {
        for (String value : List.of("is_deleted=1", "status=1", "status=2", "is_admin=0", "username=' '",
                "password_hash='DEACTIVATED'", "password_hash=NULL")) {
            db.update("UPDATE user SET is_deleted=0,status=0,is_admin=1,username='private-admin',password_hash=?",
                    PasswordEncoderUtil.encode("synthetic"));
            db.execute("UPDATE user SET " + value);
            assertTrue(check(false).contains("NO_RECOVERY_ADMIN"));
        }
    }

    @Test
    void passwordOffRequiresEnterpriseAndUnsuspendedRecoveryWithoutChangingPolicy() throws Exception {
        db.execute("ALTER TABLE platform_auth_config ADD allow_password_login INT DEFAULT 0, ADD auto_redirect_enabled INT DEFAULT 0");
        db.execute("CREATE TABLE directory_user_suspension (user_id BIGINT, active INT)");
        db.execute("INSERT INTO directory_user_suspension VALUES(8,1)");
        assertTrue(check(false).contains("NO_RECOVERY_ADMIN"));
        db.execute("UPDATE directory_user_suspension SET active=0");
        assertTrue(check(true).contains("PASSWORD_DISABLED"));
        db.execute("UPDATE federation_connection SET enabled=0");
        assertTrue(check(false).contains("NO_ENTERPRISE_LOGIN"));
        assertEquals(0, db.queryForObject("SELECT allow_password_login FROM platform_auth_config", Integer.class));
    }

    @Test
    void rejectWrongMasterKeyAndIgnoreUntrustedNonEndpointText() throws Exception {
        byte[] different = new byte[32];
        different[0] = 1;
        keys.setMasterKey(Base64.getEncoder().encodeToString(different));
        assertTrue(check(false).contains("CREDENTIAL_UNREADABLE"));
        keys.setMasterKey(Base64.getEncoder().encodeToString(new byte[32]));
        db.execute("UPDATE federation_connection SET client_secret='sensitive'");
        assertTrue(check(false).contains("CREDENTIAL_UNREADABLE"));
        db.execute("ALTER TABLE federation_connection ADD protocol_config TEXT");
        db.execute("UPDATE federation_connection SET client_secret=NULL,protocol='CAS',oidc_authorize_url='https://localhost/login',oidc_jwks_url=NULL");
        check(true);
        db.execute("UPDATE federation_connection SET oidc_authorize_url='http://localhost/login'");
        assertTrue(check(false).contains("field=AUTHORIZE"));
        db.execute("UPDATE federation_connection SET protocol='OAUTH2',protocol_config=JSON_OBJECT('userInfoUrl','http://localhost/sensitive')");
        assertTrue(check(false).contains("field=USERINFO"));
    }

    @Test
    void refuseDifferentMigrationDatabase() throws Exception {
        try (Connection c = db.getDataSource().getConnection()) {
            assertFalse(new IdentityUpgradeCheck(settings, keys, proxy, new PrintStream(output))
                    .check(c, "wrong-database"));
        }
        assertTrue(output.toString(StandardCharsets.UTF_8).contains("DATABASE_MISMATCH"));
    }

    @Test
    void checkDirectoryCredentialsAndSeparateAllowlist() throws Exception {
        db.execute("ALTER TABLE federation_connection ADD protocol_config TEXT");
        db.execute("UPDATE platform_auth_config SET default_provider_id=NULL");
        db.execute("UPDATE federation_connection SET protocol='LDAP',protocol_config=JSON_OBJECT('url','ldaps://localhost','bindDn','cn=test','baseDn','dc=test')");
        assertTrue(check(false).contains("field=DIRECTORY"));
        settings.setDirectoryAllowedHosts(List.of("localhost"));
        check(true);
        db.execute("UPDATE federation_connection SET protocol='AD',client_secret=NULL");
        assertTrue(check(false).contains("CONNECTION_INVALID"));
        db.execute("UPDATE federation_connection SET protocol_config=JSON_OBJECT('url','ldap://localhost')");
        assertTrue(check(false).contains("field=DIRECTORY"));
    }

    @Test
    void checkProtocolCompletenessAndSamlBrowserCompatibility() throws Exception {
        db.execute("UPDATE federation_connection SET issuer=NULL");
        assertTrue(check(false).contains("CONNECTION_INVALID"));
        db.execute("UPDATE federation_connection SET issuer='issuer',protocol='SAML2',saml_sso_url='http://localhost/sso',client_secret=NULL");
        assertTrue(check(false).contains("CONNECTION_INVALID"));
        db.execute("UPDATE federation_connection SET saml_cert='fixture'");
        check(true);
        db.execute("ALTER TABLE federation_connection ADD protocol_config TEXT");
        db.execute("UPDATE federation_connection SET protocol_config=JSON_OBJECT('strictIssuer','true')");
        assertTrue(check(false).contains("CONNECTION_INVALID"));
    }

    @Test
    void rejectDataSourceOverridesAndInvalidMasterKey() {
        for (String path : List.of("jndi-name", "hikari.jdbc-url", "hikari.jdbcUrl", "hikari.catalog",
                "hikari.data-source-properties.user", "hikari.connection-init-sql")) {
            var env = new MockEnvironment().withProperty("spring.datasource." + path, "other");
            assertTrue(IdentityUpgradeCheck.hasOverrides(Binder.get(env)), path);
        }
        assertFalse(IdentityUpgradeCheck.hasOverrides(Binder.get(new MockEnvironment()
                .withProperty("spring.datasource.hikari.minimum-idle", "1"))));
        keys.setMasterKey(Base64.getEncoder().encodeToString(new byte[31]));
        assertThrows(IllegalStateException.class, () ->
                new IdentityUpgradeCheck(settings, keys, proxy, new PrintStream(output)));
    }
}
