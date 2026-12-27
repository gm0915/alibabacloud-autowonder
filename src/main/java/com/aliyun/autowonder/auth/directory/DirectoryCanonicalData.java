package com.aliyun.autowonder.auth.directory;

import com.aliyun.autowonder.json.JSON;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.Map;
import java.util.TreeMap;

final class DirectoryCanonicalData {
    private DirectoryCanonicalData() {}

    static Object normalize(Object value) {
        if (value instanceof Map<?, ?> map) {
            Map<String, Object> result = new TreeMap<>();
            for (var entry : map.entrySet())
                result.put(entry.getKey().toString(), normalize(entry.getValue()));
            return result;
        }
        if (value instanceof Collection<?> items) {
            var result = new ArrayList<>();
            for (Object item : items) result.add(normalize(item));
            result.sort(Comparator.comparing(JSON::toJSONString));
            return result;
        }
        return value;
    }
}
