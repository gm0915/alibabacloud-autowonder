package com.aliyun.autowonder.auth.directory;

import lombok.Getter;
import lombok.Setter;

@Getter
@Setter
public class DirectoryRoleRuleDO {
    private Long id;
    private Long sourceId;
    private String nodeType;
    private String nodeExternalId;
    private Boolean includeDescendants;
    private Long workspaceId;
    private Long roleId;
    private Integer priority;
    private Long operatorId;
}
