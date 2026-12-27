package com.aliyun.autowonder.auth.directory;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.aliyun.autowonder.common.error.BizException;
import com.aliyun.autowonder.common.error.ErrorCode;
import com.aliyun.autowonder.json.JSON;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

class ScimServiceBranchCoverageTest {
    private final Map<String, DirectoryObjectDO> store = new LinkedHashMap<>();
    private final DirectorySourceService sources = mock(DirectorySourceService.class);
    private final DirectoryWriteDao writes = mock(DirectoryWriteDao.class);
    private final DirectoryObjectDao objects = mock(DirectoryObjectDao.class);
    private final DirectoryRelationDao relations = mock(DirectoryRelationDao.class);
    private final DirectoryConfigurationService configs =
            mock(DirectoryConfigurationService.class);
    private final DirectoryPublishService publisher = mock(DirectoryPublishService.class);
    private final DirectoryRoleService roles = mock(DirectoryRoleService.class);
    private final DirectoryConfigurationDO configRow = new DirectoryConfigurationDO();
    private final ScimService service;

    ScimServiceBranchCoverageTest() {
        service =
                new ScimService(
                        sources,
                        writes,
                        objects,
                        relations,
                        configs,
                        new DirectoryMappingService(),
                        publisher);
        ReflectionTestUtils.setField(service, "roleService", roles);
    }

    @BeforeEach
    void setUp() {
        store.clear();
        var source = new DirectorySourceDO();
        source.setId(1L);
        source.setSourceType("SCIM");
        source.setEnabled(1);
        source.setCredentialHash(DirectoryConfigurationService.digest("valid-token"));
        when(sources.findRequired(1L)).thenReturn(source);
        when(writes.lockSource(1L)).thenReturn(source);
        configRow.setSourceId(1L);
        configRow.setVersion(2L);
        configRow.setCheckedVersion(2L);
        when(configs.required(1L)).thenReturn(configRow);
        when(configs.config(any())).thenReturn(Map.of("authoritative", false));
        when(configs.rules(any())).thenReturn(defaultRules());
        when(writes.object(anyLong(), anyString(), anyString()))
                .thenAnswer(
                        inv ->
                                store.get(
                                        key(
                                                inv.getArgument(0),
                                                inv.getArgument(1),
                                                inv.getArgument(2))));
        when(writes.upsertObject(any()))
                .thenAnswer(
                        inv -> {
                            DirectoryObjectDO object = inv.getArgument(0);
                            store.put(
                                    key(
                                            object.getSourceId(),
                                            object.getObjectType(),
                                            object.getExternalId()),
                                    object);
                            return 1;
                        });
        when(writes.insertRun(any()))
                .thenAnswer(
                        inv -> {
                            DirectoryRunDO run = inv.getArgument(0);
                            run.setId(99L);
                            return 1;
                        });
        when(objects.listBySource(anyLong()))
                .thenAnswer(inv -> new ArrayList<>(store.values()));
        when(relations.listBySource(anyLong())).thenReturn(List.of());
    }

    @Test
    void authenticateCoversMissingSourceNullTypeTokenAndHashBranches() {
        when(sources.findRequired(9L)).thenThrow(new IllegalStateException("missing"));
        assertScim(401, () -> service.authenticate(9L, "Bearer token"));
        when(sources.findRequired(10L)).thenReturn(null);
        assertScim(401, () -> service.authenticate(10L, "Bearer token"));
        var ldap = new DirectorySourceDO();
        ldap.setSourceType("LDAP");
        ldap.setCredentialHash(DirectoryConfigurationService.digest("token"));
        when(sources.findRequired(11L)).thenReturn(ldap);
        assertScim(401, () -> service.authenticate(11L, "Bearer token"));
        var noHash = new DirectorySourceDO();
        noHash.setSourceType("SCIM");
        noHash.setCredentialHash(null);
        when(sources.findRequired(12L)).thenReturn(noHash);
        assertScim(401, () -> service.authenticate(12L, "Bearer token"));
        assertScim(401, () -> service.authenticate(1L, null));
        assertScim(401, () -> service.authenticate(1L, "Basic valid-token"));
        assertScim(401, () -> service.authenticate(1L, "Bearer "));
        assertScim(401, () -> service.authenticate(1L, "Bearer wrong"));
        assertDoesNotThrow(() -> service.authenticate(1L, "Bearer valid-token"));
    }

    @Test
    void mutationRejectedWhenConfigurationVersionIsUnchecked() {
        configRow.setCheckedVersion(1L);
        assertScim(
                403,
                () ->
                        service.create(
                                1L,
                                "Users",
                                Map.of("userName", "alice"),
                                "Bearer valid-token"));
        verify(writes, never()).insertRun(any());
    }

    @Test
    void getCoversMissingDeletedInactiveAndUnknownResourceBranches() {
        assertScim(404, () -> service.get(1L, "Users", "missing"));
        put("USER", "gone", 0, Map.of("_deleted", true, "userName", "gone"));
        assertScim(404, () -> service.get(1L, "Users", "gone"));
        put("USER", "inactive", 0, Map.of("userName", "inactive"));
        assertEquals("inactive", service.get(1L, "Users", "inactive").get("userName"));
        assertScim(404, () -> service.get(1L, "Things", "x"));
    }

