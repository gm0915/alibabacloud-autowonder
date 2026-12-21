package com.aliyun.autowonder.skill.dto;

import lombok.Getter;
import lombok.Setter;

import java.util.List;

/**
 * Short-lived, upload-only credential for the skill-package CLI multipart endpoint.
 * Command templates keep the token in an environment variable and feed the request
 * header through {@code curl --config -} on stdin, so it never lands in process argv.
 */
@Getter
@Setter
public class SkillPackageUploadTokenVO {
    private String token;
    private String tokenType;
    private long expiresInSeconds;
    private String expiresAt;
    private String uploadUrl;
    private String tokenEnvName;
    private String command;
    private String windowsCommand;
    private List<String> packageTypes;
    private long maxPackageSizeBytes;
}