package com.aliyun.autowonder.auth.directory;

import com.aliyun.autowonder.json.JSON;
import com.aliyun.autowonder.user.UserDO;
import com.aliyun.autowonder.user.UserDao;
import com.aliyun.autowonder.user.origin.UserCreationEvidenceDO;
import com.aliyun.autowonder.user.origin.UserCreationEvidenceDao;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;

/** 外部读取完成后，在来源行锁下校验版本与组织图，再原子发布。 */
@Service
public class DirectoryPublishService {
    @org.springframework.beans.factory.annotation.Autowired private DirectoryProposalDao proposals;

    @org.springframework.beans.factory.annotation.Autowired
    private DirectoryAttributeService attributes;

    @org.springframework.beans.factory.annotation.Autowired private DirectoryPageStore pages;
    @org.springframework.beans.factory.annotation.Autowired private DirectoryCursorDao cursors;

    @org.springframework.beans.factory.annotation.Autowired
    private DirectoryReferenceDao references;

    @org.springframework.beans.factory.annotation.Autowired
    private DirectoryLoginSubjectService loginSubjects;

    private final DirectoryWriteDao dao;

    @org.springframework.beans.factory.annotation.Autowired
    private DirectoryRelationDao relationDao;

    private final DirectoryObjectDao objects;
    private final DirectoryConfigurationService configurations;
    private final DirectoryMappingService mapping;

    @org.springframework.beans.factory.annotation.Autowired
    private DirectoryRoleService roleService;

    @org.springframework.beans.factory.annotation.Autowired
    private com.aliyun.autowonder.auth.federation.FederatedIdentityDao identities;

    private final UserDao users;
    private final UserCreationEvidenceDao evidence;

    public DirectoryPublishService(
            DirectoryWriteDao dao,
            DirectoryObjectDao objects,
            DirectoryConfigurationService configurations,
            DirectoryMappingService mapping,
            UserDao users,
            UserCreationEvidenceDao evidence) {
        this.dao = dao;
        this.objects = objects;
        this.configurations = configurations;
        this.mapping = mapping;
        this.users = users;
        this.evidence = evidence;
    }

    @Transactional
    public Map<String, Object> publish(
            Long sourceId, Long expectedVersion, DirectoryPullResult result, boolean preview) {
        return publishInternal(sourceId, expectedVersion, result, preview, false);
    }

    @Transactional
    public Map<String, Object> publishLeased(
            Long sourceId,
            Long version,
            DirectoryPullResult result,
            boolean preview,
            String owner) {
        dao.lockSource(sourceId);
        if (!Objects.equals(owner, dao.leaseOwner(sourceId)))
            throw DirectoryMappingService.invalid();
        return publishInternal(sourceId, version, result, preview, false);
    }

