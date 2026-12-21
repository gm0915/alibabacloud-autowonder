package com.aliyun.autowonder.auth.directory;

import lombok.Getter;
import lombok.Setter;

import java.util.Date;

@Getter
@Setter
public class DirectorySuspensionDO {
    private Long sourceId;
    private Long userId;
    private Integer active;
    private Date revokedAt;
}
