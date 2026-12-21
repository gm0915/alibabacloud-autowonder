package com.aliyun.autowonder.auth.directory;

import com.aliyun.autowonder.json.JSON;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.regex.*;

@Service
public class ScimService {
    static final String CORE = "urn:ietf:params:scim:schemas:core:2.0:";
    static final String ENTERPRISE = "urn:ietf:params:scim:schemas:extension:enterprise:2.0:User";
    private static final Pattern FILTER =
            Pattern.compile(
                    "^(userName|externalId|displayName|id) eq \"([^\"]*)\"$",
                    Pattern.CASE_INSENSITIVE);
    private static final Pattern MEMBER_FILTER =
            Pattern.compile("^members\\[value eq \"([^\"]+)\"\\]$", Pattern.CASE_INSENSITIVE);

    @org.springframework.beans.factory.annotation.Autowired
    private DirectoryRoleService roleService;

    @org.springframework.beans.factory.annotation.Autowired private DirectoryScimNameDao names;
    private final DirectorySourceService sources;
    private final DirectoryWriteDao dao;
    private final DirectoryObjectDao objects;
    private final DirectoryRelationDao relations;
    private final DirectoryConfigurationService configs;
    private final DirectoryMappingService mappings;
    private final DirectoryPublishService publisher;

    public ScimService(
            DirectorySourceService sources,
            DirectoryWriteDao dao,
            DirectoryObjectDao objects,
            DirectoryRelationDao relations,
            DirectoryConfigurationService configs,
            DirectoryMappingService mappings,
            DirectoryPublishService publisher) {
        this.sources = sources;
        this.dao = dao;
        this.objects = objects;
        this.relations = relations;
        this.configs = configs;
        this.mappings = mappings;
        this.publisher = publisher;
    }

    public void authenticate(Long sourceId, String authorization) {
        DirectorySourceDO source;
        try {
            source = sources.findRequired(sourceId);
        } catch (RuntimeException e) {
            throw new ScimException(401, "invalidToken");
        }
        requireCredential(source, authorization);
    }

    private void requireCredential(DirectorySourceDO source, String authorization) {
        if (source == null
                || !"SCIM".equals(source.getSourceType())
                || authorization == null
                || !authorization.startsWith("Bearer ")
                || source.getCredentialHash() == null) throw new ScimException(401, "invalidToken");
        String hash = DirectoryConfigurationService.digest(authorization.substring(7));
        if (!MessageDigest.isEqual(
                hash.getBytes(StandardCharsets.US_ASCII),
                source.getCredentialHash().getBytes(StandardCharsets.US_ASCII)))
            throw new ScimException(401, "invalidToken");
    }

    public Map<String, Object> get(Long sourceId, String resource, String id) {
        DirectoryObjectDO object = dao.object(sourceId, kind(resource), id);
        if (object == null
                || Integer.valueOf(0).equals(object.getActive())
                        && Boolean.TRUE.equals(raw(object).get("_deleted")))
            throw new ScimException(404, "notFound");
        return representation(sourceId, resource, object);
    }

    public Map<String, Object> list(
            Long sourceId, String resource, String filter, int startIndex, int count) {
        if (startIndex < 1 || count < 0) throw new ScimException(400, "invalidValue");
        count = Math.min(count, 200);
        Matcher matcher = filter == null || filter.isBlank() ? null : FILTER.matcher(filter);
        if (matcher != null && !matcher.matches()) throw new ScimException(400, "invalidFilter");
        List<Map<String, Object>> rows = new ArrayList<>();
        for (var object : objects.listBySource(sourceId)) {
            if (!kind(resource).equals(object.getObjectType())
                    || Boolean.TRUE.equals(raw(object).get("_deleted"))) continue;
            Map<String, Object> row = representation(sourceId, resource, object);
            if (matcher != null) {
                String key = matcher.group(1);
                String actual = text(row.get(canonicalKey(key)));
                if (key.equalsIgnoreCase("userName")
                        ? actual == null || !matcher.group(2).equalsIgnoreCase(actual)
                        : !Objects.equals(matcher.group(2), actual)) continue;
            }
            rows.add(row);
        }
        rows.sort(Comparator.comparing(r -> r.get("id").toString()));
        int from = Math.min(startIndex - 1, rows.size()), to = Math.min(rows.size(), from + count);
        return Map.of(
                "schemas",
                List.of("urn:ietf:params:scim:api:messages:2.0:ListResponse"),
                "totalResults",
                rows.size(),
                "startIndex",
                startIndex,
                "itemsPerPage",
                to - from,
                "Resources",
                rows.subList(from, to));
    }

