package com.aliyun.autowonder.auth.directory;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.aliyun.autowonder.auth.directory.dto.CreateDirectorySourceRequest;
import com.aliyun.autowonder.auth.directory.dto.DirectoryConfigurationRequest;
import com.aliyun.autowonder.auth.directory.dto.DirectorySourceVO;
import com.aliyun.autowonder.auth.directory.dto.UpdateDirectorySourceRequest;
import com.aliyun.autowonder.auth.federation.FederationConnectionDO;
import com.aliyun.autowonder.auth.federation.FederationConnectionDao;
import com.aliyun.autowonder.branding.PlatformBrandingService;
import com.aliyun.autowonder.common.error.BizException;
import com.aliyun.autowonder.json.JSON;
import com.aliyun.autowonder.security.crypto.SecretCrypto;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.*;

/** Branch coverage for directory source creation, configuration save/rollback and SCIM token lifecycle. */
class DirectoryConfigurationServiceBranchTest {

    private static final class Fixture {
        final DirectoryWriteDao dao = mock(DirectoryWriteDao.class);
        final DirectorySourceService sources = mock(DirectorySourceService.class);
        final FederationConnectionDao connections = mock(FederationConnectionDao.class);
        final SecretCrypto keys = mock(SecretCrypto.class);
        final DirectoryAuditService audits = mock(DirectoryAuditService.class);
        final DirectoryLoginSubjectDao loginSubjects = mock(DirectoryLoginSubjectDao.class);
        final DirectoryEventDao events = mock(DirectoryEventDao.class);
        final PlatformBrandingService branding = mock(PlatformBrandingService.class);
        final DirectoryScheduleDao schedule = mock(DirectoryScheduleDao.class);
        final DirectoryConfigurationService service;
        DirectoryConfigurationDO row;

        Fixture() {
            service =
                    new DirectoryConfigurationService(
                            dao,
                            sources,
                            connections,
                            keys,
                            new DirectoryMappingService());
            ReflectionTestUtils.setField(service, "audits", audits);
            ReflectionTestUtils.setField(service, "loginSubjects", loginSubjects);
            ReflectionTestUtils.setField(service, "events", events);
            ReflectionTestUtils.setField(service, "branding", branding);
            ReflectionTestUtils.setField(service, "schedule", schedule);
        }
    }

    @Test
    void createValidatesRequestFieldsAndConnectionOwnership() {
        var f = new Fixture();
        assertThrows(BizException.class, () -> f.service.create(null));

        assertThrows(
                BizException.class,
                () -> f.service.create(create(null, "SCIM", "tenant", null)));
        assertThrows(
                BizException.class,
                () -> f.service.create(create("   ", "SCIM", "tenant", null)));
        assertThrows(
                BizException.class,
                () -> f.service.create(create("x".repeat(129), "SCIM", "tenant", null)));
        assertThrows(
                BizException.class,
                () -> f.service.create(create("name", "UNKNOWN", "tenant", null)));
        assertThrows(
                BizException.class, () -> f.service.create(create("name", "SCIM", null, null)));
        assertThrows(
                BizException.class, () -> f.service.create(create("name", "SCIM", " ", null)));
        assertThrows(
                BizException.class,
                () ->
                        f.service.create(
                                create("name", "SCIM", "t".repeat(256), null)));

        when(f.connections.findById(9L)).thenReturn(null);
        assertThrows(
                BizException.class,
                () -> f.service.create(create("name", "SCIM", "tenant", 9L)));

        when(f.connections.findById(9L)).thenReturn(connection(9L));
        when(f.sources.listSourceDetails()).thenReturn(List.of(vo(9L)));
        assertThrows(
                BizException.class,
                () -> f.service.create(create("name", "SCIM", "tenant", 9L)));

        when(f.sources.listSourceDetails()).thenReturn(List.of(vo(8L)));
        when(f.dao.lockAuthority()).thenReturn(null);
        when(f.dao.insertSource(any()))
                .thenAnswer(
                        call -> {
                            DirectorySourceDO source = call.getArgument(0);
                            source.setId(1L);
                            return 1;
                        });
        var created = vo(null);
        when(f.sources.getSource(1L)).thenReturn(created);

        var result = f.service.create(create("  Name  ", "SCIM", " tenant ", 9L));

        assertSame(created, result);
        var sourceCaptor = ArgumentCaptor.forClass(DirectorySourceDO.class);
        verify(f.dao).insertSource(sourceCaptor.capture());
        assertEquals("Name", sourceCaptor.getValue().getName());
        assertEquals("tenant", sourceCaptor.getValue().getTenantScope());
        assertEquals(0, sourceCaptor.getValue().getEnabled());
        assertEquals(9L, sourceCaptor.getValue().getConnectionId());

        var configCaptor = ArgumentCaptor.forClass(DirectoryConfigurationDO.class);
        verify(f.dao).saveConfiguration(configCaptor.capture());
        verify(f.dao).saveConfigurationHistory(configCaptor.getValue());
        assertEquals(1L, configCaptor.getValue().getSourceId());
        assertEquals(1L, configCaptor.getValue().getVersion());
        assertEquals("{}", configCaptor.getValue().getConfigJson());
        assertTrue(configCaptor.getValue().getMappingsJson().contains("externalId"));
        verify(f.audits).write(1L, null, 1L, "SOURCE_CREATED", null, null, null, null);
    }

