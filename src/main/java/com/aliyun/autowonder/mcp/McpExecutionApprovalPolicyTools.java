package com.aliyun.autowonder.mcp;

import com.aliyun.autowonder.approval.ApprovalService;
import com.aliyun.autowonder.approval.ChiefReadinessService;
import com.aliyun.autowonder.common.error.BizException;
import com.aliyun.autowonder.common.error.ErrorCode;
import com.aliyun.autowonder.common.i18n.SystemMessages;
import com.fasterxml.jackson.annotation.JsonInclude;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** MCP transport shape only; policy semantics and reviewer eligibility stay in ApprovalService. */
final class McpExecutionApprovalPolicyTools {
    private static final Set<String> DRAFT_FIELDS = Set.of("workspaceId", "reason", "modules", "groups");
    private static final Set<String> MODULE_FIELDS = Set.of(
            "moduleKey", "name", "scopeText", "includeExamples", "excludeExamples");
    private static final Set<String> GROUP_FIELDS = Set.of(
            "groupKey", "ruleType", "threshold", "requiredUserId", "fallbackGroup", "protectedGroup", "memberIds");

    private McpExecutionApprovalPolicyTools() {}

    /** Preserve the explicit null even in the MCP JSON facade that normally omits null values. */
    @JsonInclude(JsonInclude.Include.ALWAYS)
    record PolicyResult(PolicyViewResult policy) {}

    /** The JSON facade and HTTP mapper use different Date defaults; the tool contract always uses ISO-8601. */
    @JsonInclude(JsonInclude.Include.ALWAYS)
    record PolicyViewResult(int version, String reason, String publishedAt, List<ModuleResult> modules,
            List<GroupResult> groups, ChiefResult chief) {}

    @JsonInclude(JsonInclude.Include.ALWAYS)
    record ModuleResult(String moduleKey, String name, String scopeText, String includeExamples, String excludeExamples) {}

    @JsonInclude(JsonInclude.Include.ALWAYS)
    record GroupResult(String groupKey, String ruleType, int threshold, Long requiredUserId,
            boolean fallbackGroup, boolean protectedGroup, List<Long> memberIds) {}

    @JsonInclude(JsonInclude.Include.ALWAYS)
    record ChiefResult(boolean ready, Long agentId, Long executorId, String reason, Long chiefAgentVersionId) {}

    static PolicyViewResult policyView(ApprovalService.PolicyView policy) {
        return policy == null ? null : new PolicyViewResult(policy.version(), policy.reason(),
                policy.publishedAt().toInstant().toString(), policy.modules().stream()
                        .map(module -> new ModuleResult(module.moduleKey(), module.name(), module.scopeText(),
                                module.includeExamples(), module.excludeExamples())).toList(),
                policy.groups().stream().map(group -> new GroupResult(group.groupKey(), group.ruleType(),
                        group.threshold(), group.requiredUserId(), group.fallbackGroup(), group.protectedGroup(),
                        group.memberIds())).toList(), chiefResult(policy.chief()));
    }

    private static ChiefResult chiefResult(ChiefReadinessService.Readiness chief) {
        return new ChiefResult(chief.ready(), chief.agentId(), chief.executorId(), chief.reason(), chief.chiefAgentVersionId());
    }

    static String message(String suffix) {
        String key = "mcp.execution_approval_policy." + suffix;
        return SystemMessages.render(key, new Object[0], key);
    }

    static void validateArguments(Map<String, Object> arguments, boolean readOnly) {
        rejectUnknownFields(arguments, readOnly ? Set.of("workspaceId") : DRAFT_FIELDS);
        positiveId(arguments.get("workspaceId"));
        if (!readOnly) {
            draft(arguments);
        }
    }

