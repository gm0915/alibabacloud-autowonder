package com.aliyun.autowonder.auth.directory.dto;

import lombok.Getter;
import lombok.Setter;

import java.util.Date;

/**
 * 平台管理「已配置连接」中的目录来源投影。只暴露脱敏管理字段：
 * 凭据只给是否配置与末位提示，明文摘要不进入任何响应。
 */
@Getter
@Setter
public class DirectorySourceVO {
    private Long id;
    private String name;
    /** DINGTALK/FEISHU/WECOM/SCIM/LDAP/AD。 */
    private String sourceType;
    /** 混合用途时关联的登录连接（federation_connection.id）；独立目录源为 null。 */
    private Long connectionId;
    /** 关联连接当前显示名；连接已不存在时为 null。 */
    private String connectionName;
    /** DIRECTORY（仅同步）或 MIXED（登录并同步）。 */
    private String purpose;
    /** 企业/租户作用域脱敏标识（corpId、tenant_key、Base DN 等）。 */
    private String tenantScope;
    /** 是否已保存入站预配凭据；明文与摘要都不回显。 */
    private boolean credentialConfigured;
    /** 凭据末位提示，仅用于管理员辨认。 */
    private String credentialHint;
    /** 1 启用 / 0 暂停。 */
    private Integer enabled;
    private Date lastSuccessfulSyncAt;
    private Date gmtModified;
}