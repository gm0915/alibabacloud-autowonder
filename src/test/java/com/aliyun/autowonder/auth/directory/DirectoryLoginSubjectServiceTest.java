package com.aliyun.autowonder.auth.directory;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.aliyun.autowonder.auth.federation.*;
import com.aliyun.autowonder.user.UserDO;
import com.aliyun.autowonder.user.UserDao;
import com.aliyun.autowonder.user.origin.UserCreationEvidenceDao;

import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.*;

class DirectoryLoginSubjectServiceTest {
    private final DirectoryLoginSubjectDao subjects = mock(DirectoryLoginSubjectDao.class);
    private final DirectoryConfigurationService configs = mock(DirectoryConfigurationService.class);
    private final FederationConnectionDao connections = mock(FederationConnectionDao.class);
    private final FederatedIdentityDao identities = mock(FederatedIdentityDao.class);
    private final DirectoryWriteDao writes = mock(DirectoryWriteDao.class);
    private final DirectoryLoginSubjectService service =
            new DirectoryLoginSubjectService(
                    subjects,
                    configs,
                    connections,
                    identities,
                    writes,
                    new DirectoryMappingService(),
                    mock(DirectoryObjectDao.class),
                    mock(DirectoryReferenceDao.class));
    private final DirectorySourceDO source = source();
    private final FederationConnectionDO connection = connection();

    DirectoryLoginSubjectServiceTest() {
        var row = new DirectoryConfigurationDO();
        row.setVersion(2L);
        when(configs.required(1L)).thenReturn(row);
        when(configs.config(row))
                .thenReturn(
                        Map.of(
                                "loginIssuer",
                                "https://idp.example.test",
                                "loginSubjectPath",
                                "externalId",
                                "loginSubjectEncoding",
                                "NONE"));
        when(connections.findById(7L)).thenReturn(connection);
    }

    @Test
    void scimServerResourceIdRemainsIndependentFromExplicitOidcSubject() {
        var proof = service.prepare(source, object("employee-42"));
        assertEquals("employee-42", proof.getSubject());
        assertEquals("scim-server-uuid", proof.getUserExternalId());
        assertEquals("https://idp.example.test", proof.getIssuer());
        assertNotEquals(proof.getSubject(), proof.getUserExternalId());
    }

    @Test
    void directoryFirstLoginResolvesOidcToItsExistingUserWithoutComparingEmailOrUsername() {
        var proof = service.prepare(source, object("employee-42"));
        when(subjects.identity(eq(7L), anyString(), anyString())).thenReturn(proof);
        var link = new DirectoryUserLinkDO();
        link.setUserId(55L);
        when(writes.link(1L, "scim-server-uuid")).thenReturn(link);
        var sources = mock(DirectorySourceDao.class);
        when(sources.findByConnectionId(7L)).thenReturn(source);
        var resolver =
                new DirectoryLoginIdentityResolver(
                        sources, writes, mock(DirectoryLifecycleService.class));
        ReflectionTestUtils.setField(resolver, "subjectPolicies", service);
        ReflectionTestUtils.setField(resolver, "subjects", subjects);
        assertEquals(
                55L,
                resolver.resolve(
                        new ExternalIdentity(
                                7L,
                                "https://idp.example.test",
                                "employee-42",
                                "Unrelated Name",
                                "unrelated@example.test"),
                        connection));
        assertThrows(
                RuntimeException.class,
                () ->
                        resolver.resolve(
                                new ExternalIdentity(
                                        7L,
                                        "https://other.example.test",
                                        "employee-42",
                                        null,
                                        null),
                                connection));
    }

    @Test
    void ssoFirstProvisioningReusesTheExistingBindingAndDoesNotCreateAnotherUser() {
        var identity = new FederatedIdentityDO();
        identity.setUserId(55L);
        when(identities.findBinding(7L, "https://idp.example.test", "employee-42"))
                .thenReturn(identity);
        var user = new UserDO();
        user.setId(55L);
        user.setStatus(0);
        when(mockUser.lockById(55L)).thenReturn(user);
        var evidence = mock(UserCreationEvidenceDao.class);
        var publisher =
                new DirectoryPublishService(
                        writes,
                        mock(DirectoryObjectDao.class),
                        configs,
                        new DirectoryMappingService(),
                        mockUser,
                        evidence);
        ReflectionTestUtils.setField(publisher, "loginSubjects", service);
        ReflectionTestUtils.setField(publisher, "identities", identities);
        ReflectionTestUtils.setField(
                publisher, "attributes", mock(DirectoryAttributeService.class));
        ReflectionTestUtils.setField(publisher, "roleService", mock(DirectoryRoleService.class));
        publisher.writeUser(
                source, object("employee-42"), Map.of("externalId", "scim-server-uuid"), false);
        var link = org.mockito.ArgumentCaptor.forClass(DirectoryUserLinkDO.class);
        verify(writes).insertLink(link.capture());
        assertEquals(55L, link.getValue().getUserId());
        verify(mockUser, never()).insert(any());
        verify(evidence, never()).insert(any());
    }

    private final UserDao mockUser = mock(UserDao.class);

    @Test
    void changedStableSubjectIsRejectedRatherThanRebindingAnOldResource() {
        var old = service.prepare(source, object("employee-42"));
        when(subjects.object(1L, "scim-server-uuid")).thenReturn(old);
        assertThrows(
                RuntimeException.class,
                () -> service.prepare(source, object("different-employee")));
    }

    @Test
    void missingAssociationEvidenceBlocksAmbiguousJit() {
        var sources = mock(DirectorySourceDao.class);
        when(sources.findByConnectionId(7L)).thenReturn(source);
        when(subjects.managed(1L)).thenReturn(1L);
        var resolver =
                new DirectoryLoginIdentityResolver(
                        sources, writes, mock(DirectoryLifecycleService.class));
        ReflectionTestUtils.setField(resolver, "subjectPolicies", service);
        ReflectionTestUtils.setField(resolver, "subjects", subjects);
        assertThrows(
                RuntimeException.class,
                () ->
                        resolver.resolve(
                                new ExternalIdentity(
                                        7L,
                                        "https://idp.example.test",
                                        "missing",
                                        null,
                                        "same@example.test"),
                                connection));
        when(subjects.managed(1L)).thenReturn(0L);
        assertNull(
                resolver.resolve(
                        new ExternalIdentity(
                                7L, "https://idp.example.test", "new", null, "same@example.test"),
                        connection));
    }

    private static DirectorySourceDO source() {
        var s = new DirectorySourceDO();
        s.setId(1L);
        s.setSourceType("SCIM");
        s.setConnectionId(7L);
        s.setTenantScope("directory-tenant");
        return s;
    }

    private static FederationConnectionDO connection() {
        var c = new FederationConnectionDO();
        c.setId(7L);
        c.setProtocol("OIDC");
        c.setIssuer("https://idp.example.test");
        return c;
    }

    private DirectoryObjectDO object(String subject) {
        var o = new DirectoryObjectDO();
        o.setObjectType("USER");
        o.setExternalId("scim-server-uuid");
        o.setActive(1);
        o.setAttributesJson(
                com.aliyun.autowonder.json.JSON.toJSONString(
                        Map.of("externalId", subject, "userName", "mutable-login-name")));
        return o;
    }
}
