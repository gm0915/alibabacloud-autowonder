package com.aliyun.autowonder.integration.feishu;

import lombok.Data;
import java.util.Date;

@Data
public class FeishuBinding {
    private Long id;
    private Long tenantId;
    private String bindingMode;
    private Long platformConfigId;
    private String groupId;
    private String appId;
    private String credentialRef;
    private Long agentId;
    private Long routeVersion;
    private String status;
    /** Shared bindings whose platform group application changed must be re-confirmed. */
    private Integer needsRebind = 0;
    private Date lastSuccessAt;
    private String lastError;
    private Long creatorId;
    private Long modifierId;
    private Integer version;
}
