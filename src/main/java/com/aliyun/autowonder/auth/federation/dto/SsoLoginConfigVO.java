package com.aliyun.autowonder.auth.federation.dto;

import lombok.Getter;
import lombok.Setter;

/**
 * 登录页公开配置：注册开关、密码登录开关、自动跳转开关与默认连接 ID，
 * 不含端点、证书或任何管理面信息。前端仅在默认连接可用且开关开启时自动发起认证。
 */
@Getter
@Setter
public class SsoLoginConfigVO {
    private Boolean registrationEnabled;
    private Boolean allowPasswordLogin;
    private Boolean autoRedirectEnabled;
    private Long defaultProviderId;
}
