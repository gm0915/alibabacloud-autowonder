package com.aliyun.autowonder.auth.directory;

import lombok.Getter;
import lombok.Setter;

@Getter
@Setter
public class DirectoryEventCredentialDO {
    private Long sourceId;
    private Long version;
    private String tokenRef;
    private String encryptKeyRef;
}