    @Test
    void createWorksWithUnknownSoleConnectionAndWithoutAuditService() {
        var f = new Fixture();
        ReflectionTestUtils.setField(f.service, "audits", null);
        when(f.dao.lockAuthority()).thenReturn(null);
        when(f.dao.insertSource(any()))
                .thenAnswer(
                        call -> {
                            DirectorySourceDO source = call.getArgument(0);
                            source.setId(2L);
                            return 1;
                        });
        var created = vo(null);
        when(f.sources.getSource(2L)).thenReturn(created);

        var result = f.service.create(create("LDAP staff", "LDAP", "dc=example", null));

        assertSame(created, result);
        verify(f.dao).saveConfigurationHistory(any());
        verifyNoInteractions(f.audits);
    }

    @Test
    void currentProjectsScheduleEventsBrandingAndLoginSubjectMapping() {
        var f = new Fixture();
        var source = source(1L, "SCIM", 0, 7L);
        when(f.sources.findRequired(1L)).thenReturn(source);
        var row = row();
        row.setConfigJson(
                JSON.toJSONString(
                        Map.of(
                                "loginIssuer", "https://idp.example.test",
                                "loginSubjectPath", "externalId",
                                "loginSubjectEncoding", "NONE")));
        row.setCredentialRef("enc");
        when(f.dao.configuration(1L)).thenReturn(row);
        when(f.schedule.state(1L)).thenReturn(Map.of("last_status", "SUCCEEDED"));
        var credential = new DirectoryEventCredentialDO();
        credential.setTokenRef("  ");
        when(f.events.credential(1L)).thenReturn(credential);
        when(f.branding.effectivePublicBaseUrl()).thenReturn("https://aw.example.test");
        when(f.connections.findById(7L)).thenReturn(connection("OIDC", "https://idp.example.test"));

        var view = f.service.current(1L);

        assertEquals(1L, ((Number) view.get("sourceId")).longValue());
        assertNotNull(view.get("schedule"));
        assertEquals(false, view.get("eventCredentialConfigured"));
        assertEquals(
                "https://aw.example.test/api/directory/events/1", view.get("eventCallbackUrl"));
        assertEquals(2L, ((Number) view.get("version")).longValue());
        assertEquals(2L, ((Number) view.get("checkedVersion")).longValue());
        assertTrue(view.containsKey("config"));
        assertEquals(true, view.get("loginSubjectMappingConfigured"));
        assertEquals(false, view.get("loginSubjectMappingRequired"));
        assertNotNull(view.get("mappings"));
        assertEquals(true, view.get("credentialConfigured"));

        credential.setTokenRef("secret-ref");
        var configured = f.service.current(1L);
        assertEquals(true, configured.get("eventCredentialConfigured"));

        when(f.connections.findById(7L)).thenReturn(connection("OIDC", "https://other.test"));
        var mismatched = f.service.current(1L);
        assertEquals(false, mismatched.get("loginSubjectMappingConfigured"));
        assertEquals(true, mismatched.get("loginSubjectMappingRequired"));

        when(f.connections.findById(7L)).thenReturn(null);
        var noConnection = f.service.current(1L);
        assertEquals(false, noConnection.get("loginSubjectMappingConfigured"));
    }

