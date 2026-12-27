package com.aliyun.autowonder.storage;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

@Component
@ConfigurationProperties(prefix = "oss")
@Getter
@Setter
public class OssProperties {
    private boolean enabled = true;
    private String endpoint;
    /** Public endpoint used only for URLs consumed outside the server VPC. */
    private String publicEndpoint;
    private String accessKeyId;
    private String accessKeySecret;
    /** default/fallback bucket */
    private String bucket;
    /** task-package zips */
    private String taskPkgBucket;
    /** artifacts */
    private String artifactBucket;
    /** user uploaded skill packages */
    private String skillBucket;
    /** Project configuration archives; falls back to artifactBucket / bucket. */
    private String backupBucket;
    private Presign presign = new Presign();

    @Getter @Setter
    public static class Presign {
        private Sts sts = new Sts();
    }

    @Getter @Setter
    public static class Sts {
        private boolean enabled;
        private String roleArn;
        private String roleSessionName = "autowonder-presign";
        private int durationSeconds = 7200;
        private String endpoint = "sts.aliyuncs.com";

        void validate(String accessKeyId, String accessKeySecret) {
            if (!enabled) return;
            if (!StringUtils.hasText(accessKeyId) || !StringUtils.hasText(accessKeySecret))
                throw new IllegalStateException("oss.presign.sts requires configured oss.access-key-id and oss.access-key-secret");
            if (roleArn == null || !roleArn.matches("acs:ram::[0-9]+:role/[A-Za-z0-9_./-]+"))
                throw new IllegalStateException("oss.presign.sts.role-arn must be a RAM role ARN");
            if (roleSessionName == null || !roleSessionName.matches("[A-Za-z0-9.@_-]{2,64}"))
                throw new IllegalStateException("oss.presign.sts.role-session-name must contain 2 to 64 valid characters");
            if (durationSeconds < 3660 || durationSeconds > 43200)
                throw new IllegalStateException("oss.presign.sts.duration-seconds must be 3660 to 43200 (3600 second URLs plus 60 second safety margin)");
            if (endpoint == null || !endpoint.matches("[A-Za-z0-9.-]+\\.aliyuncs\\.com"))
                throw new IllegalStateException("oss.presign.sts.endpoint must be an Alibaba Cloud hostname without scheme or path");
        }
    }

    public String resolveTaskPkgBucket() {
        return resolve(taskPkgBucket);
    }

    public String resolveArtifactBucket() {
        return resolve(artifactBucket);
    }

    public String resolveSkillBucket() {
        return resolve(skillBucket);
    }

    public String resolvePublicEndpoint() {
        return StringUtils.hasText(publicEndpoint) ? publicEndpoint : endpoint;
    }

    private String resolve(String workloadBucket) {
        return StringUtils.hasText(workloadBucket) ? workloadBucket : bucket;
    }
}
