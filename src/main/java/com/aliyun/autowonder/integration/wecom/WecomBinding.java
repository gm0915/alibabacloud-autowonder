package com.aliyun.autowonder.integration.wecom;

import lombok.Data;

import java.util.Date;

/** A WeCom group bound to one workspace agent; credentials live on the platform notification row. */
@Data
public class WecomBinding {
    private Long id;
    private Long tenantId;
    private Long platformConfigId;
    private String groupId;
    private Long agentId;
    private Long routeVersion;
    private String status;
    private Date lastSuccessAt;
    private String lastError;
    private Long creatorId;
    private Long modifierId;
    private Integer version;
    private Date gmtCreate;
    private Date gmtModified;
}