    @Test
    void currentInvalidLoginPolicyIsReportedAsNotAssociated() {
        var f = new Fixture();
        var source = source(1L, "SCIM", 0, 7L);
        when(f.sources.findRequired(1L)).thenReturn(source);
        var row = row();
        row.setConfigJson(
                JSON.toJSONString(
                        Map.of(
                                "loginIssuer", "https://idp.example.test",
                                "loginSubjectPath", "not-an-allowed-path")));
        when(f.dao.configuration(1L)).thenReturn(row);
        when(f.connections.findById(7L)).thenReturn(connection("OIDC", "https://idp.example.test"));

        var view = f.service.current(1L);

        assertEquals(false, view.get("loginSubjectMappingConfigured"));
        assertEquals(true, view.get("loginSubjectMappingRequired"));
    }

    @Test
    void currentOmitsOptionalSectionsWhenCollaboratorsAndSourceAreAbsent() {
        var f = new Fixture();
        ReflectionTestUtils.setField(f.service, "schedule", null);
        ReflectionTestUtils.setField(f.service, "events", null);
        ReflectionTestUtils.setField(f.service, "branding", null);
        when(f.sources.findRequired(1L)).thenReturn(null);
        var row = row();
        row.setCredentialRef(null);
        when(f.dao.configuration(1L)).thenReturn(row);

        var view = f.service.current(1L);

        assertFalse(view.containsKey("schedule"));
        assertFalse(view.containsKey("eventCredentialConfigured"));
        assertFalse(view.containsKey("eventCallbackUrl"));
        assertFalse(view.containsKey("loginSubjectMappingConfigured"));
        assertFalse(view.containsKey("loginSubjectMappingRequired"));
        assertEquals(false, view.get("credentialConfigured"));
        assertEquals(Map.of(), view.get("config"));
    }

    @Test
    void saveRejectsStaleOrNullRequestsAndUnknownSource() {
        var f = new Fixture();
        when(f.dao.lockAuthority()).thenReturn(null);
        when(f.dao.lockSource(1L)).thenReturn(null);
        assertThrows(
                BizException.class,
                () -> f.service.save(1L, new DirectoryConfigurationRequest()));

        var source = source(1L, "SCIM", 0, null);
        when(f.dao.lockSource(1L)).thenReturn(source);
        when(f.dao.configuration(1L)).thenReturn(row());
        assertThrows(BizException.class, () -> f.service.save(1L, null));

        var request = new DirectoryConfigurationRequest();
        request.setExpectedVersion(1L);
        assertThrows(BizException.class, () -> f.service.save(1L, request));
    }

    @Test
    void saveRejectsUnknownConfigKeysAndOversizeConfig() {
        var f = saveFixture("SCIM", null, 0);
        var request = new DirectoryConfigurationRequest();
        request.setExpectedVersion(2L);
        request.setConfig(Map.of("secret", "value"));
        assertThrows(BizException.class, () -> f.service.save(1L, request));

        var oversize = new DirectoryConfigurationRequest();
        oversize.setExpectedVersion(2L);
        oversize.setConfig(Map.of("url", "x".repeat(33000)));
        assertThrows(BizException.class, () -> f.service.save(1L, oversize));
        verify(f.dao, never()).saveConfiguration(any());
    }

    @Test
    void saveRejectsLoginSubjectChangesWhileEvidenceExistsAndAllowsUnchangedThenMigratesRules() {
        var f = saveFixture("SCIM", null, 0);
        var row = f.row;
        row.setConfigJson(
                JSON.toJSONString(
                        Map.of(
                                "loginIssuer", "issuer",
                                "loginSubjectPath", "path",
                                "loginSubjectEncoding", "NONE")));
        when(f.loginSubjects.count(1L)).thenReturn(1L);

        var request = new DirectoryConfigurationRequest();
        request.setExpectedVersion(2L);
        request.setConfig(
                Map.of(
                        "loginIssuer", "issuer",
                        "loginSubjectPath", "path",
                        "loginSubjectEncoding", "BASE64"));
        assertThrows(BizException.class, () -> f.service.save(1L, request));

        var mappings = new ArrayList<Map<String, Object>>();
        mappings.add(rule("displayName", "name"));
        mappings.add(rule("externalId", "id"));
        var unchanged = new DirectoryConfigurationRequest();
        unchanged.setExpectedVersion(2L);
        unchanged.setConfig(
                Map.of(
                        "loginIssuer", "issuer",
                        "loginSubjectPath", "path",
                        "loginSubjectEncoding", "NONE"));
        unchanged.setMappings(mappings);

        var view = f.service.save(1L, unchanged);

        assertEquals(3L, ((Number) view.get("version")).longValue());
        assertNull(view.get("checkedVersion"));
        assertTrue(row.getMappingsJson().contains("\"target\":\"nickname\""));
        assertFalse(row.getMappingsJson().contains("displayName"));
        verify(f.loginSubjects).version(1L, 3L);
        verify(f.audits).write(1L, null, 3L, "CONFIGURATION_UPDATED", null, null, null, null);
    }

