package com.aliyun.autowonder.user.dto;

import lombok.Getter;
import lombok.Setter;

/** 找回密码发码请求。 */
@Getter
@Setter
public class PasswordResetSendCodeRequest {
    private String email;
}