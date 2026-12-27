package com.aliyun.autowonder.auth.directory.dto;

import lombok.Getter;
import lombok.Setter;

@Getter
@Setter
public class CreateDirectorySourceRequest {
    private String name;
    private String sourceType;
    private String tenantScope;
    private Long connectionId;
}