    @Test
    void saveValidatesPolicyForLinkedConnection() {
        var f = saveFixture("SCIM", null, 0);
        var source = source(1L, "SCIM", 0, 7L);
        when(f.dao.lockSource(1L)).thenReturn(source);
        when(f.connections.findById(7L)).thenReturn(connection("OIDC", "https://idp.example.test"));
        var request = new DirectoryConfigurationRequest();
        request.setExpectedVersion(2L);
        request.setConfig(
                Map.of(
                        "loginIssuer", "https://idp.example.test",
                        "loginSubjectPath", "bad-path"));
        assertThrows(BizException.class, () -> f.service.save(1L, request));
        verify(f.dao, never()).saveConfiguration(any());

        var valid = new DirectoryConfigurationRequest();
        valid.setExpectedVersion(2L);
        valid.setConfig(
                Map.of(
                        "loginIssuer", "https://idp.example.test",
                        "loginSubjectPath", "externalId"));
        var view = f.service.save(1L, valid);
        assertEquals(3L, ((Number) view.get("version")).longValue());
    }

    @Test
    void saveRejectsInvalidMappingsAndWrongStableIdAttribute() {
        var f = saveFixture("LDAP", null, 0);
        var request = new DirectoryConfigurationRequest();
        request.setExpectedVersion(2L);
        request.setMappings(List.of(rule("nickname", "name")));
        assertThrows(BizException.class, () -> f.service.save(1L, request));

        var wrongStable = new DirectoryConfigurationRequest();
        wrongStable.setExpectedVersion(2L);
        wrongStable.setConfig(Map.of("stableIdAttribute", "uid"));
        assertThrows(BizException.class, () -> f.service.save(1L, wrongStable));

        var rightStable = new DirectoryConfigurationRequest();
        rightStable.setExpectedVersion(2L);
        rightStable.setConfig(Map.of("stableIdAttribute", "entryUUID"));
        var view = f.service.save(1L, rightStable);
        assertEquals(3L, ((Number) view.get("version")).longValue());

        var ad = saveFixture("AD", null, 0);
        var adWrong = new DirectoryConfigurationRequest();
        adWrong.setExpectedVersion(2L);
        adWrong.setConfig(Map.of("stableIdAttribute", "entryUUID"));
        assertThrows(BizException.class, () -> ad.service.save(1L, adWrong));

        var adRight = new DirectoryConfigurationRequest();
        adRight.setExpectedVersion(2L);
        adRight.setConfig(Map.of("stableIdAttribute", "objectGUID"));
        var adView = ad.service.save(1L, adRight);
        assertEquals(3L, ((Number) adView.get("version")).longValue());
    }

    @Test
    void saveAuthoritativeClaimTransferRejectAndReleaseAuthority() {
        var rejected = saveFixture("SCIM", 5L, 0);
        var claim = new DirectoryConfigurationRequest();
        claim.setExpectedVersion(2L);
        claim.setConfig(Map.of("authoritative", true));
        assertThrows(BizException.class, () -> rejected.service.save(1L, claim));

        var claimed = saveFixture("SCIM", null, 0);
        claimed.service.save(1L, claim);
        verify(claimed.dao).authority(1L);

        var released = saveFixture("SCIM", 1L, 0);
        var nonAuthoritative = new DirectoryConfigurationRequest();
        nonAuthoritative.setExpectedVersion(2L);
        nonAuthoritative.setConfig(Map.of("authoritative", false));
        released.service.save(1L, nonAuthoritative);
        verify(released.dao).authority(isNull());

        var untouched = saveFixture("SCIM", 5L, 0);
        untouched.service.save(1L, nonAuthoritative);
        verify(untouched.dao, never()).authority(any());
    }

