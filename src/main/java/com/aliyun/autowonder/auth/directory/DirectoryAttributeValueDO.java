package com.aliyun.autowonder.auth.directory;

import lombok.Getter;
import lombok.Setter;

@Getter
@Setter
public class DirectoryAttributeValueDO {
    private Long sourceId;
    private Long userId;
    private String target;
    private String value;
    private Integer priority;
}