    static ApprovalService.PublishPolicyRequest draft(Map<String, Object> arguments) {
        rejectUnknownFields(arguments, DRAFT_FIELDS);
        List<ApprovalService.ModuleSpec> modules = new ArrayList<>();
        for (Object rawModule : array(arguments.get("modules"))) {
            Map<?, ?> module = object(rawModule, MODULE_FIELDS);
            modules.add(new ApprovalService.ModuleSpec(
                    string(module.get("moduleKey")), string(module.get("name")), string(module.get("scopeText")),
                    string(module.get("includeExamples")), string(module.get("excludeExamples"))));
        }
        List<ApprovalService.GroupSpec> groups = new ArrayList<>();
        for (Object rawGroup : array(arguments.get("groups"))) {
            Map<?, ?> group = object(rawGroup, GROUP_FIELDS);
            List<Long> members = new ArrayList<>();
            for (Object rawMember : array(group.get("memberIds"))) {
                members.add(positiveId(rawMember));
            }
            long threshold = integral(group.get("threshold"));
            if (threshold < Integer.MIN_VALUE || threshold > Integer.MAX_VALUE) {
                throw invalidArgument();
            }
            groups.add(new ApprovalService.GroupSpec(string(group.get("groupKey")), string(group.get("ruleType")),
                    (int) threshold, group.get("requiredUserId") == null ? null : positiveId(group.get("requiredUserId")),
                    bool(group.get("fallbackGroup")), bool(group.get("protectedGroup")), List.copyOf(members)));
        }
        return new ApprovalService.PublishPolicyRequest(string(arguments.get("reason")),
                List.copyOf(modules), List.copyOf(groups));
    }

    private static Map<?, ?> object(Object value, Set<String> allowedFields) {
        if (!(value instanceof Map<?, ?> object)) {
            throw invalidArgument();
        }
        rejectUnknownFields(object, allowedFields);
        return object;
    }

    private static void rejectUnknownFields(Map<?, ?> object, Set<String> allowedFields) {
        if (object == null || object.keySet().stream()
                .anyMatch(key -> !(key instanceof String) || !allowedFields.contains(key))) {
            throw invalidArgument();
        }
    }

    private static List<?> array(Object value) {
        if (!(value instanceof List<?> list)) {
            throw invalidArgument();
        }
        return list;
    }

    private static String string(Object value) {
        if (value == null || value instanceof String) {
            return (String) value;
        }
        throw invalidArgument();
    }

    private static boolean bool(Object value) {
        if (value instanceof Boolean bool) {
            return bool;
        }
        throw invalidArgument();
    }

    private static long positiveId(Object value) {
        long id = integral(value);
        if (id <= 0) {
            throw invalidArgument();
        }
        return id;
    }

    /** JSON floating-point values, numeric strings and booleans are never integer identifiers. */
    private static long integral(Object value) {
        if (value instanceof Byte || value instanceof Short || value instanceof Integer || value instanceof Long) {
            return ((Number) value).longValue();
        }
        if (value instanceof BigInteger integer) {
            try {
                return integer.longValueExact();
            } catch (ArithmeticException outOfRange) {
                throw invalidArgument();
            }
        }
        throw invalidArgument();
    }

    private static BizException invalidArgument() {
        return new BizException(ErrorCode.MCP_TOOL_ARGUMENT_INVALID);
    }

    static Map<String, Object> readInputSchema() {
        return objectSchema(List.of(), Map.of("workspaceId", idSchema("workspace_id", false)));
    }

    static Map<String, Object> draftInputSchema() {
        Map<String, Object> properties = new LinkedHashMap<>();
        properties.put("workspaceId", idSchema("workspace_id", false));
        properties.put("reason", nullable("string", "reason"));
        properties.put("modules", arraySchema(moduleSchema(), "modules"));
        properties.put("groups", arraySchema(groupSchema(), "groups"));
        return objectSchema(List.of("modules", "groups"), properties);
    }

    static Map<String, Object> policyOutputSchema(boolean nullable) {
        Map<String, Object> properties = new LinkedHashMap<>();
        properties.put("version", property("integer", "version"));
        properties.put("reason", property("string", "reason"));
        Map<String, Object> publishedAt = property("string", "published_at");
        publishedAt.put("format", "date-time");
        properties.put("publishedAt", publishedAt);
        properties.put("modules", arraySchema(moduleSchema(), "modules"));
        properties.put("groups", arraySchema(groupSchema(), "groups"));
        properties.put("chief", chiefSchema());
        Map<String, Object> schema = objectSchema(
                List.of("version", "reason", "publishedAt", "modules", "groups", "chief"), properties);
        if (nullable) {
            schema.put("type", List.of("object", "null"));
            schema.put("description", message("nullable_policy"));
        }
        return schema;
    }

