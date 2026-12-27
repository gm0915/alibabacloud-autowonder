package com.aliyun.autowonder.sdlc;

import lombok.Getter;
import lombok.Setter;
import java.util.Date;

/** Immutable configuration snapshot of one SDLC content version. */
@Getter
@Setter
public class SdlcVersionDO {
    private Long id;
    private Long tenantId;
    private Long sdlcId;
    private Integer versionNo;
    private String statusAtCapture;
    private String changeType;
    private String changeSource;
    private Long parentSdlcId;
    private Integer parentVersionNo;
    private String changeSummary;
    private String contentHash;
    private String configurationJson;
    private Long creatorId;
    private Date gmtCreate;
    private Date gmtModified;
    private Integer isDeleted;
}