    @Test
    void saveHandlesCredentialClearEncryptBlankAndPauseEnabledSource() {
        var f = saveFixture("SCIM", null, 1);
        var clearWithValue = new DirectoryConfigurationRequest();
        clearWithValue.setExpectedVersion(2L);
        clearWithValue.setClearCredential(true);
        clearWithValue.setCredential("replacement");
        assertThrows(BizException.class, () -> f.service.save(1L, clearWithValue));

        var row = f.row;
        row.setCredentialRef("old-ref");
        var clear = new DirectoryConfigurationRequest();
        clear.setExpectedVersion(2L);
        clear.setClearCredential(true);
        f.service.save(1L, clear);
        assertNull(row.getCredentialRef());
        verify(f.keys, never()).encrypt(anyString());

        var blank = saveFixture("SCIM", null, 0);
        var blankCredential = new DirectoryConfigurationRequest();
        blankCredential.setExpectedVersion(2L);
        blankCredential.setCredential("   ");
        blank.service.save(1L, blankCredential);
        verify(blank.keys, never()).encrypt(anyString());

        var encrypted = saveFixture("SCIM", null, 0);
        when(encrypted.keys.encrypt("secret")).thenReturn("encrypted-ref");
        var withCredential = new DirectoryConfigurationRequest();
        withCredential.setExpectedVersion(2L);
        withCredential.setCredential("secret");
        encrypted.service.save(1L, withCredential);
        assertEquals("encrypted-ref", encrypted.row.getCredentialRef());
        verify(encrypted.keys).encrypt("secret");

        ArgumentCaptor<UpdateDirectorySourceRequest> pause =
                ArgumentCaptor.forClass(UpdateDirectorySourceRequest.class);
        verify(f.sources).updateSource(eq(1L), pause.capture());
        assertEquals(0, pause.getValue().getEnabled());
        verify(blank.sources, never()).updateSource(anyLong(), any());
    }

    @Test
    void saveWithoutLoginSubjectsOrAuditsStillSucceeds() {
        var f = saveFixture("SCIM", null, 0);
        ReflectionTestUtils.setField(f.service, "loginSubjects", null);
        ReflectionTestUtils.setField(f.service, "audits", null);
        var request = new DirectoryConfigurationRequest();
        request.setExpectedVersion(2L);
        request.setConfig(null);
        request.setMappings(null);

        var view = f.service.save(1L, request);

        assertEquals(3L, ((Number) view.get("version")).longValue());
        verify(f.dao).saveConfigurationHistory(any());
        verifyNoInteractions(f.audits);
    }

    @Test
    void rollbackRejectsUnknownHistoryAndSavesHistoricalConfiguration() {
        var f = new Fixture();
        when(f.dao.historicalConfiguration(1L, 1L)).thenReturn(null);
        assertThrows(BizException.class, () -> f.service.rollback(1L, 1L, 2L));

        var old = row();
        old.setVersion(1L);
        when(f.dao.historicalConfiguration(1L, 1L)).thenReturn(old);
        when(f.dao.lockAuthority()).thenReturn(null);
        var source = source(1L, "SCIM", 0, null);
        when(f.dao.lockSource(1L)).thenReturn(source);
        var current = row();
        when(f.dao.configuration(1L)).thenReturn(current);
        when(f.sources.findRequired(1L)).thenReturn(source);

        var view = f.service.rollback(1L, 1L, 2L);

        assertEquals(3L, ((Number) view.get("version")).longValue());
        verify(f.dao).saveConfiguration(current);
        verify(f.dao).saveConfigurationHistory(current);
    }

    @Test
    void requiredConfigRulesAndSecretHandleMissingRowAndCredential() {
        var f = new Fixture();
        when(f.dao.configuration(1L)).thenReturn(null);
        assertThrows(BizException.class, () -> f.service.required(1L));

        var row = row();
        row.setConfigJson("{}");
        row.setMappingsJson("[{\"target\":\"externalId\",\"sourcePath\":\"id\"}]");
        assertEquals(Map.of(), f.service.config(row));
        assertEquals(1, f.service.rules(row).size());
        assertThrows(BizException.class, () -> f.service.secret(row));

        row.setCredentialRef("ref");
        when(f.keys.decrypt("ref")).thenReturn("plain");
        assertEquals("plain", f.service.secret(row));
        verify(f.keys).decrypt("ref");
    }

