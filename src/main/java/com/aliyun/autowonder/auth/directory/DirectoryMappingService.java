package com.aliyun.autowonder.auth.directory;

import com.aliyun.autowonder.common.error.BizException;
import com.aliyun.autowonder.common.error.ErrorCode;

import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.*;

/** 有限目标及转换；缺权限/未读取与显式空值保持独立。 */
@Service
public class DirectoryMappingService {
    private static final Object MISSING = new Object();
    private static final Set<String> TARGETS =
            Set.of(
                    "externalId",
                    "nickname",
                    "email",
                    "phone",
                    "departmentIds",
                    "primaryDepartmentId",
                    "groupIds",
                    "managerId");
    private static final Set<String> PROFILE = Set.of("nickname", "email", "phone");
    private static final Pattern SELECTOR =
            Pattern.compile("^([^\\[]+)\\[(?:([\\w]+) eq \"([^\"]*)\"|(primary))\\]$");

    public List<String> targets(String type) {
        return TARGETS.stream()
                .filter(t -> !"SCIM".equals(type) || !t.equals("groupIds"))
                .sorted()
                .toList();
    }

    public void validate(String type, List<Map<String, Object>> rules) {
        if (rules == null || rules.size() > TARGETS.size()) throw invalid();
        Set<String> seen = new HashSet<>();
        for (var rule : rules) {
            String target = text(rule.get("target"));
            if (!targets(type).contains(target) || !seen.add(target)) throw invalid();
            String path = text(rule.get("sourcePath"));
            if (path == null
                    || path.isBlank()
                    || path.length() > 512
                    || DirectorySensitiveAttributes.sensitivePath(path)) throw invalid();
            if (rule.containsKey("defaultValue") && !PROFILE.contains(target)) throw invalid();
            String transform = text(rule.getOrDefault("transform", "NONE"));
            String empty =
                    text(
                            rule.getOrDefault(
                                    "emptyPolicy",
                                    target.equals("externalId") ? "REJECT" : "KEEP"));
            if (target.equals("externalId")
                    && (!"NONE".equals(transform) || !Set.of("REJECT", "REQUIRED").contains(empty)))
                throw invalid();
            if (!PROFILE.contains(target) && !"NONE".equals(transform)) throw invalid();
            if (!Set.of("NONE", "TRIM", "LOWERCASE", "UPPERCASE", "DICTIONARY")
                    .contains(text(rule.getOrDefault("transform", "NONE")))) throw invalid();
            if (!Set.of("KEEP", "CLEAR", "DEFAULT", "REQUIRED", "REJECT")
                    .contains(
                            text(
                                    rule.getOrDefault(
                                            "emptyPolicy",
                                            target.equals("externalId") ? "REJECT" : "KEEP"))))
                throw invalid();
        }
        if (!seen.contains("externalId")) throw invalid();
    }

    public List<Map<String, Object>> normalizeRules(List<Map<String, Object>> rules) {
        if (rules == null) throw invalid();
        List<Map<String, Object>> migrated = new java.util.ArrayList<>();
        for (var rule : rules) {
            var copy = new LinkedHashMap<>(rule);
            if ("displayName".equals(copy.get("target"))) copy.put("target", "nickname");
            migrated.add(copy);
        }
        return migrated;
    }