    @Test
    void representationDeclaresExtensionsAndMapsUserGroupsAndGroupMeta() {
        var attrs = new LinkedHashMap<String, Object>();
        attrs.put("userName", "alice");
        attrs.put("_deleted", true);
        attrs.put(ScimService.ENTERPRISE, Map.of("employeeNumber", "1"));
        attrs.put(DirectoryLoginSubjectService.EXTENSION, Map.of("stableSubject", "s"));
        put("USER", "u1", 1, attrs);
        put("GROUP", "g1", 1, Map.of("displayName", "Team"));
        when(relations.listBySource(1L))
                .thenReturn(
                        List.of(
                                relation("USER", "u1", "g1"),
                                relation("GROUP", "u1", "g1"),
                                relation("USER", "u2", "g1"),
                                relation("USER", "u1", "missing")));
        Map<String, Object> user = service.get(1L, "Users", "u1");
        assertEquals("u1", user.get("id"));
        assertFalse(user.containsKey("_deleted"));
        @SuppressWarnings("unchecked")
        List<String> schemas = (List<String>) user.get("schemas");
        assertTrue(schemas.contains(ScimService.CORE + "User"));
        assertTrue(schemas.contains(ScimService.ENTERPRISE));
        assertTrue(schemas.contains(DirectoryLoginSubjectService.EXTENSION));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> groups = (List<Map<String, Object>>) user.get("groups");
        assertEquals(1, groups.size());
        assertEquals("g1", groups.get(0).get("value"));
        assertEquals("/api/scim/v2/1/Groups/g1", groups.get(0).get("$ref"));
        assertEquals("direct", groups.get(0).get("type"));
        @SuppressWarnings("unchecked")
        Map<String, Object> meta = (Map<String, Object>) user.get("meta");
        assertEquals("User", meta.get("resourceType"));
        assertEquals("/api/scim/v2/1/Users/u1", meta.get("location"));

        Map<String, Object> group = service.get(1L, "Groups", "g1");
        assertEquals("Group", ((Map<?, ?>) group.get("meta")).get("resourceType"));
        assertEquals("/api/scim/v2/1/Groups/g1", ((Map<?, ?>) group.get("meta")).get("location"));
        assertFalse(group.containsKey("groups"));
        assertEquals(List.of(ScimService.CORE + "Group"), group.get("schemas"));
    }

    @Test
    void listValidatesPagingAndFiltersAndSkipsDeletedOrForeignRows() {
        assertScim(400, () -> service.list(1L, "Users", null, 0, 10));
        assertScim(400, () -> service.list(1L, "Users", null, 1, -1));
        assertScim(400, () -> service.list(1L, "Users", "userName eq alice", 1, 10));
        assertScim(400, () -> service.list(1L, "Users", "unknown eq \"x\"", 1, 10));

        put(
                "USER",
                "u1",
                1,
                Map.of(
                        "userName", "Alice",
                        "externalId", "ext-1",
                        "displayName", "Alice Display"));
        put(
                "USER",
                "u2",
                1,
                Map.of(
                        "userName", "Bob",
                        "externalId", "ext-2",
                        "displayName", "Bob Display"));
        put("GROUP", "g1", 1, Map.of("displayName", "Team"));
        put("USER", "u3", 1, Map.of("_deleted", true, "userName", "Deleted"));

        Map<String, Object> all = service.list(1L, "Users", null, 1, 100);
        assertEquals(2, all.get("totalResults"));
        assertEquals(2, all.get("itemsPerPage"));
        assertEquals(1, all.get("startIndex"));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> rows = (List<Map<String, Object>>) all.get("Resources");
        assertEquals(List.of("u1", "u2"), rows.stream().map(r -> r.get("id")).toList());
        assertEquals(2, service.list(1L, "Users", "   ", 1, 100).get("totalResults"));
        assertEquals(
                1, service.list(1L, "Users", "userName eq \"alice\"", 1, 100).get("totalResults"));
        assertEquals(
                0, service.list(1L, "Users", "userName eq \"zzz\"", 1, 100).get("totalResults"));
        assertEquals(
                1,
                service.list(1L, "Users", "externalId eq \"ext-1\"", 1, 100).get("totalResults"));
        assertEquals(
                0,
                service.list(1L, "Users", "externalId eq \"EXT-1\"", 1, 100).get("totalResults"));
        assertEquals(
                1,
                service.list(1L, "Users", "displayName eq \"Bob Display\"", 1, 100)
                        .get("totalResults"));
        assertEquals(1, service.list(1L, "Users", "id eq \"u2\"", 1, 100).get("totalResults"));

        Map<String, Object> page = service.list(1L, "Users", null, 2, 1);
        assertEquals(1, page.get("itemsPerPage"));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> pageRows = (List<Map<String, Object>>) page.get("Resources");
        assertEquals("u2", pageRows.get(0).get("id"));
        Map<String, Object> beyond = service.list(1L, "Users", null, 10, 100);
        assertEquals(0, beyond.get("itemsPerPage"));
        assertTrue(((List<?>) beyond.get("Resources")).isEmpty());
        assertEquals(0, service.list(1L, "Users", null, 1, 0).get("itemsPerPage"));
        assertScim(404, () -> service.list(1L, "Things", null, 1, 10));
    }

    @Test
    void listClampsCountAndSkipsRowsWithoutUserNameForUserNameFilter() {
        for (int i = 0; i < 205; i++) {
            put(
                    "USER",
                    String.format(java.util.Locale.ROOT, "u%03d", i),
                    1,
                    Map.of("userName", "user" + i));
        }
        Map<String, Object> page = service.list(1L, "Users", null, 1, 1000);
        assertEquals(205, page.get("totalResults"));
        assertEquals(200, page.get("itemsPerPage"));
        put("USER", "nouser", 1, Map.of());
        assertEquals(
                0, service.list(1L, "Users", "userName eq \"alice\"", 1, 100).get("totalResults"));
    }

    @Test
    void createUsersPersistsRunMappingsAndResponse() {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("id", "client-id");
        body.put("meta", Map.of("x", 1));
        body.put("userName", "alice");
        body.put("displayName", "Alice");
        body.put("active", true);
        body.put("emails", List.of(Map.of("type", "work", "value", "a@example.test")));
        Map<String, Object> result = service.create(1L, "Users", body, "Bearer valid-token");
        String id = (String) result.get("id");
        assertNotNull(id);
        assertNotEquals("client-id", id);
        assertEquals("alice", result.get("userName"));
        assertEquals("Alice", result.get("displayName"));
        assertEquals("User", ((Map<?, ?>) result.get("meta")).get("resourceType"));
        assertEquals("/api/scim/v2/1/Users/" + id, ((Map<?, ?>) result.get("meta")).get("location"));
        assertEquals(List.of(), result.get("groups"));
        var stored = store.get(key(1L, "USER", id));
        assertNotNull(stored);
        assertEquals(1, stored.getActive());
        var run = ArgumentCaptor.forClass(DirectoryRunDO.class);
        verify(writes).finishRun(run.capture());
        assertEquals("SUCCEEDED", run.getValue().getStatus());
        assertNotNull(run.getValue().getStatsJson());
        verify(roles).recompute(1L);
        verify(writes).synced(1L);
        verify(publisher).writeUser(any(), any(), anyMap(), eq(false));
    }