    @Test
    void issueTokenValidatesScimSourceAndStoresOnlyDigestAndHint() {
        var f = new Fixture();
        when(f.dao.lockSource(1L)).thenReturn(null);
        assertThrows(BizException.class, () -> f.service.issueToken(1L, "https://aw.test"));

        when(f.dao.lockSource(1L)).thenReturn(source(1L, "LDAP", 0, null));
        assertThrows(BizException.class, () -> f.service.issueToken(1L, "https://aw.test"));

        when(f.dao.lockSource(1L)).thenReturn(source(1L, "SCIM", 0, null));
        var row = row();
        when(f.dao.configuration(1L)).thenReturn(row);

        var result = f.service.issueToken(1L, "https://aw.test");

        String token = (String) result.get("token");
        assertNotNull(token);
        assertEquals(43, token.length());
        String hint = "****" + token.substring(token.length() - 4);
        assertEquals(hint, result.get("credentialHint"));
        assertEquals("https://aw.test/api/scim/v2/1", result.get("baseUrl"));
        verify(f.dao).credential(1L, DirectoryConfigurationService.digest(token), hint);
        assertNull(row.getCheckedVersion());
        verify(f.dao).saveConfiguration(row);
        verify(f.audits).write(1L, null, 2L, "CREDENTIAL_ROTATED", null, null, null, null);
    }

    @Test
    void revokeTokenClearsCredentialAndAuditsEvenWithoutAuditService() {
        var f = new Fixture();
        when(f.sources.findRequired(1L)).thenReturn(source(1L, "SCIM", 0, null));
        var row = row();
        when(f.dao.configuration(1L)).thenReturn(row);

        f.service.revokeToken(1L);

        verify(f.dao).lockSource(1L);
        verify(f.dao).credential(1L, null, null);
        verify(f.audits).write(1L, null, 2L, "CREDENTIAL_REVOKED", null, null, null, null);

        ReflectionTestUtils.setField(f.service, "audits", null);
        f.service.revokeToken(1L);
        verify(f.dao, times(2)).credential(1L, null, null);
        verifyNoMoreInteractions(f.audits);
    }

    @Test
    void digestMatchesKnownSha256Vector() {
        assertEquals(
                "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
                DirectoryConfigurationService.digest("abc"));
    }

    @Test
    void defaultMappingsMatchEachProtocolFieldLayout() {
        var service =
                new DirectoryConfigurationService(
                        mock(DirectoryWriteDao.class),
                        mock(DirectorySourceService.class),
                        mock(FederationConnectionDao.class),
                        mock(SecretCrypto.class),
                        new DirectoryMappingService());

        var dingtalk = service.defaultMappings("DINGTALK");
        assertEquals("userid", path(dingtalk, "externalId"));
        assertEquals("name", path(dingtalk, "nickname"));
        assertEquals("email", path(dingtalk, "email"));
        assertEquals("mobile", path(dingtalk, "phone"));
        assertEquals("dept_id_list", path(dingtalk, "departmentIds"));
        assertEquals("manager_userid", path(dingtalk, "managerId"));
        assertEquals("main_dept_id", path(dingtalk, "primaryDepartmentId"));

        var wecom = service.defaultMappings("WECOM");
        assertEquals("userid", path(wecom, "externalId"));
        assertEquals("department", path(wecom, "departmentIds"));
        assertEquals("direct_leader", path(wecom, "managerId"));
        assertEquals("main_department", path(wecom, "primaryDepartmentId"));

        var feishu = service.defaultMappings("FEISHU");
        assertEquals("user_id", path(feishu, "externalId"));
        assertEquals("department_ids", path(feishu, "departmentIds"));
        assertEquals("leader_user_id", path(feishu, "managerId"));
        assertFalse(hasTarget(feishu, "primaryDepartmentId"));

        var scim = service.defaultMappings("SCIM");
        assertEquals("id", path(scim, "externalId"));
        assertEquals("name.formatted", path(scim, "nickname"));
        assertEquals("emails[type eq \"work\"].value", path(scim, "email"));
        assertEquals("phoneNumbers[primary].value", path(scim, "phone"));
        assertEquals(ScimService.ENTERPRISE + ":manager.value", path(scim, "managerId"));
        assertFalse(hasTarget(scim, "departmentIds"));

        var ldap = service.defaultMappings("LDAP");
        assertEquals("entryUUID", path(ldap, "externalId"));
        assertEquals("displayName", path(ldap, "nickname"));
        assertEquals("mail", path(ldap, "email"));
        assertEquals("telephoneNumber", path(ldap, "phone"));
        assertEquals("managerId", path(ldap, "managerId"));
        assertFalse(hasTarget(ldap, "departmentIds"));

        var ad = service.defaultMappings("AD");
        assertEquals("objectGUID", path(ad, "externalId"));
        assertEquals("displayName", path(ad, "nickname"));

        var other = service.defaultMappings("OTHER");
        assertEquals("id", path(other, "externalId"));
        assertEquals("mobile", path(other, "phone"));
        assertEquals("managerId", path(other, "managerId"));
    }

