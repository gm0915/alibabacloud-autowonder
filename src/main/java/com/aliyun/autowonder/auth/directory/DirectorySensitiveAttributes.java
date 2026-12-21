package com.aliyun.autowonder.auth.directory;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/** 来源原始值、分页暂存、字段规则与schema共同使用的凭据边界。 */
final class DirectorySensitiveAttributes {
    private DirectorySensitiveAttributes() {}

    static boolean sensitive(String name) {
        if (name == null) return false;
        String normalized = name.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]", "");
        if (normalized.equals("pagetoken") || normalized.equals("nextpagetoken")) return false;
        return normalized.contains("password")
                || normalized.contains("secret")
                || normalized.contains("credential")
                || normalized.contains("token")
                || normalized.contains("ntpwd")
                || normalized.contains("lmpwd")
                || normalized.equals("unicodepwd")
                || normalized.contains("pwdhistory")
                || normalized.contains("pkcs12")
                || normalized.contains("krbextradata")
                || normalized.contains("dbcspwd")
                || normalized.contains("privatekey")
                || normalized.contains("krbprincipalkey")
                || normalized.equals("authpassword")
                || normalized.equals("sambantpassword")
                || normalized.equals("sambalmpassword");
    }

    static boolean sensitivePath(String path) {
        if (path == null) return false;
        for (String part : path.split("[.\\[\\]:/]+")) if (sensitive(part)) return true;
        return false;
    }

    static Object clean(Object value) {
        if (value instanceof Map<?, ?> map) {
            Map<String, Object> result = new LinkedHashMap<>();
            for (var entry : map.entrySet())
                if (!sensitive(entry.getKey().toString()))
                    result.put(entry.getKey().toString(), clean(entry.getValue()));
            return result;
        }
        if (value instanceof Collection<?> items) {
            var result = new ArrayList<>();
            for (Object item : items) result.add(clean(item));
            return result;
        }
        return value;
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> cleanMap(Map<String, Object> value) {
        return (Map<String, Object>) clean(value);
    }
}
