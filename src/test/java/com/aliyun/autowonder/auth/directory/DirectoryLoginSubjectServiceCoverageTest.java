package com.aliyun.autowonder.auth.directory;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.aliyun.autowonder.auth.federation.FederatedIdentityDao;
import com.aliyun.autowonder.auth.federation.FederatedIdentityDO;
import com.aliyun.autowonder.auth.federation.FederationConnectionDO;
import com.aliyun.autowonder.auth.federation.FederationConnectionDao;
import com.aliyun.autowonder.common.error.BizException;
import com.aliyun.autowonder.json.JSON;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.DuplicateKeyException;

import java.util.List;
import java.util.Map;

class DirectoryLoginSubjectServiceCoverageTest {
    private final DirectoryLoginSubjectDao subjects = mock(DirectoryLoginSubjectDao.class);
    private final DirectoryConfigurationService configs = mock(DirectoryConfigurationService.class);
    private final FederationConnectionDao connections = mock(FederationConnectionDao.class);
    private final FederatedIdentityDao identities = mock(FederatedIdentityDao.class);
    private final DirectoryWriteDao writes = mock(DirectoryWriteDao.class);
    private final DirectoryObjectDao objects = mock(DirectoryObjectDao.class);
    private final DirectoryReferenceDao references = mock(DirectoryReferenceDao.class);
    private final DirectoryLoginSubjectService service =
            new DirectoryLoginSubjectService(
                    subjects,
                    configs,
                    connections,
                    identities,
                    writes,
                    new DirectoryMappingService(),
                    objects,
                    references);
    private final DirectoryConfigurationDO row = new DirectoryConfigurationDO();
    private final DirectorySourceDO source = source("SCIM", "directory-tenant");
    private final FederationConnectionDO connection = connection("OIDC", "https://idp", null, null);

    @BeforeEach
    void setUp() {
        row.setVersion(2L);
        when(configs.required(1L)).thenReturn(row);
        when(configs.config(row))
                .thenReturn(
                        Map.of(
                                "loginIssuer",
                                "https://idp",
                                "loginSubjectPath",
                                "externalId",
                                "loginSubjectEncoding",
                                "NONE"));
        when(connections.findById(7L)).thenReturn(connection);
    }