    @Transactional
    public Map<String, Object> create(
            Long sourceId, String resource, Map<String, Object> body, String authorization) {
        lockEnabled(sourceId, authorization);
        Map<String, Object> raw = copy(body);
        raw.remove("id");
        raw.remove("meta");
        rejectReadOnly(resource, raw);
        String id = UUID.randomUUID().toString();
        validate(sourceId, resource, id, raw);
        persist(sourceId, resource, id, raw);
        return get(sourceId, resource, id);
    }

    @Transactional
    public Map<String, Object> replace(
            Long sourceId,
            String resource,
            String id,
            Map<String, Object> body,
            String authorization) {
        lockEnabled(sourceId, authorization);
        get(sourceId, resource, id);
        Map<String, Object> raw = copy(body);
        raw.remove("id");
        raw.remove("meta");
        rejectReadOnly(resource, raw);
        var old = raw(dao.object(sourceId, kind(resource), id));
        for (String key : old.keySet())
            if (allowed(resource).contains(key) && !raw.containsKey(key)) raw.put(key, null);
        validate(sourceId, resource, id, raw);
        persist(sourceId, resource, id, raw);
        return get(sourceId, resource, id);
    }

    @Transactional
    public Map<String, Object> patch(
            Long sourceId,
            String resource,
            String id,
            Map<String, Object> body,
            String authorization) {
        lockEnabled(sourceId, authorization);
        get(sourceId, resource, id);
        Map<String, Object> raw = raw(dao.object(sourceId, kind(resource), id));
        if (!(body.get("Operations") instanceof Collection<?> operations)
                || operations.isEmpty()
                || operations.size() > 100) throw new ScimException(400, "invalidSyntax");
        for (Object entry : operations) {
            if (!(entry instanceof Map<?, ?> operation))
                throw new ScimException(400, "invalidSyntax");
            String op = text(operation.get("op")), path = text(operation.get("path"));
            Object value = operation.get("value");
            if (op == null
                    || !Set.of("add", "replace", "remove").contains(op.toLowerCase(Locale.ROOT)))
                throw new ScimException(400, "invalidSyntax");
            op = op.toLowerCase(Locale.ROOT);
            if (path == null || path.isBlank()) {
                if (op.equals("remove") || !(value instanceof Map<?, ?> fields))
                    throw new ScimException(400, "noTarget");
                for (var field : fields.entrySet())
                    applyPatch(resource, raw, op, field.getKey().toString(), field.getValue());
            } else applyPatch(resource, raw, op, path, value);
        }
        validate(sourceId, resource, id, raw);
        persist(sourceId, resource, id, raw);
        return get(sourceId, resource, id);
    }