    private Map<String, Object> publishInternal(
            Long sourceId,
            Long expectedVersion,
            DirectoryPullResult result,
            boolean preview,
            boolean approved) {
        DirectorySourceDO source = dao.lockSource(sourceId);
        if (source == null) throw DirectoryMappingService.invalid();
        DirectoryConfigurationDO config = configurations.required(sourceId);
        if (!Objects.equals(expectedVersion, config.getVersion()))
            throw DirectoryMappingService.invalid();
        validateTree(result.objects());
        Map<String, Map<String, Object>> mapped = new LinkedHashMap<>();
        for (var user : result.users().entrySet()) {
            var fields =
                    mapping.apply(
                            source.getSourceType(), configurations.rules(config), user.getValue());
            // 原生稳定键由协议层核验，通用映射不能将它改为可变/共享字段。
            if (!user.getKey().equals(fields.get("externalId")))
                throw DirectoryMappingService.invalid();
            mapped.put(user.getKey(), fields);
        }
        var previousObjects = objects.listBySource(sourceId);
        Set<String> currentUserIds = new HashSet<>(result.users().keySet());
        long missing =
                previousObjects.stream()
                        .filter(
                                o ->
                                        "USER".equals(o.getObjectType())
                                                && !Integer.valueOf(0).equals(o.getActive())
                                                && !currentUserIds.contains(o.getExternalId()))
                        .count();
        Set<String> previouslyActive = new HashSet<>();
        for (var previous : previousObjects)
            if ("USER".equals(previous.getObjectType())
                    && !Integer.valueOf(0).equals(previous.getActive()))
                previouslyActive.add(previous.getExternalId());
        long inactive =
                result.objects().stream()
                        .filter(
                                o ->
                                        "USER".equals(o.getObjectType())
                                                && Integer.valueOf(0).equals(o.getActive())
                                                && previouslyActive.contains(o.getExternalId()))
                        .count();
        Set<String> currentNodes = new HashSet<>();
        for (var object : result.objects())
            if (!"USER".equals(object.getObjectType()))
                currentNodes.add(object.getObjectType() + ":" + object.getExternalId());
        boolean removedNodes =
                previousObjects.stream()
                        .anyMatch(
                                o ->
                                        !"USER".equals(o.getObjectType())
                                                && !Integer.valueOf(0).equals(o.getActive())
                                                && !currentNodes.contains(
                                                        o.getObjectType()
                                                                + ":"
                                                                + o.getExternalId()));
        Map<String, Object> settings = configurations.config(config);
        long count = result.users().size();
        int limit = settings.get("batchDisableLimit") instanceof Number n ? n.intValue() : 20;
        double ratio =
                settings.get("batchDisableRatio") instanceof Number n ? n.doubleValue() : 0.1;
        if (limit < 1 || ratio <= 0 || ratio > 1) throw DirectoryMappingService.invalid();
        if (!preview
                && !approved
                && !(result.explicitDisableIds().size() == 1
                        && inactive == 1
                        && missing == 0
                        && !removedNodes)
                && (removedNodes || (inactive + missing) > 0)
                && (removedNodes
                        || (inactive + missing) >= limit
                        || (count + missing > 0
                                && (double) (inactive + missing) / (count + missing) >= ratio))) {
            var proposal = new DirectoryProposalDO();
            proposal.setId(UUID.randomUUID().toString());
            proposal.setSourceId(sourceId);
            proposal.setVersion(expectedVersion);
            proposal.setStatus("PENDING_REVIEW");
            proposal.setPayloadJson(JSON.toJSONString(result));
            proposal.setFingerprint(fingerprint(result));
            proposal.setStatsJson(
                    JSON.toJSONString(
                            Map.of("users", count, "inactive", inactive, "missing", missing)));
            var pending = proposals.pending(sourceId, expectedVersion, proposal.getFingerprint());
            if (pending == null) proposals.insert(proposal);
            else proposal = pending;
            return Map.of(
                    "status",
                    "PENDING_REVIEW",
                    "users",
                    count,
                    "inactive",
                    inactive,
                    "version",
                    expectedVersion,
                    "proposalId",
                    proposal.getId());
        }
        if (preview)
            return Map.of(
                    "status",
                    "PREVIEW",
                    "users",
                    count,
                    "objects",
                    result.objects().size(),
                    "inactive",
                    inactive,
                    "version",
                    expectedVersion);
        if (!Integer.valueOf(1).equals(source.getEnabled())
                || !Objects.equals(config.getVersion(), config.getCheckedVersion()))
            throw DirectoryMappingService.invalid();
        Set<String> seen = new HashSet<>();
        for (var object : result.objects()) {
            object.setSourceId(sourceId);
            seen.add(object.getObjectType() + ":" + object.getExternalId());
            dao.upsertObject(object);
            dao.seen(sourceId, object.getObjectType(), object.getExternalId());
            if ("USER".equals(object.getObjectType())) {
                var fields = mapped.get(object.getExternalId());
                writeUser(
                        source, object, fields, Boolean.TRUE.equals(settings.get("authoritative")));
            }
        }
        // 只有完整成功快照连续两次缺失才脱管，不把缺失推断为权威停用。
        for (var prior : objects.listBySource(sourceId)) {
            if (seen.contains(prior.getObjectType() + ":" + prior.getExternalId())) continue;
            dao.missing(sourceId, prior.getObjectType(), prior.getExternalId());
            if (dao.misses(sourceId, prior.getObjectType(), prior.getExternalId()) >= 2) {
                prior.setActive(0);
                dao.upsertObject(prior);
                if ("USER".equals(prior.getObjectType())) {
                    dao.linkStatus(sourceId, prior.getExternalId(), "RELEASED");
                    var missingLink = dao.link(sourceId, prior.getExternalId());
                    if (missingLink != null) attributes.release(sourceId, missingLink.getUserId());
                }
            }
        }
        var previousRelations = relationDao.listBySource(sourceId);
        dao.clearRelations(sourceId);
        Set<String> mappedTargets = new HashSet<>();
        for (var rule : configurations.rules(config))
            mappedTargets.add(rule.get("target").toString());
        if (references != null) references.reset(sourceId);
        for (var previous : previousRelations) {
            var fields = mapped.get(previous.getOwnerExternalId());
            if (fields == null) continue;
            var target = dao.object(sourceId, "ORG", previous.getTargetExternalId());
            String field = target != null ? "departmentIds" : "groupIds";
            boolean nativeRelation =
                    Set.of("LDAP", "AD").contains(source.getSourceType())
                            && settings.get(target != null ? "organizationBaseDn" : "groupBaseDn")
                                    != null;
            if ("MANAGED_BY".equals(previous.getRelationType())) field = "managerId";
            if (mappedTargets.contains(field) && !fields.containsKey(field) && !nativeRelation)
                dao.relation(previous);
        }
        // 第一次缺失还不能撤销该人员的来源关系与授予。
        for (var relation : previousRelations) {
            if ("USER".equals(relation.getOwnerType())
                    && !currentUserIds.contains(relation.getOwnerExternalId())
                    && dao.misses(sourceId, "USER", relation.getOwnerExternalId()) < 2) {
                dao.relation(relation);
            }
        }
        for (var relation : result.relations()) {
            relation.setSourceId(sourceId);
            dao.relation(relation);
        }
        for (var entry : mapped.entrySet()) {
            var fields = entry.getValue();
            String user = entry.getKey();
            for (String target : List.of("departmentIds", "groupIds"))
                if (fields.get(target) instanceof Collection<?> ids)
                    for (Object id : ids) {
                        var relation =
                                LdapDirectoryPullService.relation(
                                        "USER",
                                        user,
                                        id.toString(),
                                        Objects.equals(fields.get("primaryDepartmentId"), id)
                                                ? 1
                                                : 0);
                        relation.setSourceId(sourceId);
                        dao.relation(relation);
                    }
        }
        for (var entry : mapped.entrySet()) {
            Object manager = entry.getValue().get("managerId");
            if (manager != null) {
                if (result.users().containsKey(manager.toString())) {
                    var edge =
                            LdapDirectoryPullService.relation(
                                    "USER", entry.getKey(), manager.toString(), 0);
                    edge.setSourceId(sourceId);
                    edge.setRelationType("MANAGED_BY");
                    dao.relation(edge);
                } else if (references != null)
                    references.unresolved(
                            sourceId,
                            entry.getKey(),
                            manager.toString(),
                            "MANAGED_BY",
                            expectedVersion);
            }
        }
        if (references != null)
            for (var object : result.objects()) {
                var raw =
                        NativeDirectoryPullService.map(
                                JSON.parseObject(object.getAttributesJson()));
                if (raw.get("_unresolvedMembers") instanceof Collection<?> unresolved)
                    for (Object dn : unresolved)
                        references.unresolved(
                                sourceId,
                                object.getExternalId(),
                                dn.toString().length() > 255
                                        ? DirectoryConfigurationService.digest(dn.toString())
                                        : dn.toString(),
                                "GROUP_MEMBER",
                                expectedVersion);
                if (raw.get("_unresolvedManagerDn") != null)
                    references.unresolved(
                            sourceId,
                            object.getExternalId(),
                            raw.get("_unresolvedManagerDn").toString().length() > 255
                                    ? DirectoryConfigurationService.digest(
                                            raw.get("_unresolvedManagerDn").toString())
                                    : raw.get("_unresolvedManagerDn").toString(),
                            "MANAGED_BY",
                            expectedVersion);
            }
        roleService.recompute(sourceId);
        dao.synced(sourceId);
        if (cursors != null && result.cursorJson() != null)
            cursors.save(
                    sourceId,
                    expectedVersion,
                    result.cursorJson(),
                    "FULL".equals(result.effectiveMode()));
        if (pages != null) pages.completeCurrent();
        return Map.of(
                "status",
                "SUCCEEDED",
                "users",
                count,
                "objects",
                result.objects().size(),
                "inactive",
                inactive,
                "version",
                expectedVersion);
    }

