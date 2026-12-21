package com.aliyun.autowonder.auth.directory;

import lombok.Getter;
import lombok.Setter;

import java.util.Date;

/** 企业目录来源（directory_source）：每个连接实例一条，凭据只保存摘要与末四位提示， 明文不落库。同步时间与启停状态由目录同步任务维护，页面只读。 */
@Getter
@Setter
public class DirectorySourceDO {
    private Long id;
    private String name;

    /** DINGTALK/FEISHU/WECOM/SCIM/LDAP/AD。 */
    private String sourceType;

    /** 混合用途时关联的登录连接（federation_connection.id）。 */
    private Long connectionId;

    /** 企业/租户作用域（corpId、tenant_key、Base DN 等脱敏标识）。 */
    private String tenantScope;

    /** SCIM 入站等推送来源的 Bearer 凭据摘要。 */
    private String credentialHash;

    /** 凭据提示（末四位），仅用于管理员辨认。 */
    private String credentialHint;

    /** 1 启用 / 0 暂停。 */
    private Integer enabled;

    private Date lastSuccessfulSyncAt;
    private Date gmtCreate;
    private Date gmtModified;
}