    @SuppressWarnings("unchecked")
    static void applyPatch(
            String resource, Map<String, Object> raw, String op, String path, Object value) {
        if (Set.of("id", "meta", "schemas", "password", "groups").contains(path))
            throw new ScimException(400, "mutability");
        Matcher member = MEMBER_FILTER.matcher(path);
        if (resource.equals("Groups") && (path.equalsIgnoreCase("members") || member.matches())) {
            List<Object> members =
                    new ArrayList<>(raw.get("members") instanceof Collection<?> c ? c : List.of());
            if (op.equals("remove")) {
                if (member.matches())
                    members.removeIf(
                            m ->
                                    m instanceof Map<?, ?> map
                                            && Objects.equals(
                                                    member.group(1), text(map.get("value"))));
                else members.clear();
            } else {
                if (!(value instanceof Collection<?> c))
                    throw new ScimException(400, "invalidValue");
                if (op.equals("replace")) members.clear();
                for (Object m : c) if (!members.contains(m)) members.add(m);
            }
            raw.put("members", members);
            return;
        }
        Matcher selected =
                Pattern.compile(
                                "^(emails|phoneNumbers)\\[(type|value) eq"
                                        + " \"([^\"]+)\"\\](?:\\.(value|type|primary))?$",
                                Pattern.CASE_INSENSITIVE)
                        .matcher(path);
        if (selected.matches()) {
            String attribute = selected.group(1);
            List<Object> values =
                    new ArrayList<>(raw.get(attribute) instanceof Collection<?> c ? c : List.of());
            boolean matched = false;
            for (int i = values.size() - 1; i >= 0; i--) {
                if (!(values.get(i) instanceof Map<?, ?> item)
                        || !Objects.equals(text(item.get(selected.group(2))), selected.group(3)))
                    continue;
                matched = true;
                if (selected.group(4) == null) {
                    if (op.equals("remove")) values.remove(i);
                    else if (value instanceof Map<?, ?> replacement)
                        values.set(i, new LinkedHashMap<>(replacement));
                    else throw new ScimException(400, "invalidValue");
                } else {
                    Map<String, Object> replacement =
                            new LinkedHashMap<>((Map<String, Object>) item);
                    replacement.put(selected.group(4), op.equals("remove") ? null : value);
                    values.set(i, replacement);
                }
            }
            if (!matched && !op.equals("remove")) throw new ScimException(400, "noTarget");
            raw.put(attribute, values);
            return;
        }
        if (path.contains("[") || path.contains("]")) throw new ScimException(400, "invalidPath");
        String root = path, tail = null;
        int dot = path.indexOf('.');
        if (path.equals(ENTERPRISE) || path.equals(DirectoryLoginSubjectService.EXTENSION)) {
            root = path;
        } else if (path.startsWith(DirectoryLoginSubjectService.EXTENSION + ":")) {
            root = DirectoryLoginSubjectService.EXTENSION;
            tail = path.substring(root.length() + 1);
        } else if (path.startsWith(ENTERPRISE + ":")) {
            root = ENTERPRISE;
            tail = path.substring(root.length() + 1);
        } else if (dot >= 0) {
            root = path.substring(0, dot);
            tail = path.substring(dot + 1);
        }
        if (!allowed(resource).contains(root)) throw new ScimException(400, "invalidPath");
        if (tail == null) {
            if (op.equals("remove")) raw.put(root, null);
            else raw.put(root, value);
        } else {
            Map<String, Object> nested =
                    new LinkedHashMap<>(
                            raw.get(root) instanceof Map<?, ?> m
                                    ? (Map<String, Object>) m
                                    : Map.of());
            int split = tail.indexOf('.');
            if (split >= 0) {
                String first = tail.substring(0, split);
                Map<String, Object> leaf =
                        new LinkedHashMap<>(
                                nested.get(first) instanceof Map<?, ?> m
                                        ? (Map<String, Object>) m
                                        : Map.of());
                if (op.equals("remove")) leaf.put(tail.substring(split + 1), null);
                else leaf.put(tail.substring(split + 1), value);
                nested.put(first, leaf);
            } else if (op.equals("remove")) nested.put(tail, null);
            else nested.put(tail, value);
            raw.put(root, nested);
        }
    }

    @Transactional
    public void delete(Long sourceId, String resource, String id, String authorization) {
        lockEnabled(sourceId, authorization);
        get(sourceId, resource, id);
        Map<String, Object> raw = raw(dao.object(sourceId, kind(resource), id));
        raw.put("_deleted", true);
        raw.put("active", false);
        if (resource.equals("Groups")) raw.put("members", List.of());
        persist(sourceId, resource, id, raw);
        if (resource.equals("Users")) {
            dao.clearOwnerRelations(sourceId, "USER", id);
            for (var group : objects.listBySource(sourceId)) {
                if (!"GROUP".equals(group.getObjectType())) continue;
                var attributes = raw(group);
                if (!(attributes.get("members") instanceof Collection<?> members)) continue;
                List<Object> retained = new ArrayList<>();
                for (Object member : members)
                    if (!(member instanceof Map<?, ?> m)
                            || !Objects.equals(id, text(m.get("value")))) retained.add(member);
                attributes.put("members", retained);
                group.setAttributesJson(JSON.toJSONString(attributes));
                dao.upsertObject(group);
            }
        }
    }

    private void lockEnabled(Long id, String authorization) {
        DirectorySourceDO source = dao.lockSource(id);
        // 与签发/撤销共用来源行锁。只能使用当前读得到的摘要验证这一次请求的 Bearer，
        // 不能信任控制器在事务外检查过的凭据，否则排队请求会越过已提交的撤销。
        requireCredential(source, authorization);
        var config = configs.required(id);
        if (source == null
                || !Integer.valueOf(1).equals(source.getEnabled())
                || !Objects.equals(config.getVersion(), config.getCheckedVersion()))
            throw new ScimException(403, "sourcePaused");
    }