    @Transactional
    public Map<String, Object> approve(
            Long sourceId, String proposalId, DirectoryPullResult fresh, Long operator) {
        dao.lockSource(sourceId);
        var proposal = proposals.lock(sourceId, proposalId);
        if (proposal == null
                || !"PENDING_REVIEW".equals(proposal.getStatus())
                || !Objects.equals(
                        configurations.required(sourceId).getVersion(), proposal.getVersion())
                || !proposal.getFingerprint().equals(fingerprint(fresh))) {
            throw DirectoryMappingService.invalid();
        }
        var result = publishInternal(sourceId, proposal.getVersion(), fresh, false, true);
        proposal.setStatus("APPROVED");
        proposal.setReviewedBy(operator);
        if (proposals.finish(proposal) != 1) throw DirectoryMappingService.invalid();
        return result;
    }

    @Transactional
    public void reject(Long sourceId, String proposalId, Long operator) {
        dao.lockSource(sourceId);
        var proposal = proposals.lock(sourceId, proposalId);
        if (proposal == null || !"PENDING_REVIEW".equals(proposal.getStatus()))
            throw DirectoryMappingService.invalid();
        proposal.setStatus("REJECTED");
        proposal.setReviewedBy(operator);
        proposals.finish(proposal);
        dao.pauseSource(sourceId);
    }

