package com.aliyun.autowonder.user.dto;

import lombok.Getter;
import lombok.Setter;

/** 找回密码提交结果：成功弹窗展示与复制的登录用户名。 */
@Getter
@Setter
public class PasswordResetConfirmResponse {
    private String username;
}