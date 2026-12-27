package com.aliyun.autowonder.sdlc.dto;

import lombok.Getter;
import lombok.Setter;

import java.util.Date;

@Getter
@Setter
public class SdlcVersionSummaryVO {
    private Long id;
    private Integer versionNo;
    private String changeType;
    /** MANUAL or AI_GEN. */
    private String changeSource;
    /** Source flow/version an AI-generated snapshot was derived from; null for manual edits. */
    private Long parentSdlcId;
    private Integer parentVersionNo;
    private String changeSummary;
    private String statusAtCapture;
    private Long creatorId;
    private String creatorName;
    private Date gmtCreate;
    private boolean current;
}