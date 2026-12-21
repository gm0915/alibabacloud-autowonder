package com.aliyun.autowonder.auth.directory;

import com.aliyun.autowonder.auth.directory.dto.DirectorySnapshotVO;
import com.aliyun.autowonder.json.JSON;
import com.aliyun.autowonder.json.JSONObject;

import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * 目录来源快照：把某一来源下的对象与关系边还原成组织树 + 人员行，供平台管理员预览 同步结果。只读；不触发同步，也不回写任何表。
 *
 * <p>容错约定：{@code attributes_json} 由来源提供，可能残缺或非法，解析失败时可选字段 一律按缺失处理（null），绝不让快照整体失败。输出顺序固定（组织按
 * id、人员按来源标识）， 便于前端 diff 与测试断言。
 */
@Service
public class DirectorySnapshotService {

    private static final String OBJECT_TYPE_USER = "USER";
    private static final String OBJECT_TYPE_ORG = "ORG";
    private static final String OBJECT_TYPE_GROUP = "GROUP";
    private static final String OWNER_TYPE_USER = "USER";
    private static final String RELATION_MEMBER_OF = "MEMBER_OF";
    private static final String KIND_DEPARTMENT = "DEPARTMENT";
    private static final String KIND_GROUP = "GROUP";
    private static final String ATTRIBUTE_MANAGER_ID = "managerId";
    private static final String ATTRIBUTE_SCIM_EXTERNAL_ID = "scimExternalId";
    private static final String ATTRIBUTE_USER_NAME = "userName";

    @org.springframework.beans.factory.annotation.Autowired private DirectoryWriteDao writes;
    private final DirectorySourceService sourceService;
    private final DirectoryObjectDao directoryObjectDao;
    private final DirectoryRelationDao directoryRelationDao;
    private final DirectoryUserLinkDao directoryUserLinkDao;

    public DirectorySnapshotService(
            DirectorySourceService sourceService,
            DirectoryObjectDao directoryObjectDao,
            DirectoryRelationDao directoryRelationDao,
            DirectoryUserLinkDao directoryUserLinkDao) {
        this.sourceService = sourceService;
        this.directoryObjectDao = directoryObjectDao;
        this.directoryRelationDao = directoryRelationDao;
        this.directoryUserLinkDao = directoryUserLinkDao;
    }

    @org.springframework.transaction.annotation.Transactional(
            readOnly = true,
            isolation = org.springframework.transaction.annotation.Isolation.REPEATABLE_READ)
    public DirectorySnapshotVO snapshot(Long sourceId) {
        DirectorySourceDO source = sourceService.findRequired(sourceId);
        DirectorySnapshotVO snapshot = new DirectorySnapshotVO();
        snapshot.setSourceId(source.getId());
        snapshot.setSourceName(source.getName());
        snapshot.setLastSuccessfulSyncAt(source.getLastSuccessfulSyncAt());

        List<DirectoryObjectDO> objects = nullSafe(directoryObjectDao.listBySource(source.getId()));
        List<DirectoryRelationDO> relations =
                nullSafe(directoryRelationDao.listBySource(source.getId()));
        List<DirectoryUserLinkDO> links =
                nullSafe(directoryUserLinkDao.listActiveBySource(source.getId()));

        Set<String> organizationIds = new HashSet<>();
        Set<String> groupIds = new HashSet<>();
        List<DirectoryObjectDO> userObjects = new ArrayList<>();
        List<DirectorySnapshotVO.Organization> organizations = new ArrayList<>();
        for (DirectoryObjectDO object : objects) {
            if (object == null || object.getExternalId() == null) {
                continue;
            }
            if (OBJECT_TYPE_ORG.equals(object.getObjectType())
                    || OBJECT_TYPE_GROUP.equals(object.getObjectType())) {
                if (!isActive(object)) continue;
                organizations.add(toOrganization(object));
                if (OBJECT_TYPE_GROUP.equals(object.getObjectType())) {
                    groupIds.add(object.getExternalId());
                } else {
                    organizationIds.add(object.getExternalId());
                }
            } else if (OBJECT_TYPE_USER.equals(object.getObjectType())) {
                userObjects.add(object);
            }
        }
        organizations.sort(
                Comparator.comparing(
                                DirectorySnapshotVO.Organization::getId,
                                Comparator.nullsLast(Comparator.<String>naturalOrder()))
                        .thenComparing(
                                DirectorySnapshotVO.Organization::getKind,
                                Comparator.nullsLast(Comparator.<String>naturalOrder())));
        snapshot.setOrganizations(organizations);

        Map<String, DirectoryUserLinkDO> linkByExternalId = new HashMap<>();
        for (DirectoryUserLinkDO link : links) {
            if (link != null && link.getExternalId() != null) {
                linkByExternalId.putIfAbsent(link.getExternalId(), link);
            }
        }
        Map<Long, List<String>> managedSourcesByUserId =
                resolveManagedSources(linkByExternalId.values());

        Map<String, List<DirectoryRelationDO>> relationsByOwner = groupUserRelations(relations);
        List<DirectorySnapshotVO.Record> records = new ArrayList<>();
        for (DirectoryObjectDO object : userObjects) {
            if (!isActive(object)) {
                continue;
            }
            records.add(
                    toRecord(
                            object,
                            relationsByOwner,
                            organizationIds,
                            groupIds,
                            linkByExternalId,
                            managedSourcesByUserId));
        }
        records.sort(
                Comparator.comparing(
                        DirectorySnapshotVO.Record::getSourceMemberId,
                        Comparator.nullsLast(Comparator.<String>naturalOrder())));
        snapshot.setRecords(records);
        return snapshot;
    }

