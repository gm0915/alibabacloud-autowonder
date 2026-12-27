package com.aliyun.autowonder.auth.federation.dto;

import lombok.Getter;
import lombok.Setter;

/** 管理员救援入口的本地凭据：仅平台管理员可用，不接受企业身份票据。 */
@Getter
@Setter
public class EmergencyRecoveryRequest {
    private String username;
    private String password;
}