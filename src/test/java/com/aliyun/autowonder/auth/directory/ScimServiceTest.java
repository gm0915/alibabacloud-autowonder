package com.aliyun.autowonder.auth.directory;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import org.junit.jupiter.api.Test;

import java.util.*;

class ScimServiceTest {
    @Test
    void credentialRevokedOrRotatedAfterControllerAuthenticationRejectsEveryMutation() {
        for (String currentToken : Arrays.asList(null, "replacement-token")) {
            var sources = mock(DirectorySourceService.class);
            var writes = mock(DirectoryWriteDao.class);
            var configs = mock(DirectoryConfigurationService.class);
            var authenticated = new DirectorySourceDO();
            authenticated.setSourceType("SCIM");
            authenticated.setCredentialHash(DirectoryConfigurationService.digest("old-token"));
            when(sources.findRequired(1L)).thenReturn(authenticated);
            var locked = new DirectorySourceDO();
            locked.setSourceType("SCIM");
            locked.setEnabled(1);
            locked.setCredentialHash(
                    currentToken == null
                            ? null
                            : DirectoryConfigurationService.digest(currentToken));
            when(writes.lockSource(1L)).thenReturn(locked);
            var config = new DirectoryConfigurationDO();
            config.setVersion(1L);
            config.setCheckedVersion(1L);
            when(configs.required(1L)).thenReturn(config);
            var service =
                    new ScimService(
                            sources,
                            writes,
                            mock(DirectoryObjectDao.class),
                            mock(DirectoryRelationDao.class),
                            configs,
                            new DirectoryMappingService(),
                            mock(DirectoryPublishService.class));
            var controller = new ScimController(service);
            String bearer = "Bearer old-token";
            assertEquals(
                    401,
                    assertThrows(
                                    ScimException.class,
                                    () -> controller.create(1L, "Users", bearer, Map.of()))
                            .status);
            assertEquals(
                    401,
                    assertThrows(
                                    ScimException.class,
                                    () -> controller.replace(1L, "Users", "user", bearer, Map.of()))
                            .status);
            assertEquals(
                    401,
                    assertThrows(
                                    ScimException.class,
                                    () -> controller.patch(1L, "Users", "user", bearer, Map.of()))
                            .status);
            assertEquals(
                    401,
                    assertThrows(
                                    ScimException.class,
                                    () -> controller.delete(1L, "Users", "user", bearer))
                            .status);
            verify(writes, never()).object(anyLong(), anyString(), anyString());
            verify(writes, never()).upsertObject(any());
        }
    }

    @Test
    void bearerIsBoundToItsSourceAndRevocationIsImmediate() {
        var sources = mock(DirectorySourceService.class);
        var first = new DirectorySourceDO();
        first.setSourceType("SCIM");
        first.setCredentialHash(DirectoryConfigurationService.digest("token-a"));
        var second = new DirectorySourceDO();
        second.setSourceType("SCIM");
        second.setCredentialHash(DirectoryConfigurationService.digest("token-b"));
        when(sources.findRequired(1L)).thenReturn(first);
        when(sources.findRequired(2L)).thenReturn(second);
        var service =
                new ScimService(
                        sources,
                        mock(DirectoryWriteDao.class),
                        mock(DirectoryObjectDao.class),
                        mock(DirectoryRelationDao.class),
                        mock(DirectoryConfigurationService.class),
                        new DirectoryMappingService(),
                        mock(DirectoryPublishService.class));
        assertDoesNotThrow(() -> service.authenticate(1L, "Bearer token-a"));
        assertEquals(
                401,
                assertThrows(ScimException.class, () -> service.authenticate(2L, "Bearer token-a"))
                        .status);
        first.setCredentialHash(null);
        assertEquals(
                401,
                assertThrows(ScimException.class, () -> service.authenticate(1L, "Bearer token-a"))
                        .status);
    }