    static String fingerprint(DirectoryPullResult result) {
        var stable = new LinkedHashMap<String, Object>();
        stable.put(
                "objects",
                result.objects().stream()
                        .sorted(
                                Comparator.comparing(
                                        o -> o.getObjectType() + ":" + o.getExternalId()))
                        .toList());
        stable.put("users", new TreeMap<>(result.users()));
        stable.put(
                "relations",
                result.relations().stream()
                        .sorted(
                                Comparator.comparing(
                                        r ->
                                                r.getOwnerExternalId()
                                                        + ":"
                                                        + r.getTargetExternalId()))
                        .toList());
        return DirectoryConfigurationService.digest(
                JSON.toJSONString(DirectoryCanonicalData.normalize(stable)));
    }

    void writeUser(
            DirectorySourceDO source,
            DirectoryObjectDO object,
            Map<String, Object> fields,
            boolean authoritative) {
        Long sourceId = source.getId();
        String externalId = object.getExternalId();
        var loginSubject = loginSubjects == null ? null : loginSubjects.prepare(source, object);
        DirectoryUserLinkDO link = dao.link(sourceId, externalId);
        boolean active = !Integer.valueOf(0).equals(object.getActive());
        if (link == null) {
            if (!active) return;
            var binding =
                    loginSubject == null
                            ? null
                            : identities.findBinding(
                                    loginSubject.getConnectionId(),
                                    loginSubject.getIssuer(),
                                    loginSubject.getSubject());
            Long resolvedUserId;
            if (binding != null) {
                resolvedUserId = binding.getUserId();
            } else {
                UserDO user = new UserDO();
                user.setUsername("dir_" + UUID.randomUUID().toString().replace("-", ""));
                String nickname = text(fields.get("nickname"));
                user.setNickname(
                        DirectoryAttributeService.fits("nickname", nickname) ? nickname : null);
                user.setStatus(0);
                user.setVerificationInvalidated(0);
                user.setIsAdmin(0);
                user.setIsDeleted(0);
                user.setWorkspaceCreationGranted(0);
                users.insert(user);
                var creation = new UserCreationEvidenceDO();
                creation.setUserId(user.getId());
                creation.setSourceId(sourceId);
                creation.setCreationOrigin("DIRECTORY_SYNC");
                creation.setEvidenceRef("directory:" + sourceId + ":" + object.getExternalId());
                evidence.insert(creation);
                resolvedUserId = user.getId();
            }
            link = new DirectoryUserLinkDO();
            link.setSourceId(sourceId);
            link.setExternalId(externalId);
            link.setUserId(resolvedUserId);
            dao.insertLink(link);
        }
        UserDO current = users.lockById(link.getUserId());
        if (current == null || Integer.valueOf(1).equals(current.getIsDeleted()))
            throw DirectoryMappingService.invalid();
        if (active) {
            dao.linkStatus(sourceId, externalId, "ACTIVE");
            if (authoritative) {
                dao.resume(sourceId, link.getUserId());
                roleService.recomputeForUser(sourceId, link.getUserId());
            }
            attributes.apply(sourceId, link.getUserId(), fields);
        } else {
            dao.linkStatus(sourceId, externalId, "RELEASED");
            attributes.release(sourceId, link.getUserId());
            if (authoritative && !Integer.valueOf(1).equals(current.getIsAdmin())) {
                dao.suspension(sourceId, link.getUserId(), 1);
                dao.revokePersonalTokens(link.getUserId());
                roleService.recomputeForUser(sourceId, link.getUserId());
            }
        }
    }

