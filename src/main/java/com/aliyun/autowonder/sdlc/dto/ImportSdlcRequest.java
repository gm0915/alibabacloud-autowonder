package com.aliyun.autowonder.sdlc.dto;

import com.aliyun.autowonder.sdlc.SdlcConfigurationSnapshot;
import lombok.Getter;
import lombok.Setter;

/** Import payload; accepts the same envelope produced by the export endpoint. */
@Getter
@Setter
public class ImportSdlcRequest {
    private String format;
    private Integer formatVersion;
    private SdlcConfigurationSnapshot configuration;
}