    @Test
    void createRejectsReadOnlyFieldsAndInvalidValues() {
        put("USER", "seed", 1, Map.of("userName", "seed"));
        assertScim(
                400,
                () ->
                        service.create(
                                1L,
                                "Users",
                                Map.of("userName", "a", "password", "p"),
                                "Bearer valid-token"));
        assertScim(
                400,
                () ->
                        service.create(
                                1L,
                                "Users",
                                Map.of("userName", "a", "groups", List.of()),
                                "Bearer valid-token"));
        assertScim(
                400,
                () ->
                        service.create(
                                1L,
                                "Users",
                                Map.of("userName", "a", "unknown", "x"),
                                "Bearer valid-token"));
        assertScim(400, () -> service.create(1L, "Users", Map.of(), "Bearer valid-token"));
        assertScim(
                400, () -> service.create(1L, "Users", Map.of("userName", "  "), "Bearer valid-token"));
        assertScim(
                400,
                () ->
                        service.create(
                                1L,
                                "Users",
                                Map.of("userName", "x".repeat(256)),
                                "Bearer valid-token"));
        assertScim(
                400, () -> service.create(1L, "Users", Map.of("userName", 123), "Bearer valid-token"));
        assertScim(
                400,
                () ->
                        service.create(
                                1L,
                                "Users",
                                Map.of("userName", "a", "active", "yes"),
                                "Bearer valid-token"));
        assertScim(400, () -> service.create(1L, "Groups", Map.of(), "Bearer valid-token"));
        assertScim(
                400,
                () -> service.create(1L, "Groups", Map.of("displayName", " "), "Bearer valid-token"));
        assertScim(
                400,
                () ->
                        service.create(
                                1L,
                                "Groups",
                                Map.of("displayName", "x".repeat(256)),
                                "Bearer valid-token"));
        assertScim(
                400,
                () -> service.create(1L, "Groups", Map.of("displayName", 5), "Bearer valid-token"));
        assertScim(
                400,
                () ->
                        service.create(
                                1L,
                                "Groups",
                                Map.of("displayName", "T", "members", "x"),
                                "Bearer valid-token"));
        assertScim(
                400,
                () ->
                        service.create(
                                1L,
                                "Groups",
                                Map.of("displayName", "T", "members", List.of("u1")),
                                "Bearer valid-token"));
        assertScim(
                400,
                () ->
                        service.create(
                                1L,
                                "Groups",
                                Map.of("displayName", "T", "members", List.of(Map.of("display", "x"))),
                                "Bearer valid-token"));
        assertScim(
                400,
                () ->
                        service.create(
                                1L,
                                "Groups",
                                Map.of("displayName", "T", "userName", "unknown"),
                                "Bearer valid-token"));
        assertScim(
                404,
                () ->
                        service.create(
                                1L,
                                "Groups",
                                Map.of(
                                        "displayName",
                                        "T",
                                        "members",
                                        List.of(Map.of("value", "ghost"))),
                                "Bearer valid-token"));
        verify(writes, never()).upsertObject(any());
    }

    @Test
    void createRejectsDuplicateUserNameUnlessExistingRowIsDeleted() {
        put("USER", "existing", 1, Map.of("userName", "Alice"));
        assertScim(
                409,
                () ->
                        service.create(
                                1L, "Users", Map.of("userName", "alice"), "Bearer valid-token"));
        store.clear();
        put("USER", "existing", 1, Map.of("userName", "Alice", "_deleted", true));
        Map<String, Object> created =
                service.create(1L, "Users", Map.of("userName", "alice"), "Bearer valid-token");
        assertNotNull(created.get("id"));
    }

    @Test
    void createGroupsValidatesMembersAndPersistsRelations() {
        put("USER", "u1", 1, Map.of("userName", "alice"));
        Map<String, Object> result =
                service.create(
                        1L,
                        "Groups",
                        Map.of("displayName", "Team", "members", List.of(Map.of("value", "u1"))),
                        "Bearer valid-token");
        String id = (String) result.get("id");
        assertEquals("Team", result.get("displayName"));
        assertEquals("Group", ((Map<?, ?>) result.get("meta")).get("resourceType"));
        verify(writes).clearGroupRelations(1L, id);
        var relation = ArgumentCaptor.forClass(DirectoryRelationDO.class);
        verify(writes).relation(relation.capture());
        assertEquals("USER", relation.getValue().getOwnerType());
        assertEquals("u1", relation.getValue().getOwnerExternalId());
        assertEquals("MEMBER_OF", relation.getValue().getRelationType());
        assertEquals(id, relation.getValue().getTargetExternalId());
        assertEquals(0, relation.getValue().getIsPrimary());
        assertEquals(1L, relation.getValue().getSourceId());
        verify(roles).recompute(1L);
        verify(writes).synced(1L);

        Map<String, Object> empty =
                service.create(1L, "Groups", Map.of("displayName", "Empty"), "Bearer valid-token");
        assertEquals("Empty", empty.get("displayName"));
        verify(writes, times(1)).relation(any());
    }

    @Test
    void persistReservesNormalizedUserNameAndDeleteClearsIt() {
        var names = mock(DirectoryScimNameDao.class);
        ReflectionTestUtils.setField(service, "names", names);
        Map<String, Object> created =
                service.create(1L, "Users", Map.of("userName", "Alice"), "Bearer valid-token");
        String id = (String) created.get("id");
        verify(names).clear(1L, id);
        verify(names).reserve(1L, "alice", id);
    }

    @Test
    void persistMapsDuplicateNameReservationToConflict() {
        var names = mock(DirectoryScimNameDao.class);
        when(names.reserve(anyLong(), anyString(), anyString()))
                .thenThrow(new DuplicateKeyException("dup"));
        ReflectionTestUtils.setField(service, "names", names);
        assertScim(
                409,
                () ->
                        service.create(
                                1L, "Users", Map.of("userName", "alice"), "Bearer valid-token"));
        verify(writes, never()).upsertObject(any());
        verify(writes, never()).finishRun(any());
    }