    @Test
    void policyForCoversExplicitValidationAndImplicitNativeMappings() {
        assertNull(DirectoryLoginSubjectService.policyFor(source, null, Map.of()));

        var explicit =
                DirectoryLoginSubjectService.policyFor(
                        source,
                        connection,
                        Map.of(
                                "loginIssuer",
                                "https://idp",
                                "loginSubjectPath",
                                "externalId"));
        assertNotNull(explicit);
        assertEquals(7L, explicit.connectionId());
        assertEquals("https://idp", explicit.issuer());
        assertEquals("externalId", explicit.path());
        assertEquals("NONE", explicit.encoding());
        assertFalse(explicit.nativeIdentity());

        assertNotNull(
                DirectoryLoginSubjectService.policyFor(
                        source,
                        connection,
                        Map.of(
                                "loginIssuer",
                                "https://idp",
                                "loginSubjectPath",
                                DirectoryLoginSubjectService.EXTENSION + ":stableSubject")));

        // Missing path, missing issuer and issuer mismatch all yield no policy.
        assertNull(DirectoryLoginSubjectService.policyFor(source, connection, Map.of()));
        assertNull(
                DirectoryLoginSubjectService.policyFor(
                        source, connection, Map.of("loginSubjectPath", "externalId")));
        assertNull(
                DirectoryLoginSubjectService.policyFor(
                        source,
                        connection,
                        Map.of(
                                "loginIssuer",
                                "https://other",
                                "loginSubjectPath",
                                "externalId")));

        // Unsupported path, unknown encoding and non-AD encodings are rejected.
        assertThrows(
                RuntimeException.class,
                () ->
                        DirectoryLoginSubjectService.policyFor(
                                source,
                                connection,
                                Map.of(
                                        "loginIssuer",
                                        "https://idp",
                                        "loginSubjectPath",
                                        "userId")));
        assertThrows(
                RuntimeException.class,
                () ->
                        DirectoryLoginSubjectService.policyFor(
                                source,
                                connection,
                                Map.of(
                                        "loginIssuer",
                                        "https://idp",
                                        "loginSubjectPath",
                                        "externalId",
                                        "loginSubjectEncoding",
                                        "BOGUS")));
        assertThrows(
                RuntimeException.class,
                () ->
                        DirectoryLoginSubjectService.policyFor(
                                source,
                                connection,
                                Map.of(
                                        "loginIssuer",
                                        "https://idp",
                                        "loginSubjectPath",
                                        "externalId",
                                        "loginSubjectEncoding",
                                        "AD_GUID_BASE64URL")));

        for (String[] entry :
                new String[][] {
                    {"DINGTALK", "userid"},
                    {"WECOM", "userid"},
                    {"FEISHU", "user_id"},
                    {"LDAP", "entryUUID"},
                    {"AD", "objectGUID"}
                }) {
            var nativeSource = source(entry[0], "tenant-a");
            var nativeConnection = connection(entry[0], "tenant-a", null, null);
            var policy =
                    DirectoryLoginSubjectService.policyFor(
                            nativeSource, nativeConnection, Map.of());
            assertNotNull(policy, entry[0]);
            assertEquals(entry[1], policy.path(), entry[0]);
            assertEquals("tenant-a", policy.issuer(), entry[0]);
            assertTrue(policy.nativeIdentity(), entry[0]);
            assertEquals(
                    entry[0].equals("AD") ? "AD_GUID_BASE64URL" : "NONE",
                    policy.encoding(),
                    entry[0]);
        }

        // Tenant mismatch never falls back to an implicit mapping.
        assertNull(
                DirectoryLoginSubjectService.policyFor(
                        source("DINGTALK", "other"),
                        connection("DINGTALK", "tenant-a", null, null),
                        Map.of()));
        // Unknown native type has no implicit path.
        assertNull(
                DirectoryLoginSubjectService.policyFor(
                        source("OTHER", "tenant-a"),
                        connection("OTHER", "tenant-a", null, null),
                        Map.of()));
    }

    @Test
    void policyForCoversFeishuOpenIdIssuerAppBindingAndAdEncoding() {
        var feishu = source("FEISHU", "tenant:app:cli_1");
        var appConnection = connection("FEISHU", "tenant", "open_id", "cli_1");
        var implicit = DirectoryLoginSubjectService.policyFor(feishu, appConnection, Map.of());
        assertNotNull(implicit);
        assertEquals("user_id", implicit.path());
        assertEquals("tenant:app:cli_1", implicit.issuer());

        var openId =
                DirectoryLoginSubjectService.policyFor(
                        feishu,
                        appConnection,
                        Map.of(
                                "loginIssuer",
                                "tenant:app:cli_1",
                                "loginSubjectPath",
                                "open_id",
                                "loginSubjectEncoding",
                                "NONE",
                                "appId",
                                "cli_1"));
        assertNotNull(openId);
        assertEquals("open_id", openId.path());
        assertFalse(openId.nativeIdentity());
        assertThrows(
                RuntimeException.class,
                () ->
                        DirectoryLoginSubjectService.policyFor(
                                feishu,
                                appConnection,
                                Map.of(
                                        "loginIssuer",
                                        "tenant:app:cli_1",
                                        "loginSubjectPath",
                                        "open_id",
                                        "loginSubjectEncoding",
                                        "NONE",
                                        "appId",
                                        "cli_other")));

        var ad = source("AD", "dc=example");
        var adConnection = connection("AD", "ldap://ad", null, null);
        var adPolicy =
                DirectoryLoginSubjectService.policyFor(
                        ad,
                        adConnection,
                        Map.of(
                                "loginIssuer",
                                "ldap://ad",
                                "loginSubjectPath",
                                "objectGUID",
                                "loginSubjectEncoding",
                                "AD_GUID_BASE64"));
        assertNotNull(adPolicy);
        assertEquals("AD_GUID_BASE64", adPolicy.encoding());
        assertEquals("objectGUID", adPolicy.path());
    }

    @Test
    void policyInstanceReadsConfigurationRow() {
        var policy = service.policy(source, connection);
        assertNotNull(policy);
        assertEquals(7L, policy.connectionId());
        verify(configs).required(1L);
        verify(configs).config(row);
    }

