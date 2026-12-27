package com.aliyun.autowonder.auth.directory;

import com.aliyun.autowonder.json.JSON;

import org.springframework.stereotype.Service;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** 三家企业通讯录全量：固定原生 API，按部门遍历并完整消费人员分页。 */
@Service
public class NativeDirectoryPullService {
    private record Token(String value, long expiresAt) {}

    private final java.util.concurrent.ConcurrentHashMap<String, Token> tokens =
            new java.util.concurrent.ConcurrentHashMap<>();
    private final DirectoryHttpClient http;

    public NativeDirectoryPullService(DirectoryHttpClient http) {
        this.http = http;
    }

    public DirectoryPullResult pull(
            DirectorySourceDO source, Map<String, Object> config, String secret) {
        try {
            return pullOnce(source, config, secret);
        } catch (DirectoryUpstreamException exception) {
            if (!"TOKEN_EXPIRED".equals(exception.category())) throw exception;
            tokens.remove(tokenKey(source, config, secret));
            try {
                return pullOnce(source, config, secret);
            } catch (DirectoryUpstreamException retry) {
                if ("TOKEN_EXPIRED".equals(retry.category()))
                    throw new DirectoryUpstreamException("CREDENTIAL_REJECTED");
                throw retry;
            }
        }
    }

    private DirectoryPullResult pullOnce(
            DirectorySourceDO source, Map<String, Object> config, String secret) {
        return switch (source.getSourceType()) {
            case "DINGTALK" -> ding(source, config, secret);
            case "FEISHU" -> feishu(source, config, secret);
            case "WECOM" -> wecom(source, config, secret);
            default -> throw DirectoryMappingService.invalid();
        };
    }

    private String tokenKey(DirectorySourceDO source, Map<String, Object> config, String secret) {
        return source.getId()
                + ":"
                + source.getSourceType()
                + ":"
                + source.getTenantScope()
                + ":"
                + DirectoryConfigurationService.digest(
                        config.getOrDefault("appId", "") + ":" + secret);
    }

    private String token(
            DirectorySourceDO source,
            Map<String, Object> config,
            String secret,
            java.util.function.Supplier<Map<String, Object>> fetch,
            String field) {
        var result =
                tokens.compute(
                        tokenKey(source, config, secret),
                        (key, existing) -> {
                            if (existing != null
                                    && existing.expiresAt() > System.currentTimeMillis())
                                return existing;
                            var response = fetch.get();
                            Object raw =
                                    response.getOrDefault(
                                            "expires_in", response.getOrDefault("expire", 60));
                            long seconds = raw instanceof Number n ? n.longValue() : 60;
                            seconds = Math.max(1, Math.min(86400, seconds));
                            return new Token(
                                    required(response, field),
                                    System.currentTimeMillis()
                                            + Math.max(1, seconds - Math.min(120, seconds / 10))
                                                    * 1000L);
                        });
        return result.value();
    }

    private DirectoryPullResult ding(
            DirectorySourceDO source, Map<String, Object> c, String secret) {
        String access =
                token(
                        source,
                        c,
                        secret,
                        () ->
                                checked(
                                        http.request(
                                                "GET",
                                                "https://oapi.dingtalk.com/gettoken?appkey="
                                                        + enc(required(c, "appId"))
                                                        + "&appsecret="
                                                        + enc(secret),
                                                null,
                                                Map.of()),
                                        "errcode"),
                        "access_token");
        DirectoryPullResult out = new DirectoryPullResult();
        ArrayDeque<String> pending = new ArrayDeque<>();
        pending.add(text(c.getOrDefault("rootDepartmentId", "1")));
        Set<String> seen = new HashSet<>();
        while (!pending.isEmpty()) {
            String id = pending.removeFirst();
            if (!seen.add(id)) continue;
            limit(out, seen);
            var info =
                    checked(
                            http.request(
                                    "POST",
                                    dingUrl("department/get", access),
                                    Map.of("dept_id", Long.parseLong(id)),
                                    Map.of()),
                            "errcode");
            var department = map(info.get("result"));
            org(
                    out,
                    id,
                    text(department.get("name")),
                    rootParent(department.get("parent_id"), id),
                    department);
            var children =
                    checked(
                            http.request(
                                    "POST",
                                    dingUrl("department/listsub", access),
                                    Map.of("dept_id", Long.parseLong(id)),
                                    Map.of()),
                            "errcode");
            for (var child : items(children.get("result"))) pending.add(required(child, "dept_id"));
            long cursor = 0;
            Set<Long> cursors = new HashSet<>();
            while (true) {
                if (!cursors.add(cursor)) throw DirectoryMappingService.invalid();
                var response =
                        checked(
                                http.request(
                                        "POST",
                                        "https://oapi.dingtalk.com/topapi/v2/user/list?access_token="
                                                + enc(access),
                                        Map.of(
                                                "dept_id",
                                                Long.parseLong(id),
                                                "cursor",
                                                cursor,
                                                "size",
                                                100),
                                        Map.of()),
                                "errcode");
                var result = map(response.get("result"));
                for (var user : items(result.get("list")))
                    user(out, required(user, "userid"), user, 1);
                if (!Boolean.TRUE.equals(result.get("has_more"))) break;
                Object next = result.get("next_cursor");
                if (!(next instanceof Number)) throw DirectoryMappingService.invalid();
                cursor = ((Number) next).longValue();
            }
        }
        return out;
    }