    @Test
    void createMapsManagerRelationAndClearsWhenManagerIsNull() {
        when(configs.rules(any())).thenReturn(managerRules("KEEP"));
        put("USER", "mgr1", 1, Map.of("userName", "boss"));
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("userName", "alice");
        body.put(ScimService.ENTERPRISE, Map.of("manager", Map.of("value", "mgr1")));
        Map<String, Object> created = service.create(1L, "Users", body, "Bearer valid-token");
        String id = (String) created.get("id");
        verify(writes).clearManagerRelation(1L, id);
        var relation = ArgumentCaptor.forClass(DirectoryRelationDO.class);
        verify(writes).relation(relation.capture());
        assertEquals("USER", relation.getValue().getOwnerType());
        assertEquals(id, relation.getValue().getOwnerExternalId());
        assertEquals("MANAGED_BY", relation.getValue().getRelationType());
        assertEquals("mgr1", relation.getValue().getTargetExternalId());
        assertEquals(0, relation.getValue().getIsPrimary());
        assertEquals(1L, relation.getValue().getSourceId());
    }

    @Test
    void createClearsManagerRelationWhenMappedManagerIsNull() {
        when(configs.rules(any())).thenReturn(managerRules("CLEAR"));
        var manager = new LinkedHashMap<String, Object>();
        manager.put("value", null);
        var enterprise = new LinkedHashMap<String, Object>();
        enterprise.put("manager", manager);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("userName", "alice");
        body.put(ScimService.ENTERPRISE, enterprise);
        Map<String, Object> created = service.create(1L, "Users", body, "Bearer valid-token");
        String id = (String) created.get("id");
        verify(writes).clearManagerRelation(1L, id);
        verify(writes, never()).relation(any());
    }

    @Test
    void createRejectsMissingManagerUser() {
        when(configs.rules(any())).thenReturn(managerRules("KEEP"));
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("userName", "alice");
        body.put(ScimService.ENTERPRISE, Map.of("manager", Map.of("value", "ghost")));
        assertScim(400, () -> service.create(1L, "Users", body, "Bearer valid-token"));
        verify(writes, never()).relation(any());
    }

    @Test
    void createMapsPublisherIdentityConflictAndRethrowsOtherBizErrors() {
        doThrow(new BizException(ErrorCode.FEDERATION_IDENTITY_CONFLICT))
                .when(publisher)
                .writeUser(any(), any(), anyMap(), anyBoolean());
        assertScim(
                409,
                () ->
                        service.create(
                                1L, "Users", Map.of("userName", "alice"), "Bearer valid-token"));
    }

    @Test
    void createRethrowsNonConflictPublisherBizException() {
        doThrow(new BizException(ErrorCode.FEDERATION_CONFIG_INVALID))
                .when(publisher)
                .writeUser(any(), any(), anyMap(), anyBoolean());
        assertThrows(
                BizException.class,
                () ->
                        service.create(
                                1L, "Users", Map.of("userName", "alice"), "Bearer valid-token"));
    }

    @Test
    void persistRejectsMappedExternalIdDifferentFromResourceId() {
        when(configs.rules(any()))
                .thenReturn(
                        List.of(
                                Map.of(
                                        "target",
                                        "externalId",
                                        "sourcePath",
                                        "userName",
                                        "transform",
                                        "NONE",
                                        "emptyPolicy",
                                        "REJECT")));
        assertScim(
                400,
                () ->
                        service.create(
                                1L, "Users", Map.of("userName", "alice"), "Bearer valid-token"));
        verify(writes, never()).finishRun(any());
    }

    @Test
    void createDerivesDisplayNameFromFormattedNameUserNameOrNullWhenTooLong() {
        Map<String, Object> withFormatted = new LinkedHashMap<>();
        withFormatted.put("userName", "user1");
        withFormatted.put("name", Map.of("formatted", "Formatted Name"));
        String id1 =
                (String) service.create(1L, "Users", withFormatted, "Bearer valid-token").get("id");
        assertEquals("Formatted Name", store.get(key(1L, "USER", id1)).getDisplayName());

        String id2 =
                (String)
                        service.create(1L, "Users", Map.of("userName", "user2"), "Bearer valid-token")
                                .get("id");
        assertEquals("user2", store.get(key(1L, "USER", id2)).getDisplayName());

        String id3 =
                (String)
                        service.create(
                                        1L,
                                        "Users",
                                        Map.of("userName", "user3", "displayName", "x".repeat(256)),
                                        "Bearer valid-token")
                                .get("id");
        assertNull(store.get(key(1L, "USER", id3)).getDisplayName());

        String emojis = "\uD83D\uDE00".repeat(200);
        String id4 =
                (String)
                        service.create(
                                        1L,
                                        "Users",
                                        Map.of("userName", "user4", "displayName", emojis),
                                        "Bearer valid-token")
                                .get("id");
        assertEquals(emojis, store.get(key(1L, "USER", id4)).getDisplayName());

        String id5 =
                (String)
                        service.create(
                                        1L,
                                        "Users",
                                        Map.of("userName", "user5", "active", false),
                                        "Bearer valid-token")
                                .get("id");
        assertEquals(0, store.get(key(1L, "USER", id5)).getActive());
    }

    @Test
    void replaceUpdatesExistingResourceAndOmitsClearedKeys() {
        put("USER", "u1", 1, Map.of("userName", "alice", "nickName", "old", "active", true));
        Map<String, Object> result =
                service.replace(
                        1L,
                        "Users",
                        "u1",
                        Map.of("userName", "renamed", "active", true),
                        "Bearer valid-token");
        assertEquals("renamed", result.get("userName"));
        assertEquals("u1", result.get("id"));
        var stored = store.get(key(1L, "USER", "u1"));
        assertFalse(stored.getAttributesJson().contains("\"nickName\""));
        verify(writes).finishRun(any());
    }

    @Test
    void replaceStripsIdAndMetaAndRejectsReadOnlyFields() {
        put("USER", "u1", 1, Map.of("userName", "alice"));
        put("GROUP", "g1", 1, Map.of("displayName", "Team"));
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("id", "other");
        body.put("meta", Map.of("x", 1));
        body.put("userName", "bob");
        Map<String, Object> result = service.replace(1L, "Users", "u1", body, "Bearer valid-token");
        assertEquals("u1", result.get("id"));
        assertEquals("bob", result.get("userName"));
        assertScim(
                400,
                () ->
                        service.replace(
                                1L,
                                "Users",
                                "u1",
                                Map.of("userName", "bob", "password", "x"),
                                "Bearer valid-token"));
        assertScim(
                400,
                () ->
                        service.replace(
                                1L,
                                "Users",
                                "u1",
                                Map.of("userName", "bob", "unknown", "x"),
                                "Bearer valid-token"));
        assertScim(
                400,
                () ->
                        service.replace(
                                1L,
                                "Groups",
                                "g1",
                                Map.of("displayName", "T", "userName", "x"),
                                "Bearer valid-token"));
        assertScim(
                404,
                () ->
                        service.replace(
                                1L, "Users", "missing", Map.of("userName", "bob"), "Bearer valid-token"));
    }

