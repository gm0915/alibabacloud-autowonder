package com.aliyun.autowonder.user.dto;

import lombok.Getter;
import lombok.Setter;

/** 找回密码「查询账号」请求：只接受一个完整邮箱。 */
@Getter
@Setter
public class PasswordResetAccountLookupRequest {
    private String email;
}