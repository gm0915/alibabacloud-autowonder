package com.aliyun.autowonder.auth.directory;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.aliyun.autowonder.auth.directory.dto.DirectorySnapshotVO;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Date;
import java.util.List;

/**
 * Snapshot projection: which objects become organizations/records, how MEMBER_OF edges split into
 * departments vs groups, and how tolerant the optional attribute projection has to be. The linked
 * account's managed sources are a batch lookup, so that wiring is pinned here too.
 */
class DirectorySnapshotServiceTest {

    private static final long SOURCE_ID = 7L;
    private static final long LINKED_USER_ID = 42L;
    private static final Date LAST_SYNC = new Date(1_700_000_000_000L);

    private final DirectorySourceService sourceService = mock(DirectorySourceService.class);
    private final DirectoryObjectDao directoryObjectDao = mock(DirectoryObjectDao.class);
    private final DirectoryRelationDao directoryRelationDao = mock(DirectoryRelationDao.class);
    private final DirectoryUserLinkDao directoryUserLinkDao = mock(DirectoryUserLinkDao.class);
    private final DirectorySnapshotService service =
            new DirectorySnapshotService(
                    sourceService, directoryObjectDao, directoryRelationDao, directoryUserLinkDao);

    @BeforeEach
    void stubSource() {
        when(sourceService.findRequired(SOURCE_ID))
                .thenReturn(source(SOURCE_ID, "Feishu Corp", LAST_SYNC));
    }

    @Test
    void organizationsCarryHierarchyKindAndManager() {
        when(directoryObjectDao.listBySource(SOURCE_ID))
                .thenReturn(
                        List.of(
                                object(
                                        "ORG",
                                        "dept-b",
                                        "Delivery",
                                        "dept-a",
                                        "{\"managerId\":\"u-9\"}"),
                                object("GROUP", "g-squad", "Squad", null, null),
                                object("ORG", "dept-a", "Engineering", null, null)));

        DirectorySnapshotVO snapshot = service.snapshot(SOURCE_ID);

        assertEquals(SOURCE_ID, snapshot.getSourceId());
        assertEquals("Feishu Corp", snapshot.getSourceName());
        assertEquals(LAST_SYNC, snapshot.getLastSuccessfulSyncAt());
        assertEquals(List.of("dept-a", "dept-b", "g-squad"), idsOf(snapshot.getOrganizations()));

        DirectorySnapshotVO.Organization engineering = snapshot.getOrganizations().get(0);
        assertEquals("DEPARTMENT", engineering.getKind());
        assertEquals("Engineering", engineering.getName());
        assertNull(engineering.getParentId());
        assertNull(engineering.getManagerId());

        DirectorySnapshotVO.Organization delivery = snapshot.getOrganizations().get(1);
        assertEquals("DEPARTMENT", delivery.getKind());
        assertEquals("dept-a", delivery.getParentId());
        assertEquals("u-9", delivery.getManagerId());

        DirectorySnapshotVO.Organization squad = snapshot.getOrganizations().get(2);
        assertEquals("GROUP", squad.getKind());

        assertTrue(snapshot.getRecords().isEmpty());
    }

    @Test
    void membershipsSplitIntoDepartmentsGroupsAndPrimaryDepartment() {
        when(directoryObjectDao.listBySource(SOURCE_ID))
                .thenReturn(
                        List.of(
                                object(
                                        "USER",
                                        "u-1",
                                        "Alice",
                                        null,
                                        "{\"scimExternalId\":\"scim-1\"}"),
                                object("ORG", "dept-a", "Engineering", null, null),
                                object("ORG", "dept-b", "Delivery", null, null),
                                object("GROUP", "g-squad", "Squad", null, null)));
        when(directoryRelationDao.listBySource(SOURCE_ID))
                .thenReturn(
                        List.of(
                                relation("USER", "u-1", "dept-b", 1),
                                relation("USER", "u-1", "group-not-in-objects", 0),
                                relation("USER", "u-1", "g-squad", 0),
                                relation("USER", "u-1", "dept-a", 0)));

        DirectorySnapshotVO.Record record = service.snapshot(SOURCE_ID).getRecords().get(0);

        assertEquals("u-1", record.getSourceMemberId());
        assertEquals("scim-1", record.getScimExternalId());
        assertEquals("Alice", record.getDisplayName());
        assertEquals(List.of("dept-a", "dept-b"), record.getDepartmentIds());
        assertEquals("dept-b", record.getPrimaryDepartmentId());
        assertEquals(List.of("g-squad"), record.getGroupIds());
        assertNull(record.getUserId());
        assertNull(record.getCreationOrigin());
        assertTrue(record.getManagedSources().isEmpty());
    }