    @Test
    void prepareReturnsNullWhenSourceHasNoConnectionOrPolicyIsUnconfigured() {
        var unlinked = source("SCIM", "directory-tenant");
        unlinked.setConnectionId(null);
        assertNull(service.prepare(unlinked, obey("externalId", "employee-1")));

        var noPolicy = source("SCIM", "directory-tenant");
        when(configs.config(row)).thenReturn(Map.of("loginIssuer", "https://idp"));
        assertNull(service.prepare(noPolicy, obey("externalId", "employee-1")));
    }

    @Test
    void prepareRequiresExistingConnectionRow() {
        when(connections.findById(7L)).thenReturn(null);
        RuntimeException failure =
                assertThrows(RuntimeException.class, () -> service.prepare(source, obey("externalId", "e")));
        assertTrue(failure instanceof BizException);
        assertEquals("36002", ((BizException) failure).getCode());
    }

    @Test
    void prepareRecordsUnresolvedReferenceWhenSubjectValueIsMissing() {
        assertNull(service.prepare(source, obey(null, null)));
        verify(references).unresolved(1L, "u1", "externalId", "LOGIN_SUBJECT", 2L);
    }

    @Test
    void prepareRejectsNonStringBlankAndOversizedSubjectValues() {
        for (Object value :
                new Object[] {42, "   ", "x".repeat(1025), Map.of("a", "b")}) {
            assertThrows(
                    RuntimeException.class,
                    () -> service.prepare(source, obey("externalId", value)),
                    "expected rejection for " + value);
        }
    }

    @Test
    void prepareEncodesAdGuidsAndInsertsNewRow() {
        var ad = source("AD", "dc=example");
        var adConnection = connection("AD", "ldap://ad", null, null);
        when(connections.findById(7L)).thenReturn(adConnection);
        String guid = "00112233-4455-6677-8899-aabbccddeeff";
        String url = "MyIRAFVEd2aImaq7zN3u_w";
        String base64 = java.util.Base64.getEncoder().encodeToString(
                java.util.Base64.getUrlDecoder().decode(url));
        for (String[] variant :
                new String[][] {
                    {"AD_GUID_BASE64URL", url},
                    {"AD_GUID_BASE64", base64},
                    {"AD_GUID_TEXT_UPPERCASE", guid.toUpperCase(java.util.Locale.ROOT)}
                }) {
            when(configs.config(row))
                    .thenReturn(
                            Map.of(
                                    "loginIssuer",
                                    "ldap://ad",
                                    "loginSubjectPath",
                                    "objectGUID",
                                    "loginSubjectEncoding",
                                    variant[0]));
            var proof = service.prepare(ad, obey("objectGUID", guid));
            assertNotNull(proof, variant[0]);
            assertEquals(variant[1], proof.getSubject(), variant[0]);
            assertEquals("ldap://ad", proof.getIssuer());
            assertEquals("u1", proof.getUserExternalId());
            assertEquals(2L, proof.getConfigVersion());
        }
        verify(subjects, times(3)).insert(any());
    }

    @Test
    void prepareReturnsExistingRowWhenBindingMatches() {
        var existing = existing("employee-42", "https://idp", 7L);
        when(subjects.object(1L, "u1")).thenReturn(existing);
        assertSame(existing, service.prepare(source, obey("externalId", "employee-42")));
        verify(subjects, never()).insert(any());
    }

    @Test
    void prepareRejectsChangedSubjectIssuerOrConnectionForExistingRow() {
        for (var mismatch : new int[] {0, 1, 2}) {
            var existing = existing("stored", "https://idp", 7L);
            if (mismatch == 0) existing.setSubject("old");
            if (mismatch == 1) existing.setIssuer("https://other");
            if (mismatch == 2) existing.setConnectionId(8L);
            when(subjects.object(1L, "u1")).thenReturn(existing);
            BizException failure =
                    assertThrows(
                            BizException.class,
                            () -> service.prepare(source, obey("externalId", "employee-42")),
                            "mismatch " + mismatch);
            assertEquals("36006", failure.getCode());
        }
    }