    private String dingUrl(String endpoint, String token) {
        return "https://oapi.dingtalk.com/topapi/v2/" + endpoint + "?access_token=" + enc(token);
    }

    private DirectoryPullResult feishu(
            DirectorySourceDO source, Map<String, Object> c, String secret) {
        String token =
                token(
                        source,
                        c,
                        secret,
                        () ->
                                checked(
                                        http.request(
                                                "POST",
                                                "https://open.feishu.cn/open-apis/auth/v3/tenant_access_token/internal",
                                                Map.of(
                                                        "app_id",
                                                        required(c, "appId"),
                                                        "app_secret",
                                                        secret),
                                                Map.of()),
                                        "code"),
                        "tenant_access_token");
        Map<String, String> headers = Map.of("Authorization", "Bearer " + token);
        String uid = text(c.getOrDefault("userIdType", "user_id")),
                did = text(c.getOrDefault("departmentIdType", "department_id"));
        // 默认且唯一受支持的是企业稳定 user_id，拒绝应用作用域 open_id 冒充员工 ID。
        if (!"user_id".equals(uid) || !"department_id".equals(did))
            throw DirectoryMappingService.invalid();
        DirectoryPullResult out = new DirectoryPullResult();
        ArrayDeque<String> pending = new ArrayDeque<>();
        pending.add(text(c.getOrDefault("rootDepartmentId", "0")));
        Set<String> seen = new HashSet<>();
        while (!pending.isEmpty()) {
            String id = pending.removeFirst();
            if (!seen.add(id)) continue;
            limit(out, seen);
            var detail =
                    map(
                            checked(
                                            http.request(
                                                    "GET",
                                                    "https://open.feishu.cn/open-apis/contact/v3/departments/"
                                                            + enc(id)
                                                            + "?department_id_type=department_id",
                                                    null,
                                                    headers),
                                            "code")
                                    .get("data"));
            var d = map(detail.get("department"));
            org(
                    out,
                    id,
                    text(d.get("name")),
                    id.equals("0") ? null : text(d.get("parent_department_id")),
                    d);
            for (var child :
                    feishuPages(
                            "https://open.feishu.cn/open-apis/contact/v3/departments/"
                                    + enc(id)
                                    + "/children?department_id_type=department_id&page_size=50&fetch_child=false",
                            headers)) pending.add(required(child, "department_id"));
            for (var user :
                    feishuPages(
                            "https://open.feishu.cn/open-apis/contact/v3/users/find_by_department?department_id="
                                    + enc(id)
                                    + "&department_id_type=department_id&user_id_type=user_id&page_size=50",
                            headers)) {
                Map<String, Object> status = map(user.get("status"));
                user(
                        out,
                        required(user, "user_id"),
                        user,
                        Boolean.TRUE.equals(status.get("is_resigned"))
                                        || Boolean.TRUE.equals(status.get("is_frozen"))
                                ? 0
                                : 1);
            }
        }
        return out;
    }

    private List<Map<String, Object>> feishuPages(String base, Map<String, String> headers) {
        List<Map<String, Object>> out = new ArrayList<>();
        String cursor = "";
        Set<String> seen = new HashSet<>();
        while (true) {
            if (!seen.add(cursor) || seen.size() > 10000) throw DirectoryMappingService.invalid();
            var data =
                    map(
                            checked(
                                            http.request(
                                                    "GET",
                                                    base + "&page_token=" + enc(cursor),
                                                    null,
                                                    headers),
                                            "code")
                                    .get("data"));
            out.addAll(items(data.get("items")));
            if (!Boolean.TRUE.equals(data.get("has_more"))) return out;
            cursor = required(data, "page_token");
        }
    }

