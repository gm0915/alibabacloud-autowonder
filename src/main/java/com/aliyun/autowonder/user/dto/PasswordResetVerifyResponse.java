package com.aliyun.autowonder.user.dto;

import lombok.Getter;
import lombok.Setter;

/** 找回密码验码结果：单次有效的重置凭据。 */
@Getter
@Setter
public class PasswordResetVerifyResponse {
    private String resetProof;
}