    @Test
    void prepareRejectsIdentityBindingOwnedByAnotherUser() {
        var binding = new FederatedIdentityDO();
        binding.setUserId(10L);
        when(identities.findBinding(7L, "https://idp", "employee-42")).thenReturn(binding);
        var link = new DirectoryUserLinkDO();
        link.setUserId(11L);
        when(writes.link(1L, "u1")).thenReturn(link);
        BizException failure =
                assertThrows(
                        BizException.class,
                        () -> service.prepare(source, obey("externalId", "employee-42")));
        assertEquals("36006", failure.getCode());

        link.setUserId(10L);
        assertNotNull(service.prepare(source, obey("externalId", "employee-42")));
        verify(subjects).insert(any());
    }

    @Test
    void prepareMapsDuplicateInsertToConflict() {
        when(subjects.insert(any())).thenThrow(new DuplicateKeyException("dup"));
        BizException failure =
                assertThrows(
                        BizException.class,
                        () -> service.prepare(source, obey("externalId", "employee-42")));
        assertEquals("36006", failure.getCode());
    }

    @Test
    void reindexLocksSourceAndSkipsWhenMissingOrUnlinked() {
        var unlinked = source("SCIM", "directory-tenant");
        when(writes.lockSource(1L)).thenReturn(null);
        assertThrows(RuntimeException.class, () -> service.reindex(1L));

        unlinked.setConnectionId(null);
        when(writes.lockSource(1L)).thenReturn(unlinked);
        var user = new DirectoryObjectDO();
        user.setObjectType("USER");
        user.setExternalId("u1");
        user.setAttributesJson(JSON.toJSONString(Map.of("externalId", "employee-42")));
        var group = new DirectoryObjectDO();
        group.setObjectType("GROUP");
        group.setExternalId("g1");
        when(objects.listBySource(1L)).thenReturn(List.of(user, group));
        assertDoesNotThrow(() -> service.reindex(1L));
    }

    @Test
    void encodeCoversNoneAdVariantsAndErrors() {
        assertEquals("value", DirectoryLoginSubjectService.encode("SCIM", "value", "NONE"));
        assertThrows(
                RuntimeException.class,
                () -> DirectoryLoginSubjectService.encode("SCIM", "value", "AD_GUID_BASE64URL"));
        String guid = "00112233-4455-6677-8899-aabbccddeeff";
        assertEquals(
                "MyIRAFVEd2aImaq7zN3u_w",
                DirectoryLoginSubjectService.encode("AD", guid, "AD_GUID_BASE64URL"));
        assertEquals(
                guid.toUpperCase(java.util.Locale.ROOT),
                DirectoryLoginSubjectService.encode("AD", guid, "AD_GUID_TEXT_UPPERCASE"));
        assertThrows(
                RuntimeException.class,
                () -> DirectoryLoginSubjectService.encode("AD", guid, "BOGUS"));
    }

    private DirectoryObjectDO obey(String key, Object value) {
        var object = new DirectoryObjectDO();
        object.setObjectType("USER");
        object.setExternalId("u1");
        object.setActive(1);
        if (key != null) object.setAttributesJson(JSON.toJSONString(Map.of(key, value)));
        else object.setAttributesJson("{}");
        return object;
    }

    private DirectoryLoginSubjectDO existing(String subject, String issuer, Long connectionId) {
        var existing = new DirectoryLoginSubjectDO();
        existing.setSourceId(1L);
        existing.setSubject(subject);
        existing.setIssuer(issuer);
        existing.setConnectionId(connectionId);
        existing.setUserExternalId("u1");
        return existing;
    }

    private static DirectorySourceDO source(String type, String tenant) {
        var s = new DirectorySourceDO();
        s.setId(1L);
        s.setSourceType(type);
        s.setConnectionId(7L);
        s.setTenantScope(tenant);
        return s;
    }

    private static FederationConnectionDO connection(
            String protocol, String issuer, String subjectClaim, String clientId) {
        var c = new FederationConnectionDO();
        c.setId(7L);
        c.setProtocol(protocol);
        c.setIssuer(issuer);
        c.setSubjectClaim(subjectClaim);
        c.setClientId(clientId);
        return c;
    }
}