    private static Fixture saveFixture(String type, Long authority, int enabled) {
        var f = new Fixture();
        when(f.dao.lockAuthority()).thenReturn(authority);
        var source = source(1L, type, enabled, null);
        when(f.dao.lockSource(1L)).thenReturn(source);
        var row = row();
        f.row = row;
        when(f.dao.configuration(1L)).thenReturn(row);
        when(f.sources.findRequired(1L)).thenReturn(source);
        when(f.sources.getSource(1L)).thenReturn(vo(null));
        return f;
    }

    private static String path(List<Map<String, Object>> rules, String target) {
        return rules.stream()
                .filter(r -> target.equals(r.get("target")))
                .map(r -> String.valueOf(r.get("sourcePath")))
                .findFirst()
                .orElse(null);
    }

    private static boolean hasTarget(List<Map<String, Object>> rules, String target) {
        return rules.stream().anyMatch(r -> target.equals(r.get("target")));
    }

    private static Map<String, Object> rule(String target, String sourcePath) {
        var rule = new LinkedHashMap<String, Object>();
        rule.put("target", target);
        rule.put("sourcePath", sourcePath);
        rule.put("transform", "NONE");
        rule.put("emptyPolicy", "externalId".equals(target) ? "REJECT" : "KEEP");
        return rule;
    }

    private static DirectoryConfigurationDO row() {
        var row = new DirectoryConfigurationDO();
        row.setSourceId(1L);
        row.setVersion(2L);
        row.setCheckedVersion(2L);
        row.setConfigJson("{}");
        row.setMappingsJson(
                "[{\"target\":\"externalId\",\"sourcePath\":\"id\",\"transform\":\"NONE\","
                        + "\"emptyPolicy\":\"REJECT\"}]");
        return row;
    }

    private static DirectorySourceDO source(
            Long id, String type, int enabled, Long connectionId) {
        var source = new DirectorySourceDO();
        source.setId(id);
        source.setSourceType(type);
        source.setEnabled(enabled);
        source.setConnectionId(connectionId);
        source.setTenantScope("tenant");
        source.setName("Source");
        return source;
    }

    private static FederationConnectionDO connection(Long id) {
        var connection = new FederationConnectionDO();
        connection.setId(id);
        connection.setProtocol("OIDC");
        connection.setIssuer("https://idp.example.test");
        connection.setClientId("client");
        connection.setSubjectClaim("sub");
        return connection;
    }

    private static FederationConnectionDO connection(String protocol, String issuer) {
        var connection = new FederationConnectionDO();
        connection.setId(7L);
        connection.setProtocol(protocol);
        connection.setIssuer(issuer);
        connection.setClientId("client");
        connection.setSubjectClaim("sub");
        return connection;
    }

    private static CreateDirectorySourceRequest create(
            String name, String type, String tenant, Long connectionId) {
        var request = new CreateDirectorySourceRequest();
        request.setName(name);
        request.setSourceType(type);
        request.setTenantScope(tenant);
        request.setConnectionId(connectionId);
        return request;
    }

    private static DirectorySourceVO vo(Long connectionId) {
        var vo = new DirectorySourceVO();
        vo.setId(1L);
        vo.setConnectionId(connectionId);
        return vo;
    }
}