    @Test
    void replaceRejectsUserNameCollisionWithAnotherUser() {
        put("USER", "u1", 1, Map.of("userName", "alice"));
        put("USER", "u2", 1, Map.of("userName", "bob"));
        assertScim(
                409,
                () ->
                        service.replace(
                                1L, "Users", "u1", Map.of("userName", "bob"), "Bearer valid-token"));
    }

    @Test
    void replaceRejectsStableSubjectChangesAndAllowsSameValue() {
        String urn = DirectoryLoginSubjectService.EXTENSION;
        Map<String, Object> attrs = new LinkedHashMap<>();
        attrs.put("userName", "alice");
        attrs.put(urn, Map.of("stableSubject", "old"));
        put("USER", "u1", 1, attrs);
        Map<String, Object> changed = new LinkedHashMap<>();
        changed.put("userName", "alice");
        changed.put(urn, Map.of("stableSubject", "new"));
        assertScim(
                400,
                () ->
                        service.replace(
                                1L, "Users", "u1", changed, "Bearer valid-token"));
        assertScim(
                400,
                () ->
                        service.replace(
                                1L, "Users", "u1", Map.of("userName", "alice"), "Bearer valid-token"));
        Map<String, Object> same = new LinkedHashMap<>();
        same.put("userName", "alice");
        same.put(urn, Map.of("stableSubject", "old"));
        Map<String, Object> result =
                service.replace(1L, "Users", "u1", same, "Bearer valid-token");
        assertEquals("u1", result.get("id"));
    }

    @Test
    void replaceGroupsRewritesMemberRelations() {
        put("USER", "u1", 1, Map.of("userName", "alice"));
        put(
                "GROUP",
                "g1",
                1,
                Map.of("displayName", "Old", "members", List.of(Map.of("value", "u2"))));
        Map<String, Object> result =
                service.replace(
                        1L,
                        "Groups",
                        "g1",
                        Map.of(
                                "displayName",
                                "New",
                                "members",
                                List.of(Map.of("value", "u1"))),
                        "Bearer valid-token");
        assertEquals("New", result.get("displayName"));
        assertEquals("Group", ((Map<?, ?>) result.get("meta")).get("resourceType"));
        verify(writes).clearGroupRelations(1L, "g1");
        var relation = ArgumentCaptor.forClass(DirectoryRelationDO.class);
        verify(writes).relation(relation.capture());
        assertEquals("u1", relation.getValue().getOwnerExternalId());
        assertEquals("g1", relation.getValue().getTargetExternalId());
    }

    @Test
    void patchRejectsMalformedOperationsAndReadOnlyPaths() {
        put("USER", "u1", 1, Map.of("userName", "alice"));
        assertScim(
                400,
                () -> service.patch(1L, "Users", "u1", Map.of(), "Bearer valid-token"));
        assertScim(
                400,
                () ->
                        service.patch(
                                1L, "Users", "u1", Map.of("Operations", "x"), "Bearer valid-token"));
        assertScim(
                400,
                () ->
                        service.patch(
                                1L,
                                "Users",
                                "u1",
                                Map.of("Operations", List.of()),
                                "Bearer valid-token"));
        List<Map<String, Object>> tooMany = new ArrayList<>();
        for (int i = 0; i < 101; i++) {
            tooMany.add(Map.of("op", "replace", "path", "displayName", "value", "x"));
        }
        assertScim(
                400,
                () ->
                        service.patch(
                                1L,
                                "Users",
                                "u1",
                                Map.of("Operations", tooMany),
                                "Bearer valid-token"));
        assertScim(
                400,
                () ->
                        service.patch(
                                1L,
                                "Users",
                                "u1",
                                Map.of("Operations", List.of("not-a-map")),
                                "Bearer valid-token"));
        assertScim(
                400,
                () ->
                        service.patch(
                                1L,
                                "Users",
                                "u1",
                                Map.of("Operations", List.of(Map.of("path", "displayName", "value", "x"))),
                                "Bearer valid-token"));
        assertScim(
                400,
                () ->
                        service.patch(
                                1L,
                                "Users",
                                "u1",
                                Map.of(
                                        "Operations",
                                        List.of(Map.of("op", "move", "path", "displayName", "value", "x"))),
                                "Bearer valid-token"));
        assertScim(
                400,
                () ->
                        service.patch(
                                1L,
                                "Users",
                                "u1",
                                Map.of("Operations", List.of(Map.of("op", "remove"))),
                                "Bearer valid-token"));
        assertScim(
                400,
                () ->
                        service.patch(
                                1L,
                                "Users",
                                "u1",
                                Map.of("Operations", List.of(Map.of("op", "add", "value", "x"))),
                                "Bearer valid-token"));
        for (String path : List.of("id", "meta", "schemas", "password", "groups")) {
            assertScim(
                    400,
                    () ->
                            service.patch(
                                    1L,
                                    "Users",
                                    "u1",
                                    Map.of(
                                            "Operations",
                                            List.of(Map.of("op", "replace", "path", path, "value", "x"))),
                                    "Bearer valid-token"));
        }
        assertScim(
                404,
                () ->
                        service.patch(
                                1L,
                                "Users",
                                "missing",
                                Map.of(
                                        "Operations",
                                        List.of(Map.of("op", "replace", "path", "displayName", "value", "x"))),
                                "Bearer valid-token"));
    }

    @Test
    void patchWithoutPathAppliesMapFieldsAndUppercaseOp() {
        put("USER", "u1", 1, Map.of("userName", "alice"));
        Map<String, Object> operation = new LinkedHashMap<>();
        operation.put("op", "REPLACE");
        operation.put("value", Map.of("displayName", "From Map", "nickName", "Nick"));
        Map<String, Object> result =
                service.patch(
                        1L,
                        "Users",
                        "u1",
                        Map.of("Operations", List.of(operation)),
                        "Bearer valid-token");
        assertEquals("From Map", result.get("displayName"));
        assertEquals("u1", result.get("id"));
        var stored = store.get(key(1L, "USER", "u1"));
        assertTrue(stored.getAttributesJson().contains("From Map"));
        verify(writes).synced(1L);
    }

