package com.aliyun.autowonder.sdlc.dto;

import com.aliyun.autowonder.sdlc.SdlcConfigurationSnapshot;
import lombok.Getter;
import lombok.Setter;

/** Portable JSON envelope for exporting and re-importing an SDLC configuration. */
@Getter
@Setter
public class SdlcExportVO {

    public static final String FORMAT = "autowonder.sdlc.export";
    public static final int FORMAT_VERSION = 1;

    private String format = FORMAT;
    private int formatVersion = FORMAT_VERSION;
    private SdlcConfigurationSnapshot configuration;
}
