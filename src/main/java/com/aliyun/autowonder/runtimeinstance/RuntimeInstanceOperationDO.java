package com.aliyun.autowonder.runtimeinstance;

import lombok.Data;
import java.util.Date;

@Data
public class RuntimeInstanceOperationDO {
    private Long id;
    private Long tenantId;
    private Long runtimeInstanceId;
    private String requestId;
    private String operationType;
    private String targetRelease;
    private String targetDigest;
    private String phase;
    private Long opVersion;
    private String receipt;
    private String frozenInventory;
    private Date finishedAt;
    private Date gmtCreate;
    private Date gmtModified;
}
