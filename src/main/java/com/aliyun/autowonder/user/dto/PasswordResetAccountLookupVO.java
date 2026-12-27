package com.aliyun.autowonder.user.dto;

import lombok.Getter;
import lombok.Setter;

/** 匿名查询结果：是否命中、登录用户名、能否自助重置；不含账号状态等内部字段。 */
@Getter
@Setter
public class PasswordResetAccountLookupVO {
    private boolean found;
    private String username;
    private boolean canReset;
}