    @Transactional
    public void disableFromTrustedEvent(Long sourceId, String externalId) {
        var source = dao.lockSource(sourceId);
        if (source == null || !Integer.valueOf(1).equals(source.getEnabled()))
            throw DirectoryMappingService.invalid();
        var config = configurations.required(sourceId);
        var object = dao.object(sourceId, "USER", externalId);
        if (object == null) return;
        object.setActive(0);
        dao.upsertObject(object);
        writeUser(
                source,
                object,
                Map.of("externalId", externalId),
                Boolean.TRUE.equals(configurations.config(config).get("authoritative")));
        roleService.recompute(sourceId);
    }

    @Transactional
    public void link(Long sourceId, String externalId, Long userId) {
        dao.lockSource(sourceId);
        var object = dao.object(sourceId, "USER", externalId);
        var user = users.lockById(userId);
        if (object == null
                || user == null
                || Integer.valueOf(1).equals(user.getIsAdmin())
                || dao.link(sourceId, externalId) != null) throw DirectoryMappingService.invalid();
        var link = new DirectoryUserLinkDO();
        link.setSourceId(sourceId);
        link.setExternalId(externalId);
        link.setUserId(userId);
        dao.insertLink(link);
        if (loginSubjects != null) loginSubjects.prepare(dao.lockSource(sourceId), object);
    }

    static void validateTree(List<DirectoryObjectDO> objects) {
        Map<String, String> parents = new HashMap<>();
        Set<String> ids = new HashSet<>();
        for (var object : objects) {
            if (object.getExternalId() == null
                    || object.getExternalId().isBlank()
                    || !ids.add(object.getObjectType() + ":" + object.getExternalId()))
                throw DirectoryMappingService.invalid();
            if ("ORG".equals(object.getObjectType()))
                parents.put(object.getExternalId(), object.getParentExternalId());
        }
        for (var entry : parents.entrySet()) {
            Set<String> visited = new HashSet<>();
            String node = entry.getKey();
            while (node != null) {
                if (!visited.add(node) || !parents.containsKey(node))
                    throw DirectoryMappingService.invalid();
                node = parents.get(node);
            }
        }
    }

    private static String text(Object value) {
        return value == null ? null : value.toString();
    }
}
