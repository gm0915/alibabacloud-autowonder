package com.aliyun.autowonder.skill.dto;

import lombok.Getter;
import lombok.Setter;

/**
 * Short-lived, read-only credential for the skill-package CLI download endpoint.
 * Command templates keep the token in an environment variable and feed the request
 * header through {@code curl --config -} on stdin, so it never lands in process argv.
 */
@Getter
@Setter
public class SkillPackageDownloadTokenVO {
    private long skillId;
    private String fileName;
    private String token;
    private String tokenType;
    private long expiresInSeconds;
    private String expiresAt;
    private String downloadUrl;
    private String tokenEnvName;
    private String command;
    private String windowsCommand;
    private long maxPackageSizeBytes;
}
