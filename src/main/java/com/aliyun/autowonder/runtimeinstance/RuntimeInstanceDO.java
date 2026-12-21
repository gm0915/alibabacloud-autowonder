package com.aliyun.autowonder.runtimeinstance;

import lombok.Data;
import java.util.Date;

@Data
public class RuntimeInstanceDO {
    private Long id;
    private Long tenantId;
    private String installationId;
    private String displayName;
    private String credentialRef;
    private String bootstrapManifest;
    /** Read-only list projection; never persisted as a separate column. */
    private String targetOs;
    /** Read-only safe projection of the registration exchange state. */
    private Boolean registrationExchanged;
    private String workspaceAuthorization;
    private String desiredRelease;
    private String observedRelease;
    private Long managerEpoch;
    private Long desiredRevision;
    private Long observedRevision;
    private Long commitRevision;
    private String admissionState;
    private String lifecycleState;
    private Long activeOperationId;
    private Date lastSeen;
    private String capabilities;
    private String resourceSummary;
    private Date gmtCreate;
    private Date gmtModified;
}
