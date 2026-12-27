package com.aliyun.autowonder.auth.directory;

import java.util.*;

/** 只有完整读成功才返回；游标与对象在发布事务内共同推进。 */
public record DirectoryPullResult(
        List<DirectoryObjectDO> objects,
        List<DirectoryRelationDO> relations,
        Map<String, Map<String, Object>> users,
        String cursorJson,
        String effectiveMode,
        Set<String> explicitDisableIds) {
    public DirectoryPullResult() {
        this(new ArrayList<>(), new ArrayList<>(), new LinkedHashMap<>());
    }

    public DirectoryPullResult(
            List<DirectoryObjectDO> objects,
            List<DirectoryRelationDO> relations,
            Map<String, Map<String, Object>> users) {
        this(objects, relations, users, null, "FULL", Set.of());
    }
}