    @Test
    void applyPatchCoversSelectedEmailAndPhoneBranches() {
        var raw = new LinkedHashMap<String, Object>();
        var emails = new ArrayList<Object>();
        emails.add("not-a-map");
        emails.add(Map.of("type", "home", "value", "home@example.test"));
        emails.add(Map.of("type", "work", "value", "old@example.test"));
        raw.put("emails", emails);

        ScimService.applyPatch(
                "Users", raw, "replace", "emails[type eq \"work\"].value", "new@example.test");
        assertEquals(
                "new@example.test",
                ((Map<?, ?>) ((List<?>) raw.get("emails")).get(2)).get("value"));

        ScimService.applyPatch(
                "Users",
                raw,
                "replace",
                "emails[type eq \"work\"]",
                Map.of("type", "work", "value", "whole@example.test"));
        assertEquals(
                "whole@example.test",
                ((Map<?, ?>) ((List<?>) raw.get("emails")).get(2)).get("value"));

        ScimService.applyPatch("Users", raw, "add", "emails[type eq \"work\"].primary", true);
        assertEquals(
                true, ((Map<?, ?>) ((List<?>) raw.get("emails")).get(2)).get("primary"));

        ScimService.applyPatch("Users", raw, "remove", "emails[type eq \"work\"].value", null);
        assertNull(((Map<?, ?>) ((List<?>) raw.get("emails")).get(2)).get("value"));

        ScimService.applyPatch("Users", raw, "remove", "emails[type eq \"work\"]", null);
        assertEquals(2, ((List<?>) raw.get("emails")).size());

        ScimService.applyPatch("Users", raw, "remove", "emails[type eq \"missing\"]", null);
        assertEquals(2, ((List<?>) raw.get("emails")).size());

        assertScim(
                400,
                () ->
                        ScimService.applyPatch(
                                "Users",
                                raw,
                                "replace",
                                "emails[type eq \"missing\"]",
                                Map.of("type", "missing")));
        assertScim(
                400,
                () ->
                        ScimService.applyPatch(
                                "Users",
                                raw,
                                "add",
                                "emails[type eq \"missing\"]",
                                Map.of("type", "missing")));

        var replacement = new LinkedHashMap<String, Object>();
        replacement.put("emails", new ArrayList<>(List.of(Map.of("type", "work", "value", "x"))));
        assertScim(
                400,
                () ->
                        ScimService.applyPatch(
                                "Users",
                                replacement,
                                "replace",
                                "emails[type eq \"work\"]",
                                "not-map"));

        var phones = new LinkedHashMap<String, Object>();
        phones.put("phoneNumbers", "not-a-collection");
        ScimService.applyPatch("Users", phones, "remove", "phoneNumbers[value eq \"1\"]", null);
        assertEquals(List.of(), phones.get("phoneNumbers"));

        var phoneList = new ArrayList<Object>();
        phoneList.add(Map.of("type", "work", "value", "123"));
        var phoneRaw = new LinkedHashMap<String, Object>();
        phoneRaw.put("phoneNumbers", phoneList);
        ScimService.applyPatch("Users", phoneRaw, "replace", "phoneNumbers[value eq \"123\"].type", "home");
        assertEquals(
                "home", ((Map<?, ?>) ((List<?>) phoneRaw.get("phoneNumbers")).get(0)).get("type"));

        var addRaw = new LinkedHashMap<String, Object>();
        addRaw.put("emails", new ArrayList<>(List.of(Map.of("type", "work", "value", "a"))));
        ScimService.applyPatch(
                "Users",
                addRaw,
                "add",
                "emails[type eq \"work\"]",
                Map.of("type", "work", "value", "b"));
        assertEquals(
                "b", ((Map<?, ?>) ((List<?>) addRaw.get("emails")).get(0)).get("value"));
    }

    @Test
    void applyPatchCoversGroupMemberTargetedAddReplaceRemoveAndInvalidValues() {
        var raw = new LinkedHashMap<String, Object>();
        var members = new ArrayList<Object>();
        members.add(Map.of("value", "u1"));
        members.add(Map.of("value", "u2"));
        members.add("non-map");
        raw.put("members", members);
        ScimService.applyPatch("Groups", raw, "remove", "members[value eq \"u1\"]", null);
        assertEquals(2, ((List<?>) raw.get("members")).size());

        raw.put("members", new ArrayList<>(List.of("non-map", Map.of("value", "u2"))));
        ScimService.applyPatch("Groups", raw, "remove", "members[value eq \"u1\"]", null);
        assertEquals(2, ((List<?>) raw.get("members")).size());

        raw.put("members", new ArrayList<>(List.of(Map.of("value", "u2"))));
        ScimService.applyPatch(
                "Groups",
                raw,
                "add",
                "members",
                List.of(Map.of("value", "u2"), Map.of("value", "u3")));
        assertEquals(2, ((List<?>) raw.get("members")).size());

        ScimService.applyPatch("Groups", raw, "replace", "members", List.of(Map.of("value", "u1")));
        assertEquals(List.of(Map.of("value", "u1")), raw.get("members"));

        assertScim(
                400,
                () -> ScimService.applyPatch("Groups", raw, "add", "members", "not-list"));
        assertScim(
                400,
                () ->
                        ScimService.applyPatch(
                                "Groups", raw, "replace", "members", Map.of("value", "u1")));

        raw.put("members", new ArrayList<>(List.of(Map.of("value", "u1"))));
        ScimService.applyPatch("Groups", raw, "remove", "MEMBERS", null);
        assertEquals(List.of(), raw.get("members"));

        assertScim(
                400,
                () ->
                        ScimService.applyPatch(
                                "Users", raw, "remove", "members[value eq \"u1\"]", null));

        var rawNoMembers = new LinkedHashMap<String, Object>();
        rawNoMembers.put("members", "bad");
        ScimService.applyPatch(
                "Groups", rawNoMembers, "add", "members", List.of(Map.of("value", "u1")));
        assertEquals(List.of(Map.of("value", "u1")), rawNoMembers.get("members"));
    }

