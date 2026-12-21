package com.aliyun.autowonder.access.dto;

import lombok.Getter;
import lombok.Setter;

@Getter
@Setter
public class PlatformAdminCandidateVO {
    private Long userId;
    private String username;
    private String displayUsername;
    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.ALWAYS)
    private String displayEmail;
    private boolean enterpriseIdentity;
    private String nickname;
    private String email;
}