    static Map<String, Object> policyReadOutputSchema() {
        return objectSchema(List.of("policy"), Map.of("policy", policyOutputSchema(true)));
    }

    static Map<String, Object> validationOutputSchema() {
        Map<String, Object> properties = new LinkedHashMap<>();
        properties.put("valid", property("boolean", "valid"));
        properties.put("errors", arraySchema(Map.of("type", "string"), "errors"));
        properties.put("uncoveredModules", arraySchema(Map.of("type", "string"), "uncovered_modules"));
        properties.put("orphanGroups", arraySchema(Map.of("type", "string"), "orphan_groups"));
        properties.put("invalidMemberIds", arraySchema(Map.of("type", "integer"), "invalid_member_ids"));
        return objectSchema(List.of("valid", "errors", "uncoveredModules", "orphanGroups", "invalidMemberIds"), properties);
    }

    private static Map<String, Object> moduleSchema() {
        Map<String, Object> properties = new LinkedHashMap<>();
        properties.put("moduleKey", property("string", "module_key"));
        properties.put("name", property("string", "module_name"));
        properties.put("scopeText", property("string", "scope_text"));
        properties.put("includeExamples", nullable("string", "include_examples"));
        properties.put("excludeExamples", nullable("string", "exclude_examples"));
        return objectSchema(List.of("moduleKey", "name", "scopeText"), properties);
    }

    private static Map<String, Object> groupSchema() {
        Map<String, Object> properties = new LinkedHashMap<>();
        properties.put("groupKey", property("string", "group_key"));
        Map<String, Object> ruleType = property("string", "rule_type");
        ruleType.put("enum", List.of("ANY", "N_OF_M", "ALL"));
        properties.put("ruleType", ruleType);
        Map<String, Object> threshold = property("integer", "threshold");
        threshold.put("minimum", Integer.MIN_VALUE);
        threshold.put("maximum", Integer.MAX_VALUE);
        properties.put("threshold", threshold);
        properties.put("requiredUserId", idSchema("required_user_id", true));
        properties.put("fallbackGroup", property("boolean", "fallback_group"));
        properties.put("protectedGroup", property("boolean", "protected_group"));
        properties.put("memberIds", arraySchema(
                Map.of("type", "integer", "minimum", 1, "maximum", Long.MAX_VALUE), "member_ids"));
        return objectSchema(List.of("groupKey", "ruleType", "threshold", "fallbackGroup", "protectedGroup", "memberIds"),
                properties);
    }

    private static Map<String, Object> chiefSchema() {
        Map<String, Object> properties = new LinkedHashMap<>();
        properties.put("ready", property("boolean", "chief_ready"));
        properties.put("agentId", nullable("integer", "chief_agent_id"));
        properties.put("executorId", nullable("integer", "chief_executor_id"));
        properties.put("reason", nullable("string", "chief_reason"));
        properties.put("chiefAgentVersionId", nullable("integer", "chief_version_id"));
        Map<String, Object> schema = objectSchema(List.of("ready"), properties);
        schema.put("description", message("chief"));
        return schema;
    }

    private static Map<String, Object> objectSchema(List<String> required, Map<String, Object> properties) {
        Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("type", "object");
        schema.put("properties", properties);
        schema.put("additionalProperties", false);
        if (!required.isEmpty()) {
            schema.put("required", required);
        }
        return schema;
    }

    private static Map<String, Object> property(String type, String description) {
        Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("type", type);
        schema.put("description", message(description));
        return schema;
    }

    private static Map<String, Object> nullable(String type, String description) {
        Map<String, Object> schema = property(type, description);
        schema.put("type", List.of(type, "null"));
        return schema;
    }

    private static Map<String, Object> idSchema(String description, boolean nullable) {
        Map<String, Object> schema = nullable ? nullable("integer", description) : property("integer", description);
        schema.put("minimum", 1);
        schema.put("maximum", Long.MAX_VALUE);
        return schema;
    }

    private static Map<String, Object> arraySchema(Map<String, Object> items, String description) {
        Map<String, Object> schema = property("array", description);
        schema.put("items", items);
        return schema;
    }
}
