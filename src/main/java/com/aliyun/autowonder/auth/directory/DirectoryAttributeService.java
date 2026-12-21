package com.aliyun.autowonder.auth.directory;

import com.aliyun.autowonder.user.UserDao;
import com.aliyun.autowonder.user.origin.UserCreationEvidenceDao;

import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Map;
import java.util.Objects;

/** 字段贡献与资料投影分离；缺失保留、显式清除只撤本源，人工值拥有最终保护。 */
@Service
public class DirectoryAttributeService {
    private static final List<String> TARGETS = List.of("nickname", "email", "phone");
    @org.springframework.beans.factory.annotation.Autowired private DirectoryAuditService audits;

    @org.springframework.beans.factory.annotation.Autowired
    private DirectoryReferenceDao references;

    private final DirectoryAttributeDao dao;
    private final DirectoryConfigurationService configs;
    private final DirectoryWriteDao writes;
    private final UserDao users;
    private final UserCreationEvidenceDao evidence;

    public DirectoryAttributeService(
            DirectoryAttributeDao dao,
            DirectoryConfigurationService configs,
            DirectoryWriteDao writes,
            UserDao users,
            UserCreationEvidenceDao evidence) {
        this.dao = dao;
        this.configs = configs;
        this.writes = writes;
        this.users = users;
        this.evidence = evidence;
    }

    public void apply(Long sourceId, Long userId, Map<String, Object> fields) {
        Object configured =
                configs.config(configs.required(sourceId)).getOrDefault("attributePriority", 0);
        if (!(configured instanceof Number number)
                || number.intValue() < -10000
                || number.intValue() > 10000) throw DirectoryMappingService.invalid();
        for (String target : TARGETS) {
            if (!fields.containsKey(target)) continue;
            Object value = fields.get(target);
            if (value != null && !fits(target, value.toString())) {
                dao.conflict(sourceId, userId, target, "VALUE_TOO_LONG");
                if (audits != null)
                    audits.write(
                            sourceId,
                            userId,
                            configs.required(sourceId).getVersion(),
                            "ATTRIBUTE_SKIPPED",
                            target,
                            null,
                            null,
                            "VALUE_TOO_LONG");
                continue;
            }
            if (value == null) dao.remove(sourceId, userId, target);
            else {
                var contribution = new DirectoryAttributeValueDO();
                contribution.setSourceId(sourceId);
                contribution.setUserId(userId);
                contribution.setTarget(target);
                contribution.setValue(value.toString());
                contribution.setPriority(number.intValue());
                dao.contribute(contribution);
            }
            select(sourceId, userId, target);
        }
    }

    public void release(Long sourceId, Long userId) {
        for (String target : TARGETS) {
            dao.remove(sourceId, userId, target);
            select(sourceId, userId, target);
        }
    }

    private void select(Long sourceId, Long userId, String target) {
        var user = users.lockById(userId);
        if (user == null) return;
        var current = dao.projection(userId, target);
        String actual =
                switch (target) {
                    case "nickname" -> user.getNickname();
                    case "email" -> user.getEnterpriseEmail();
                    default -> user.getPhone();
                };
        if (current != null && !Objects.equals(current.getValue(), actual)) {
            dao.conflict(sourceId, userId, target, "MANUAL_OWNERSHIP");
            if (audits != null)
                audits.write(
                        sourceId,
                        userId,
                        configs.required(sourceId).getVersion(),
                        "ATTRIBUTE_SKIPPED",
                        target,
                        null,
                        null,
                        "MANUAL_OWNERSHIP");
            return;
        }
        var origin = evidence.findByUserId(userId);
        if (current == null
                && !"email".equals(target)
                && (origin == null || !"DIRECTORY_SYNC".equals(origin.getCreationOrigin()))) {
            dao.conflict(sourceId, userId, target, "MANUAL_OWNERSHIP");
            if (audits != null)
                audits.write(
                        sourceId,
                        userId,
                        configs.required(sourceId).getVersion(),
                        "ATTRIBUTE_SKIPPED",
                        target,
                        null,
                        null,
                        "MANUAL_OWNERSHIP");
            return;
        }
        List<DirectoryAttributeValueDO> values = dao.values(userId, target);
        DirectoryAttributeValueDO selected = values.isEmpty() ? null : values.getFirst();
        if (selected != null)
            for (var candidate : values) {
                if (!Objects.equals(selected.getPriority(), candidate.getPriority())) break;
                if (!Objects.equals(selected.getValue(), candidate.getValue())) {
                    dao.conflict(sourceId, userId, target, "EQUAL_PRIORITY");
                    if (audits != null)
                        audits.write(
                                sourceId,
                                userId,
                                configs.required(sourceId).getVersion(),
                                "ATTRIBUTE_CONFLICT",
                                target,
                                null,
                                null,
                                "EQUAL_PRIORITY");
                    return;
                }
            }
        String next = selected == null ? null : selected.getValue();
        if (audits != null)
            audits.write(
                    sourceId,
                    userId,
                    configs.required(sourceId).getVersion(),
                    "ATTRIBUTE_PROJECTED",
                    target,
                    actual,
                    next,
                    "APPLIED");
        if (selected == null && current == null) return;
        switch (target) {
            case "nickname" -> users.updateNickname(userId, next);
            case "email" -> users.updateEnterpriseEmail(userId, next);
            case "phone" -> writes.phone(userId, next);
            default -> throw DirectoryMappingService.invalid();
        }
        if (selected == null) dao.clearProjection(userId, target);
        else dao.project(selected);
        dao.resolve(sourceId, userId, target);
    }

    static boolean fits(String target, String value) {
        if (value == null) return true;
        int limit =
                switch (target) {
                    case "nickname" -> 64;
                    case "phone" -> 32;
                    case "email" -> 128;
                    default -> 0;
                };
        return limit > 0 && value.codePointCount(0, value.length()) <= limit;
    }

    public List<Map<String, Object>> conflicts(Long sourceId) {
        var result = new java.util.ArrayList<>(dao.conflicts(sourceId));
        if (references != null) result.addAll(references.list(sourceId));
        return result;
    }
}