    @Test
    void linkedUserResolvesUsernameAndCrossSourceManagedSources() {
        when(directoryObjectDao.listBySource(SOURCE_ID))
                .thenReturn(
                        List.of(object("USER", "u-1", "Alice", null, "{\"userName\":\"alice\"}")));
        when(directoryUserLinkDao.listActiveBySource(SOURCE_ID))
                .thenReturn(List.of(link(SOURCE_ID, "u-1", LINKED_USER_ID)));
        when(sourceService.listSources())
                .thenReturn(List.of(sourceItem(9L, "LDAP"), sourceItem(SOURCE_ID, "Feishu Corp")));
        when(directoryUserLinkDao.listActiveByUserIds(any()))
                .thenReturn(
                        List.of(
                                link(9L, "ldap-1", LINKED_USER_ID),
                                link(SOURCE_ID, "u-1", LINKED_USER_ID)));

        DirectorySnapshotVO.Record record = service.snapshot(SOURCE_ID).getRecords().get(0);

        assertEquals(LINKED_USER_ID, record.getUserId());
        assertEquals("alice", record.getUsername());
        // Sorted by sourceId so repeated snapshots diff cleanly.
        assertEquals(List.of("Feishu Corp", "LDAP"), record.getManagedSources());
        verify(directoryUserLinkDao).listActiveByUserIds(any());
    }

    @Test
    void malformedAttributesJsonIsTreatedAsAbsent() {
        when(directoryObjectDao.listBySource(SOURCE_ID))
                .thenReturn(
                        List.of(
                                object("ORG", "dept-a", "Engineering", null, "{not-json"),
                                object("USER", "u-1", "Alice", null, "[still not an object")));

        DirectorySnapshotVO snapshot = service.snapshot(SOURCE_ID);

        assertNull(snapshot.getOrganizations().get(0).getManagerId());
        DirectorySnapshotVO.Record record = snapshot.getRecords().get(0);
        assertNull(record.getScimExternalId());
        assertNull(record.getUsername());
    }

    @Test
    void inactiveUsersAreNotRecords() {
        DirectoryObjectDO inactive = object("USER", "u-1", "Alice", null, null);
        inactive.setActive(0);
        when(directoryObjectDao.listBySource(SOURCE_ID)).thenReturn(List.of(inactive));

        assertTrue(service.snapshot(SOURCE_ID).getRecords().isEmpty());
    }

    @Test
    void emptySourceYieldsEmptyLists() {
        when(directoryObjectDao.listBySource(SOURCE_ID)).thenReturn(List.of());
        when(directoryRelationDao.listBySource(SOURCE_ID)).thenReturn(List.of());
        when(directoryUserLinkDao.listActiveBySource(SOURCE_ID)).thenReturn(List.of());

        DirectorySnapshotVO snapshot = service.snapshot(SOURCE_ID);

        assertEquals(SOURCE_ID, snapshot.getSourceId());
        assertTrue(snapshot.getOrganizations().isEmpty());
        assertTrue(snapshot.getRecords().isEmpty());
    }

    private static List<String> idsOf(List<DirectorySnapshotVO.Organization> organizations) {
        return organizations.stream().map(DirectorySnapshotVO.Organization::getId).toList();
    }

    private static DirectorySourceDO source(Long id, String name, Date lastSuccessfulSyncAt) {
        DirectorySourceDO source = new DirectorySourceDO();
        source.setId(id);
        source.setName(name);
        source.setEnabled(1);
        source.setLastSuccessfulSyncAt(lastSuccessfulSyncAt);
        return source;
    }

    private static DirectorySourceService.SourceItem sourceItem(Long id, String name) {
        DirectorySourceService.SourceItem item = new DirectorySourceService.SourceItem();
        item.setId(id);
        item.setName(name);
        return item;
    }

    private static DirectoryObjectDO object(
            String objectType,
            String externalId,
            String displayName,
            String parentExternalId,
            String attributesJson) {
        DirectoryObjectDO object = new DirectoryObjectDO();
        object.setSourceId(SOURCE_ID);
        object.setObjectType(objectType);
        object.setExternalId(externalId);
        object.setDisplayName(displayName);
        object.setParentExternalId(parentExternalId);
        object.setAttributesJson(attributesJson);
        object.setActive(1);
        return object;
    }

    private static DirectoryRelationDO relation(
            String ownerType, String ownerExternalId, String targetExternalId, int primary) {
        DirectoryRelationDO relation = new DirectoryRelationDO();
        relation.setSourceId(SOURCE_ID);
        relation.setOwnerType(ownerType);
        relation.setOwnerExternalId(ownerExternalId);
        relation.setRelationType("MEMBER_OF");
        relation.setTargetExternalId(targetExternalId);
        relation.setIsPrimary(primary);
        return relation;
    }

    private static DirectoryUserLinkDO link(Long sourceId, String externalId, Long userId) {
        DirectoryUserLinkDO link = new DirectoryUserLinkDO();
        link.setSourceId(sourceId);
        link.setExternalId(externalId);
        link.setUserId(userId);
        link.setStatus("ACTIVE");
        return link;
    }
}