    private DirectorySnapshotVO.Organization toOrganization(DirectoryObjectDO object) {
        boolean group = OBJECT_TYPE_GROUP.equals(object.getObjectType());
        DirectorySnapshotVO.Organization organization = new DirectorySnapshotVO.Organization();
        organization.setId(object.getExternalId());
        organization.setName(object.getDisplayName());
        organization.setKind(group ? KIND_GROUP : KIND_DEPARTMENT);
        organization.setParentId(object.getParentExternalId());
        organization.setManagerId(attribute(object.getAttributesJson(), ATTRIBUTE_MANAGER_ID));
        return organization;
    }

    private DirectorySnapshotVO.Record toRecord(
            DirectoryObjectDO object,
            Map<String, List<DirectoryRelationDO>> relationsByOwner,
            Set<String> organizationIds,
            Set<String> groupIds,
            Map<String, DirectoryUserLinkDO> linkByExternalId,
            Map<Long, List<String>> managedSourcesByUserId) {
        String externalId = object.getExternalId();
        JSONObject attributes = parseAttributes(object.getAttributesJson());
        DirectorySnapshotVO.Record record = new DirectorySnapshotVO.Record();
        record.setSourceMemberId(externalId);
        record.setDisplayName(object.getDisplayName());
        record.setScimExternalId(attribute(attributes, ATTRIBUTE_SCIM_EXTERNAL_ID));
        if (record.getScimExternalId() == null)
            record.setScimExternalId(attribute(attributes, "externalId"));
        record.setUsername(attribute(attributes, ATTRIBUTE_USER_NAME));
        record.setManagerId(attribute(attributes, ATTRIBUTE_MANAGER_ID));

        List<DirectoryRelationDO> ownerRelations =
                new ArrayList<>(relationsByOwner.getOrDefault(externalId, List.of()));
        ownerRelations.sort(
                Comparator.comparing(
                        DirectoryRelationDO::getTargetExternalId,
                        Comparator.nullsLast(Comparator.<String>naturalOrder())));
        Set<String> departmentIds = new LinkedHashSet<>();
        Set<String> memberGroupIds = new LinkedHashSet<>();
        String primaryDepartmentId = null;
        for (DirectoryRelationDO relation : ownerRelations) {
            String target = relation.getTargetExternalId();
            if (organizationIds.contains(target)) {
                departmentIds.add(target);
                if (primaryDepartmentId == null
                        && Integer.valueOf(1).equals(relation.getIsPrimary())) {
                    primaryDepartmentId = target;
                }
            } else if (groupIds.contains(target)) {
                memberGroupIds.add(target);
            }
        }
        record.setDepartmentIds(new ArrayList<>(departmentIds));
        record.setPrimaryDepartmentId(primaryDepartmentId);
        record.setGroupIds(new ArrayList<>(memberGroupIds));

        DirectoryUserLinkDO link = linkByExternalId.get(externalId);
        if (link != null) {
            record.setUserId(link.getUserId());
            record.setManagedSources(
                    new ArrayList<>(
                            managedSourcesByUserId.getOrDefault(link.getUserId(), List.of())));
        }
        return record;
    }