    private void validate(Long sourceId, String resource, String id, Map<String, Object> raw) {
        if (resource.equals("Users")) {
            var previous = dao.object(sourceId, "USER", id);
            if (previous != null) {
                String path = DirectoryLoginSubjectService.EXTENSION + ":stableSubject";
                Object old = mappings.readValue(raw(previous), path),
                        next = mappings.readValue(raw, path);
                if (old != null && !Objects.equals(old, next))
                    throw new ScimException(400, "mutability");
            }
        }
        String unique = resource.equals("Users") ? "userName" : "displayName";
        if (!(raw.get(unique) instanceof String name) || name.isBlank() || name.length() > 255)
            throw new ScimException(400, "invalidValue");
        if (resource.equals("Users")
                && raw.get("active") != null
                && !(raw.get("active") instanceof Boolean))
            throw new ScimException(400, "invalidValue");
        for (var other : objects.listBySource(sourceId))
            if (kind(resource).equals(other.getObjectType())
                    && !other.getExternalId().equals(id)
                    && !Boolean.TRUE.equals(raw(other).get("_deleted"))
                    && resource.equals("Users")
                    && Objects.toString(raw.get(unique), "")
                            .equalsIgnoreCase(Objects.toString(raw(other).get(unique), "")))
                throw new ScimException(409, "uniqueness");
        if (resource.equals("Groups") && raw.get("members") != null) {
            if (!(raw.get("members") instanceof Collection<?> members))
                throw new ScimException(400, "invalidValue");
            for (Object item : members) {
                if (!(item instanceof Map<?, ?> m) || m.get("value") == null)
                    throw new ScimException(400, "invalidValue");
                get(sourceId, "Users", m.get("value").toString());
            }
        }
    }

    private void persist(Long sourceId, String resource, String id, Map<String, Object> raw) {
        var run = new DirectoryRunDO();
        run.setSourceId(sourceId);
        run.setMode("PUSH");
        run.setStatus("RUNNING");
        run.setStartedAt(new Date());
        dao.insertRun(run);
        try {
            DirectoryAuditService.run(run.getId());
            persistResource(sourceId, resource, id, raw);
            run.setStatus("SUCCEEDED");
            run.setFinishedAt(new Date());
            run.setStatsJson(
                    JSON.toJSONString(
                            Map.of("objects", 1, "users", resource.equals("Users") ? 1 : 0)));
            dao.finishRun(run);
        } finally {
            DirectoryAuditService.run(null);
        }
    }

    private void persistResource(
            Long sourceId, String resource, String id, Map<String, Object> raw) {
        raw = DirectorySensitiveAttributes.cleanMap(raw);
        if (resource.equals("Users") && names != null) {
            names.clear(sourceId, id);
            if (!Boolean.TRUE.equals(raw.get("_deleted"))) {
                try {
                    names.reserve(
                            sourceId, raw.get("userName").toString().toLowerCase(Locale.ROOT), id);
                } catch (org.springframework.dao.DuplicateKeyException conflict) {
                    throw new ScimException(409, "uniqueness");
                }
            }
        }
        var object = new DirectoryObjectDO();
        object.setSourceId(sourceId);
        object.setObjectType(kind(resource));
        object.setExternalId(id);
        Object displayName = raw.get("displayName");
        if (displayName == null && raw.get("name") instanceof Map<?, ?> name)
            displayName = name.get("formatted");
        if (displayName == null) displayName = raw.get("userName");
        String display = text(displayName);
        object.setDisplayName(
                display != null && display.codePointCount(0, display.length()) <= 255
                        ? display
                        : null);
        object.setAttributesJson(JSON.toJSONString(raw));
        object.setActive(Boolean.FALSE.equals(raw.get("active")) ? 0 : 1);
        dao.upsertObject(object);
        if (resource.equals("Users")) {
            var input = new LinkedHashMap<>(raw);
            input.put("id", id);
            var row = configs.required(sourceId);
            var mapped = mappings.apply("SCIM", configs.rules(row), input);
            if (!id.equals(mapped.get("externalId"))) throw new ScimException(400, "invalidValue");
            if (mapped.containsKey("managerId")) {
                dao.clearManagerRelation(sourceId, id);
                Object manager = mapped.get("managerId");
                if (manager != null) {
                    try {
                        get(sourceId, "Users", manager.toString());
                    } catch (ScimException unresolved) {
                        throw new ScimException(400, "invalidValue");
                    }
                    var edge = LdapDirectoryPullService.relation("USER", id, manager.toString(), 0);
                    edge.setSourceId(sourceId);
                    edge.setRelationType("MANAGED_BY");
                    dao.relation(edge);
                }
            }
            try {
                publisher.writeUser(
                        sources.findRequired(sourceId),
                        object,
                        mapped,
                        Boolean.TRUE.equals(configs.config(row).get("authoritative")));
            } catch (com.aliyun.autowonder.common.error.BizException failure) {
                if (com.aliyun.autowonder.common.error.ErrorCode.FEDERATION_IDENTITY_CONFLICT
                        .getCode()
                        .equals(failure.getCode())) throw new ScimException(409, "uniqueness");
                throw failure;
            }

        } else {
            // SCIM组的成员边按本源组标识定点替换，不影响别组或其他来源。
            dao.clearGroupRelations(sourceId, id);
            if (raw.get("members") instanceof Collection<?> members)
                for (Object item : members) {
                    Map<?, ?> m = (Map<?, ?>) item;
                    var relation =
                            LdapDirectoryPullService.relation("USER", text(m.get("value")), id, 0);
                    relation.setSourceId(sourceId);
                    dao.relation(relation);
                }
        }
        roleService.recompute(sourceId);
        dao.synced(sourceId);
    }

