package com.aliyun.autowonder.auth.directory;

import lombok.Getter;
import lombok.Setter;

import java.util.Date;

@Getter
@Setter
public class DirectoryRunDO {
    private Long id;
    private Long sourceId;
    private String mode;
    private String status;
    private Date startedAt;
    private Date finishedAt;
    private String statsJson;
    private Long createdBy;
}
