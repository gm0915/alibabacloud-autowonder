package com.aliyun.autowonder.email;

/** 邮箱验证码用途：注册、个人中心改邮箱、受限页验证或更换邮箱、匿名找回密码。 */
public enum EmailVerificationPurpose {
    REGISTER,
    PROFILE_EMAIL,
    RESTRICTED,
    PASSWORD_RESET
}
