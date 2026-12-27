package com.aliyun.autowonder.im.dto;

import lombok.Getter;
import lombok.Setter;

/** Desensitized view of one bot purpose. Secrets are never returned. */
@Getter
@Setter
public class ImBotConfigVO {
    private String purpose;
    private Long configId;
    private boolean configured;
    private boolean enabled;
    private String appKey;
    private String robotCode;
    private String baseUrl;
    private boolean secretConfigured;
    private boolean verificationTokenConfigured;
    private boolean encryptKeyConfigured;
    private boolean ready;
    private String connectionStatus;
    private Integer version;
    private long routeVersion;
}