    public Map<String, Object> apply(
            String type, List<Map<String, Object>> rules, Map<String, Object> input) {
        validate(type, rules);
        if (Set.of("LDAP", "AD").contains(type)) {
            Map<String, Object> ldap = new java.util.TreeMap<>(String.CASE_INSENSITIVE_ORDER);
            ldap.putAll(input);
            input = ldap;
        }
        Map<String, Object> output = new LinkedHashMap<>();
        for (var rule : rules) {
            String target = text(rule.get("target"));
            var values = read(input, text(rule.get("sourcePath")));
            // 不存在的来源路径不能被 CLEAR 或默认值当作上游显式删除。
            if (values == MISSING) continue;
            Object value = values;
            boolean multi = Set.of("departmentIds", "groupIds").contains(target);
            if (!multi && value instanceof Collection<?> list) {
                if (list.size() > 1) throw invalid();
                value = list.isEmpty() ? null : list.iterator().next();
            }
            if (value == null
                    || "".equals(value)
                    || value instanceof Collection<?> c && c.isEmpty()) {
                String policy =
                        text(
                                rule.getOrDefault(
                                        "emptyPolicy",
                                        target.equals("externalId") ? "REJECT" : "KEEP"));
                if ("KEEP".equals(policy)) continue;
                if (("REQUIRED".equals(policy) || "REJECT".equals(policy))
                        || target.equals("externalId")) throw invalid();
                value = "DEFAULT".equals(policy) ? rule.get("defaultValue") : null;
            }
            if (multi) {
                if (value == null) {
                    output.put(target, List.of());
                    continue;
                }
                if (!(value instanceof Collection<?>)) throw invalid();
                List<String> ids = new ArrayList<>();
                for (Object item : (Collection<?>) value) {
                    if (!(item instanceof String || item instanceof Number)) throw invalid();
                    ids.add(item.toString());
                }
                output.put(target, ids.stream().distinct().toList());
            } else {
                if (value != null && !(value instanceof String || value instanceof Number))
                    throw invalid();
                String transformed = text(value);
                if (transformed != null) {
                    transformed =
                            switch (text(rule.getOrDefault("transform", "NONE"))) {
                                case "TRIM" -> transformed.trim();
                                case "LOWERCASE" -> transformed.toLowerCase(Locale.ROOT);
                                case "UPPERCASE" -> transformed.toUpperCase(Locale.ROOT);
                                case "DICTIONARY" ->
                                        rule.get("dictionary") instanceof Map<?, ?> dictionary
                                                ? text(dictionary.get(transformed))
                                                : null;
                                default -> transformed;
                            };
                }
                output.put(target, transformed);
            }
        }
        Object id = output.get("externalId");
        if (!(id instanceof String str) || str.isBlank() || str.length() > 255) throw invalid();
        return output;
    }

    Object readValue(Object object, String path) {
        Object value = read(object, path);
        return value == MISSING ? null : value;
    }

    /** 路径支持数组投影、[type eq "work"]/[primary]和 SCIM 扩展 URN 精确键。 */
    Object read(Object object, String path) {
        if (object instanceof Map<?, ?> map && map.containsKey(path)) return map.get(path);
        if (path == null || path.isBlank()) return object;
        int split = -1, depth = 0;
        for (int i = 0; i < path.length(); i++) {
            char c = path.charAt(i);
            if (c == '[') depth++;
            if (c == ']') depth--;
            if (c == '.' && depth == 0) {
                split = i;
                break;
            }
        }
        String head = split < 0 ? path : path.substring(0, split),
                tail = split < 0 ? null : path.substring(split + 1);
        if (object instanceof Collection<?> items) {
            List<Object> out = new ArrayList<>();
            boolean found = false;
            for (Object item : items) {
                Object value = read(item, path);
                if (value != MISSING) {
                    found = true;
                    if (value instanceof Collection<?> c) out.addAll(c);
                    else out.add(value);
                }
            }
            return found ? out : MISSING;
        }
        if (object == null) return null;
        if (!(object instanceof Map<?, ?> map)) return MISSING;
        Matcher selector = SELECTOR.matcher(head);
        Object value;
        if (selector.matches()) {
            if (!map.containsKey(selector.group(1))) return MISSING;
            Object collection = map.get(selector.group(1));
            if (collection == null) return null;
            if (!(collection instanceof Collection<?> items)) return MISSING;
            List<Object> selected = new ArrayList<>();
            for (Object item : items)
                if (item instanceof Map<?, ?> m
                        && (selector.group(4) != null
                                ? Boolean.TRUE.equals(m.get("primary"))
                                : Objects.equals(
                                        text(m.get(selector.group(2))), selector.group(3))))
                    selected.add(item);
            value = selected;
        } else {
            if (!map.containsKey(head)) {
                // 扩展 URN 以整个命名空间为键，URN 中的点不是分隔符。
                for (var entry : map.entrySet())
                    if (path.startsWith(entry.getKey() + ".")
                            || path.startsWith(entry.getKey() + ":"))
                        return read(
                                entry.getValue(),
                                path.substring(entry.getKey().toString().length() + 1));
                return MISSING;
            }
            value = map.get(head);
        }
        return tail == null ? value : read(value, tail);
    }

    static BizException invalid() {
        return new BizException(ErrorCode.FEDERATION_CONFIG_INVALID);
    }

    static String text(Object value) {
        return value == null ? null : value.toString();
    }
}
