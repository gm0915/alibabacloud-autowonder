package com.aliyun.autowonder.user.dto;

import lombok.Getter;
import lombok.Setter;

/** 找回密码验码请求。 */
@Getter
@Setter
public class PasswordResetVerifyRequest {
    private String email;
    private String challengeId;
    private String code;
}