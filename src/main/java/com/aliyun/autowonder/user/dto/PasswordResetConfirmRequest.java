package com.aliyun.autowonder.user.dto;

import lombok.Getter;
import lombok.Setter;

/** 找回密码提交请求：密码确认字段由前端校验。 */
@Getter
@Setter
public class PasswordResetConfirmRequest {
    private String email;
    private String resetProof;
    private String newPassword;
}