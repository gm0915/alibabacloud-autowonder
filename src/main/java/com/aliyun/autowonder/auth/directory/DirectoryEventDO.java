package com.aliyun.autowonder.auth.directory;

import lombok.Getter;
import lombok.Setter;

@Getter
@Setter
public class DirectoryEventDO {
    private Long id;
    private Long sourceId;
    private Long credentialVersion;
    private String eventId;
    private String eventType;
    private String externalId;
    private String status;
    private Integer attempts;
}