    private Map<String, Object> representation(
            Long sourceId, String resource, DirectoryObjectDO object) {
        Map<String, Object> result = raw(object);
        result.remove("_deleted");
        List<String> declared = new ArrayList<>();
        declared.add(CORE + (resource.equals("Users") ? "User" : "Group"));
        if (result.containsKey(ENTERPRISE)) declared.add(ENTERPRISE);
        if (result.containsKey(DirectoryLoginSubjectService.EXTENSION))
            declared.add(DirectoryLoginSubjectService.EXTENSION);
        result.put("schemas", declared);
        result.put("id", object.getExternalId());
        result.put(
                "meta",
                Map.of(
                        "resourceType",
                        resource.equals("Users") ? "User" : "Group",
                        "location",
                        "/api/scim/v2/"
                                + sourceId
                                + "/"
                                + resource
                                + "/"
                                + object.getExternalId()));
        if (resource.equals("Users")) {
            List<Map<String, Object>> groups = new ArrayList<>();
            for (var edge : relations.listBySource(sourceId))
                if ("USER".equals(edge.getOwnerType())
                        && object.getExternalId().equals(edge.getOwnerExternalId())
                        && dao.object(sourceId, "GROUP", edge.getTargetExternalId()) != null)
                    groups.add(
                            Map.of(
                                    "value",
                                    edge.getTargetExternalId(),
                                    "$ref",
                                    "/api/scim/v2/"
                                            + sourceId
                                            + "/Groups/"
                                            + edge.getTargetExternalId(),
                                    "type",
                                    "direct"));
            result.put("groups", groups);
        }
        return result;
    }

    private void rejectReadOnly(String resource, Map<String, Object> raw) {
        if (raw.containsKey("password")
                || raw.containsKey("groups")
                || !allowed(resource).containsAll(raw.keySet()))
            throw new ScimException(400, "mutability");
    }

    private static Set<String> allowed(String resource) {
        return resource.equals("Users")
                ? Set.of(
                        "schemas",
                        "externalId",
                        "userName",
                        "name",
                        "displayName",
                        "nickName",
                        "title",
                        "userType",
                        "preferredLanguage",
                        "locale",
                        "timezone",
                        "active",
                        "emails",
                        "phoneNumbers",
                        "addresses",
                        "roles",
                        "photos",
                        ENTERPRISE,
                        DirectoryLoginSubjectService.EXTENSION)
                : Set.of("schemas", "externalId", "displayName", "members");
    }

    private static String canonicalKey(String key) {
        return switch (key.toLowerCase(Locale.ROOT)) {
            case "username" -> "userName";
            case "externalid" -> "externalId";
            case "displayname" -> "displayName";
            default -> "id";
        };
    }

    static String kind(String resource) {
        return switch (resource) {
            case "Users" -> "USER";
            case "Groups" -> "GROUP";
            default -> throw new ScimException(404, "notFound");
        };
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> raw(DirectoryObjectDO object) {
        return (Map<String, Object>) (Map<?, ?>) JSON.parseObject(object.getAttributesJson());
    }

    private static Map<String, Object> copy(Map<String, Object> value) {
        return new LinkedHashMap<>(value);
    }

    static String text(Object value) {
        return value == null ? null : value.toString();
    }
}