    private DirectoryPullResult wecom(
            DirectorySourceDO source, Map<String, Object> c, String secret) {
        String access =
                token(
                        source,
                        c,
                        secret,
                        () ->
                                checked(
                                        http.request(
                                                "GET",
                                                "https://qyapi.weixin.qq.com/cgi-bin/gettoken?corpid="
                                                        + enc(source.getTenantScope())
                                                        + "&corpsecret="
                                                        + enc(secret),
                                                null,
                                                Map.of()),
                                        "errcode"),
                        "access_token");
        DirectoryPullResult out = new DirectoryPullResult();
        String root = text(c.getOrDefault("rootDepartmentId", "1"));
        var departments =
                checked(
                        http.request(
                                "GET",
                                "https://qyapi.weixin.qq.com/cgi-bin/department/list?access_token="
                                        + enc(access)
                                        + "&id="
                                        + enc(root),
                                null,
                                Map.of()),
                        "errcode");
        for (var department : items(departments.get("department"))) {
            String id = required(department, "id");
            org(
                    out,
                    id,
                    text(department.get("name")),
                    rootParent(department.get("parentid"), id),
                    department);
            limit(out, Set.of());
            var users =
                    checked(
                            http.request(
                                    "GET",
                                    "https://qyapi.weixin.qq.com/cgi-bin/user/list?access_token="
                                            + enc(access)
                                            + "&department_id="
                                            + enc(id)
                                            + "&fetch_child=0",
                                    null,
                                    Map.of()),
                            "errcode");
            for (var user : items(users.get("userlist")))
                user(
                        out,
                        required(user, "userid"),
                        user,
                        Set.of("2", "5").contains(text(user.get("status"))) ? 0 : 1);
        }
        return out;
    }

    private void org(
            DirectoryPullResult out,
            String id,
            String name,
            String parent,
            Map<String, Object> attrs) {
        attrs = DirectorySensitiveAttributes.cleanMap(attrs);
        DirectoryObjectDO d = new DirectoryObjectDO();
        d.setObjectType("ORG");
        d.setExternalId(id);
        d.setDisplayName(name);
        d.setParentExternalId(parent);
        d.setActive(1);
        d.setAttributesJson(JSON.toJSONString(attrs));
        out.objects().add(d);
    }

    private void user(DirectoryPullResult out, String id, Map<String, Object> attrs, int active) {
        attrs = DirectorySensitiveAttributes.cleanMap(attrs);
        if (out.users().putIfAbsent(id, attrs) != null) return;
        DirectoryObjectDO d = new DirectoryObjectDO();
        d.setObjectType("USER");
        d.setExternalId(id);
        d.setDisplayName(text(attrs.get("name")));
        d.setActive(active);
        d.setAttributesJson(JSON.toJSONString(attrs));
        out.objects().add(d);
        limit(out, Set.of());
    }

    private void limit(DirectoryPullResult out, Set<String> departments) {
        if (out.objects().size() > 200000 || departments.size() > 20000)
            throw DirectoryMappingService.invalid();
    }

    static String rootParent(Object parent, String id) {
        String value = text(parent);
        return value == null || value.equals(id) || value.equals("0") ? null : value;
    }

    static Map<String, Object> checked(Map<String, Object> response, String key) {
        String code = text(response.get(key));
        if (code == null) throw DirectoryMappingService.invalid();
        if (Set.of("40014", "42001", "99991663", "99991664", "99991665").contains(code))
            throw new DirectoryUpstreamException("TOKEN_EXPIRED");
        if (Set.of("40001", "40013", "10003", "99991662").contains(code))
            throw new DirectoryUpstreamException("CREDENTIAL_REJECTED");
        if (Set.of("48002", "60011", "99991672").contains(code))
            throw new DirectoryUpstreamException("PERMISSION_DENIED");
        if (!"0".equals(code)) throw DirectoryMappingService.invalid();
        return response;
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> map(Object value) {
        return value instanceof Map<?, ?> m ? (Map<String, Object>) m : Map.of();
    }

    static List<Map<String, Object>> items(Object value) {
        if (!(value instanceof Collection<?> list)) throw DirectoryMappingService.invalid();
        List<Map<String, Object>> result = new ArrayList<>();
        for (Object item : list) {
            if (!(item instanceof Map<?, ?>)) throw DirectoryMappingService.invalid();
            result.add(map(item));
        }
        return result;
    }

    static String required(Map<String, ?> map, String key) {
        String value = text(map.get(key));
        if (value == null || value.isBlank()) throw DirectoryMappingService.invalid();
        return value;
    }

    static String text(Object value) {
        return value == null ? null : value.toString();
    }

    static String enc(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }
}
