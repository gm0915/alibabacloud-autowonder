package com.aliyun.autowonder.sdlc.dto;

import com.aliyun.autowonder.sdlc.SdlcConfigurationSnapshot;
import lombok.Getter;
import lombok.Setter;

import java.util.Date;

@Getter
@Setter
public class SdlcVersionVO {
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
    /** 是否为当前最新版本；详情页据此隐藏「回退到此版本」入口（AC-13）。 */
    private Boolean current;
    private SdlcConfigurationSnapshot configuration;
}