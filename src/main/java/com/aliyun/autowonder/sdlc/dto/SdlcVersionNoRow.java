package com.aliyun.autowonder.sdlc.dto;

import lombok.Getter;
import lombok.Setter;

/** Aggregated current version number of one SDLC, used to fill list VOs in one query. */
@Getter
@Setter
public class SdlcVersionNoRow {
    private Long sdlcId;
    private Integer versionNo;
}