    @Test
    void applyPatchCoversNestedEnterpriseExtensionAndPathValidation() {
        var raw = new LinkedHashMap<String, Object>();
        ScimService.applyPatch(
                "Users", raw, "replace", ScimService.ENTERPRISE, Map.of("employeeNumber", "1"));
        assertEquals(Map.of("employeeNumber", "1"), raw.get(ScimService.ENTERPRISE));
        ScimService.applyPatch("Users", raw, "remove", ScimService.ENTERPRISE, null);
        assertTrue(raw.containsKey(ScimService.ENTERPRISE));
        assertNull(raw.get(ScimService.ENTERPRISE));

        ScimService.applyPatch(
                "Users", raw, "replace", ScimService.ENTERPRISE + ":manager.value", "mgr1");
        assertEquals(
                Map.of("manager", Map.of("value", "mgr1")), raw.get(ScimService.ENTERPRISE));
        ScimService.applyPatch(
                "Users", raw, "remove", ScimService.ENTERPRISE + ":manager.value", null);
        assertNull(((Map<?, ?>) ((Map<?, ?>) raw.get(ScimService.ENTERPRISE)).get("manager")).get("value"));

        var raw2 = new LinkedHashMap<String, Object>();
        raw2.put("name", "not-a-map");
        ScimService.applyPatch("Users", raw2, "replace", "name.givenName", "After");
        assertEquals(Map.of("givenName", "After"), raw2.get("name"));

        var raw3 = new LinkedHashMap<String, Object>();
        raw3.put("name", Map.of("prefix", Map.of("existing", "yes")));
        ScimService.applyPatch("Users", raw3, "replace", "name.prefix.title", "Dr");
        Map<?, ?> prefix = (Map<?, ?>) ((Map<?, ?>) raw3.get("name")).get("prefix");
        assertEquals("Dr", prefix.get("title"));
        assertEquals("yes", prefix.get("existing"));
        ScimService.applyPatch("Users", raw3, "remove", "name.prefix.title", null);
        prefix = (Map<?, ?>) ((Map<?, ?>) raw3.get("name")).get("prefix");
        assertTrue(prefix.containsKey("title"));
        assertNull(prefix.get("title"));

        var raw4 = new LinkedHashMap<String, Object>();
        raw4.put("name", Map.of("prefix", "scalar"));
        ScimService.applyPatch("Users", raw4, "replace", "name.prefix.title", "Dr");
        assertEquals(
                "Dr",
                ((Map<?, ?>) ((Map<?, ?>) raw4.get("name")).get("prefix")).get("title"));

        var raw5 = new LinkedHashMap<String, Object>();
        raw5.put("displayName", "Before");
        ScimService.applyPatch("Users", raw5, "remove", "displayName", null);
        assertTrue(raw5.containsKey("displayName"));
        assertNull(raw5.get("displayName"));

        String urn = DirectoryLoginSubjectService.EXTENSION;
        ScimService.applyPatch("Users", raw5, "replace", urn, Map.of("stableSubject", "s"));
        assertEquals(Map.of("stableSubject", "s"), raw5.get(urn));

        assertScim(
                400,
                () ->
                        ScimService.applyPatch(
                                "Users", new LinkedHashMap<>(), "replace", "password.x", "x"));
        assertScim(
                400,
                () ->
                        ScimService.applyPatch(
                                "Users", new LinkedHashMap<>(), "replace", "unknown", "x"));
        assertScim(
                400,
                () ->
                        ScimService.applyPatch(
                                "Users", new LinkedHashMap<>(), "replace", "unknown[0]", "x"));
        assertScim(
                400,
                () ->
                        ScimService.applyPatch(
                                "Groups", new LinkedHashMap<>(), "replace", "userName", "x"));
    }

    @Test
    void patchEndToEndUpdatesSelectedEmailValue() {
        var user = new LinkedHashMap<String, Object>();
        user.put("userName", "alice");
        user.put("emails", new ArrayList<>(List.of(Map.of("type", "work", "value", "old@example.test"))));
        put("USER", "u1", 1, user);
        Map<String, Object> result =
                service.patch(
                        1L,
                        "Users",
                        "u1",
                        Map.of(
                                "Operations",
                                List.of(
                                        Map.of(
                                                "op",
                                                "replace",
                                                "path",
                                                "emails[type eq \"work\"].value",
                                                "value",
                                                "new@example.test"))),
                        "Bearer valid-token");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> emails = (List<Map<String, Object>>) result.get("emails");
        assertEquals("new@example.test", emails.get(0).get("value"));
    }

    @Test
    void patchEndToEndUpdatesGroupMembersAndRejectsValidationErrors() {
        put("USER", "u1", 1, Map.of("userName", "alice"));
        put("USER", "u2", 1, Map.of("userName", "bob"));
        put(
                "GROUP",
                "g1",
                1,
                Map.of(
                        "displayName",
                        "Team",
                        "members",
                        List.of(Map.of("value", "u1"), Map.of("value", "u2"))));
        Map<String, Object> removed =
                service.patch(
                        1L,
                        "Groups",
                        "g1",
                        Map.of(
                                "Operations",
                                List.of(
                                        Map.of(
                                                "op",
                                                "remove",
                                                "path",
                                                "members[value eq \"u1\"]"))),
                        "Bearer valid-token");
        assertEquals(List.of(Map.of("value", "u2")), removed.get("members"));
        assertEquals("Team", removed.get("displayName"));

        Map<String, Object> added =
                service.patch(
                        1L,
                        "Groups",
                        "g1",
                        Map.of(
                                "Operations",
                                List.of(
                                        Map.of(
                                                "op",
                                                "add",
                                                "path",
                                                "members",
                                                "value",
                                                List.of(Map.of("value", "u1"))))),
                        "Bearer valid-token");
        assertEquals(List.of(Map.of("value", "u2"), Map.of("value", "u1")), added.get("members"));

        Map<String, Object> replaced =
                service.patch(
                        1L,
                        "Groups",
                        "g1",
                        Map.of(
                                "Operations",
                                List.of(
                                        Map.of(
                                                "op",
                                                "replace",
                                                "path",
                                                "members",
                                                "value",
                                                List.of(Map.of("value", "u1"))))),
                        "Bearer valid-token");
        assertEquals(List.of(Map.of("value", "u1")), replaced.get("members"));

        assertScim(
                400,
                () ->
                        service.patch(
                                1L,
                                "Groups",
                                "g1",
                                Map.of(
                                        "Operations",
                                        List.of(Map.of("op", "add", "path", "members", "value", "x"))),
                                "Bearer valid-token"));
        assertScim(
                404,
                () ->
                        service.patch(
                                1L,
                                "Groups",
                                "g1",
                                Map.of(
                                        "Operations",
                                        List.of(
                                                Map.of(
                                                        "op",
                                                        "replace",
                                                        "path",
                                                        "members",
                                                        "value",
                                                        List.of(Map.of("value", "ghost"))))),
                                "Bearer valid-token"));

        put("USER", "u3", 1, Map.of("userName", "carol"));
        assertScim(
                409,
                () ->
                        service.patch(
                                1L,
                                "Users",
                                "u3",
                                Map.of(
                                        "Operations",
                                        List.of(
                                                Map.of(
                                                        "op",
                                                        "replace",
                                                        "path",
                                                        "userName",
                                                        "value",
                                                        "alice"))),
                                "Bearer valid-token"));
        assertScim(
                400,
                () ->
                        service.patch(
                                1L,
                                "Users",
                                "u3",
                                Map.of(
                                        "Operations",
                                        List.of(
                                                Map.of(
                                                        "op",
                                                        "replace",
                                                        "path",
                                                        "active",
                                                        "value",
                                                        "yes"))),
                                "Bearer valid-token"));
    }