    @Test
    void duplicateUsernameReturnsConflictBeforeAnyWriteAndPausedSourceRejectsMutation() {
        var writes = mock(DirectoryWriteDao.class);
        var objects = mock(DirectoryObjectDao.class);
        var configs = mock(DirectoryConfigurationService.class);
        var source = new DirectorySourceDO();
        source.setEnabled(1);
        source.setSourceType("SCIM");
        source.setCredentialHash(DirectoryConfigurationService.digest("valid-token"));
        when(writes.lockSource(1L)).thenReturn(source);
        var row = new DirectoryConfigurationDO();
        row.setVersion(2L);
        row.setCheckedVersion(2L);
        when(configs.required(1L)).thenReturn(row);
        var existing = new DirectoryObjectDO();
        existing.setObjectType("USER");
        existing.setExternalId("already");
        existing.setAttributesJson("{\"userName\":\"employee\"}");
        when(objects.listBySource(1L)).thenReturn(List.of(existing));
        var service =
                new ScimService(
                        mock(DirectorySourceService.class),
                        writes,
                        objects,
                        mock(DirectoryRelationDao.class),
                        configs,
                        new DirectoryMappingService(),
                        mock(DirectoryPublishService.class));
        assertEquals(
                409,
                assertThrows(
                                ScimException.class,
                                () ->
                                        service.create(
                                                1L,
                                                "Users",
                                                Map.of("userName", "employee"),
                                                "Bearer valid-token"))
                        .status);
        verify(writes, never()).upsertObject(any());
        source.setEnabled(0);
        assertEquals(
                403,
                assertThrows(
                                ScimException.class,
                                () ->
                                        service.create(
                                                1L,
                                                "Users",
                                                Map.of("userName", "another"),
                                                "Bearer valid-token"))
                        .status);
    }

    @Test
    void selectedComplexPatchPreservesUnselectedValues() {
        var raw = new LinkedHashMap<String, Object>();
        raw.put(
                "emails",
                List.of(
                        Map.of("type", "home", "value", "home@example.test"),
                        Map.of("type", "work", "value", "old@example.test")));
        ScimService.applyPatch(
                "Users", raw, "replace", "emails[type eq \"work\"].value", "new@example.test");
        assertEquals(
                List.of(
                        Map.of("type", "home", "value", "home@example.test"),
                        Map.of("type", "work", "value", "new@example.test")),
                raw.get("emails"));
    }

    @Test
    void urnExtensionPatchUsesTheEntireNamespaceAndPreservesSiblings() {
        String urn = DirectoryLoginSubjectService.EXTENSION;
        var raw = new LinkedHashMap<String, Object>();
        raw.put(urn, Map.of("stableSubject", "stable", "other", "preserved"));
        ScimService.applyPatch("Users", raw, "replace", urn + ":stableSubject", "different");
        assertEquals(Map.of("stableSubject", "different", "other", "preserved"), raw.get(urn));
        ScimService.applyPatch("Users", raw, "replace", urn, Map.of("stableSubject", "whole"));
        assertEquals(Map.of("stableSubject", "whole"), raw.get(urn));
    }

    @Test
    void immutableStableSubjectCannotBeChangedOrRemovedWithoutAnyLoginConnection() {
        var writes = mock(DirectoryWriteDao.class);
        var objects = mock(DirectoryObjectDao.class);
        var configs = mock(DirectoryConfigurationService.class);
        var source = new DirectorySourceDO();
        source.setEnabled(1);
        source.setSourceType("SCIM");
        source.setCredentialHash(DirectoryConfigurationService.digest("valid-token"));
        when(writes.lockSource(1L)).thenReturn(source);
        var config = new DirectoryConfigurationDO();
        config.setVersion(1L);
        config.setCheckedVersion(1L);
        when(configs.required(1L)).thenReturn(config);
        String urn = DirectoryLoginSubjectService.EXTENSION;
        var existing = new DirectoryObjectDO();
        existing.setActive(1);
        existing.setAttributesJson(
                com.aliyun.autowonder.json.JSON.toJSONString(
                        Map.of("userName", "employee", urn, Map.of("stableSubject", "before"))));
        when(writes.object(1L, "USER", "resource")).thenReturn(existing);
        var service =
                new ScimService(
                        mock(DirectorySourceService.class),
                        writes,
                        objects,
                        mock(DirectoryRelationDao.class),
                        configs,
                        new DirectoryMappingService(),
                        mock(DirectoryPublishService.class));
        assertEquals(
                400,
                assertThrows(
                                ScimException.class,
                                () ->
                                        service.patch(
                                                1L,
                                                "Users",
                                                "resource",
                                                Map.of(
                                                        "Operations",
                                                        List.of(
                                                                Map.of(
                                                                        "op",
                                                                        "replace",
                                                                        "path",
                                                                        urn + ":stableSubject",
                                                                        "value",
                                                                        "after"))),
                                                "Bearer valid-token"))
                        .status);
        verify(writes, never()).upsertObject(any());
    }

    @Test
    void removeRetainsAnExplicitNullForMappingClearBeforeSerialization() {
        Map<String, Object> raw = new LinkedHashMap<>(Map.of("displayName", "Before"));
        ScimService.applyPatch("Users", raw, "remove", "displayName", null);
        assertTrue(raw.containsKey("displayName"));
        assertNull(raw.get("displayName"));
    }
}
