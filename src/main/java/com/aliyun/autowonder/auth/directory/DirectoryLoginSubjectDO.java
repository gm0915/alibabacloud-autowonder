package com.aliyun.autowonder.auth.directory;

import lombok.Getter;
import lombok.Setter;

@Getter
@Setter
public class DirectoryLoginSubjectDO {
    private Long sourceId;
    private Long connectionId;
    private String issuer;
    private String issuerHash;
    private String subject;
    private String subjectHash;
    private String userExternalId;
    private Long configVersion;
}