    @Test
    void deleteUserMarksDeletedClearsNamesAndMembershipEdges() {
        var names = mock(DirectoryScimNameDao.class);
        ReflectionTestUtils.setField(service, "names", names);
        put("USER", "u1", 1, Map.of("userName", "alice", "active", true));
        put("USER", "u2", 1, Map.of("userName", "bob"));
        var groupMembers = new ArrayList<Object>();
        groupMembers.add(Map.of("value", "u1"));
        groupMembers.add(Map.of("value", "u2"));
        groupMembers.add("raw-member");
        var groupAttrs = new LinkedHashMap<String, Object>();
        groupAttrs.put("displayName", "Team");
        groupAttrs.put("members", groupMembers);
        put("GROUP", "g1", 1, groupAttrs);
        var noMembers = new LinkedHashMap<String, Object>();
        noMembers.put("displayName", "NoMembers");
        put("GROUP", "g2", 1, noMembers);
        put("ORG", "o1", 1, Map.of("name", "Org"));

        service.delete(1L, "Users", "u1", "Bearer valid-token");

        var deleted = store.get(key(1L, "USER", "u1"));
        assertEquals(0, deleted.getActive());
        assertTrue(deleted.getAttributesJson().contains("\"_deleted\":true"));
        verify(writes).clearOwnerRelations(1L, "USER", "u1");
        verify(names).clear(1L, "u1");
        verify(names, never()).reserve(anyLong(), anyString(), anyString());
        var group = store.get(key(1L, "GROUP", "g1"));
        assertFalse(group.getAttributesJson().contains("\"value\":\"u1\""));
        assertTrue(group.getAttributesJson().contains("\"value\":\"u2\""));
        assertTrue(group.getAttributesJson().contains("raw-member"));
        verify(publisher).writeUser(any(), any(), anyMap(), eq(false));
        verify(roles).recompute(1L);
        verify(writes).synced(1L);
    }

    @Test
    void deleteGroupMarksDeletedEmptiesMembersAndClearsRelations() {
        put("USER", "u1", 1, Map.of("userName", "alice"));
        put(
                "GROUP",
                "g1",
                1,
                Map.of("displayName", "Team", "members", List.of(Map.of("value", "u1"))));
        service.delete(1L, "Groups", "g1", "Bearer valid-token");
        var deleted = store.get(key(1L, "GROUP", "g1"));
        assertEquals(0, deleted.getActive());
        assertTrue(deleted.getAttributesJson().contains("\"members\":[]"));
        verify(writes).clearGroupRelations(1L, "g1");
        verify(writes, never()).relation(any());
        assertScim(404, () -> service.delete(1L, "Groups", "missing", "Bearer valid-token"));
    }

    @Test
    void staticHelpersCoverKindAndText() {
        assertEquals("USER", ScimService.kind("Users"));
        assertEquals("GROUP", ScimService.kind("Groups"));
        assertScim(404, () -> ScimService.kind("Other"));
        assertEquals("x", ScimService.text("x"));
        assertNull(ScimService.text(null));
        assertEquals("5", ScimService.text(5));
    }

    private static ScimException assertScim(int status, Executable action) {
        ScimException exception = assertThrows(ScimException.class, action);
        assertEquals(status, exception.status, exception.getMessage());
        return exception;
    }

    private void put(String type, String id, int active, Map<String, Object> attrs) {
        var object = new DirectoryObjectDO();
        object.setSourceId(1L);
        object.setObjectType(type);
        object.setExternalId(id);
        object.setActive(active);
        object.setAttributesJson(JSON.toJSONString(attrs));
        store.put(key(1L, type, id), object);
    }

    private static String key(Object source, Object type, Object id) {
        return source + ":" + type + ":" + id;
    }

    private static DirectoryRelationDO relation(String ownerType, String owner, String target) {
        var relation = new DirectoryRelationDO();
        relation.setSourceId(1L);
        relation.setOwnerType(ownerType);
        relation.setOwnerExternalId(owner);
        relation.setTargetExternalId(target);
        relation.setRelationType("MEMBER_OF");
        return relation;
    }

    private static List<Map<String, Object>> defaultRules() {
        return List.of(
                Map.of(
                        "target", "externalId",
                        "sourcePath", "id",
                        "transform", "NONE",
                        "emptyPolicy", "REJECT"),
                Map.of(
                        "target", "nickname",
                        "sourcePath", "name.formatted",
                        "transform", "TRIM",
                        "emptyPolicy", "KEEP"));
    }

    private static List<Map<String, Object>> managerRules(String managerEmptyPolicy) {
        return List.of(
                Map.of(
                        "target", "externalId",
                        "sourcePath", "id",
                        "transform", "NONE",
                        "emptyPolicy", "REJECT"),
                Map.of(
                        "target", "managerId",
                        "sourcePath", ScimService.ENTERPRISE + ":manager.value",
                        "transform", "NONE",
                        "emptyPolicy", managerEmptyPolicy));
    }
}