    /** USER 的 MEMBER_OF 边按 owner 归组；其余 owner/关系类型本快照不消费。 */
    private static Map<String, List<DirectoryRelationDO>> groupUserRelations(
            List<DirectoryRelationDO> relations) {
        Map<String, List<DirectoryRelationDO>> byOwner = new HashMap<>();
        for (DirectoryRelationDO relation : relations) {
            if (relation == null
                    || !OWNER_TYPE_USER.equals(relation.getOwnerType())
                    || !RELATION_MEMBER_OF.equals(relation.getRelationType())
                    || relation.getOwnerExternalId() == null
                    || relation.getTargetExternalId() == null) {
                continue;
            }
            byOwner.computeIfAbsent(relation.getOwnerExternalId(), key -> new ArrayList<>())
                    .add(relation);
        }
        return byOwner;
    }

    /** 已绑定账号的全部有效来源名称（跨来源）。一次批量查询 + 一次来源列表查询， 按 sourceId 升序输出，保证同一账号多次快照的顺序一致。 */
    private Map<Long, List<String>> resolveManagedSources(Collection<DirectoryUserLinkDO> links) {
        Map<Long, List<String>> result = new HashMap<>();
        Set<Long> userIds = new LinkedHashSet<>();
        for (DirectoryUserLinkDO link : links) {
            if (link.getUserId() != null) {
                userIds.add(link.getUserId());
            }
        }
        if (userIds.isEmpty()) {
            return result;
        }
        Map<Long, String> sourceNames = new HashMap<>();
        for (DirectorySourceService.SourceItem item : nullSafe(sourceService.listSources())) {
            if (item != null && item.getId() != null) {
                sourceNames.put(item.getId(), item.getName());
            }
        }
        Map<Long, Map<Long, String>> namesByUser = new HashMap<>();
        for (DirectoryUserLinkDO link :
                nullSafe(directoryUserLinkDao.listActiveByUserIds(userIds))) {
            if (link == null || link.getUserId() == null || link.getSourceId() == null) {
                continue;
            }
            String sourceName = sourceNames.get(link.getSourceId());
            if (sourceName == null) {
                continue;
            }
            namesByUser
                    .computeIfAbsent(link.getUserId(), key -> new TreeMap<>())
                    .put(link.getSourceId(), sourceName);
        }
        namesByUser.forEach((userId, names) -> result.put(userId, new ArrayList<>(names.values())));
        return result;
    }

    /** 缺省（null）按有效处理，与数据库默认值 1 一致；显式 0 才是停用。 */
    private static boolean isActive(DirectoryObjectDO object) {
        return !Integer.valueOf(0).equals(object.getActive());
    }

    private static String attribute(String attributesJson, String key) {
        return attribute(parseAttributes(attributesJson), key);
    }

    private static String attribute(JSONObject attributes, String key) {
        return attributes == null ? null : attributes.getString(key);
    }

    /** 来源投影可能残缺或非法：解析失败一律视为无属性，不让单个对象拖垮整份快照。 */
    private static JSONObject parseAttributes(String attributesJson) {
        if (attributesJson == null || attributesJson.isBlank()) {
            return null;
        }
        try {
            return JSON.parseObject(attributesJson);
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static <T> List<T> nullSafe(List<T> values) {
        return values == null ? List.of() : values;
    }
}
