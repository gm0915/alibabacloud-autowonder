package com.aliyun.autowonder.auth.directory;

import lombok.Getter;
import lombok.Setter;

@Getter
@Setter
public class DirectoryConfigurationDO {
    private Long sourceId;
    private Long version;
    private Long checkedVersion;
    private String configJson;
    private String mappingsJson;
    private String credentialRef;
}
