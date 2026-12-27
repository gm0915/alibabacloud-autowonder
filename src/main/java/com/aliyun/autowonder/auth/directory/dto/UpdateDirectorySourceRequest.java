package com.aliyun.autowonder.auth.directory.dto;

import lombok.Getter;
import lombok.Setter;

/**
 * 按 sourceId 更新目录来源的管理请求。字段省略（null）表示保持原值；
 * {@code clearConnection} 与 {@code connectionId} 同时出现视为非法请求。
 */
@Getter
@Setter
public class UpdateDirectorySourceRequest {
    private String name;
    /** 1 启用 / 0 暂停；省略时保持原状态。 */
    private Integer enabled;
    /** 关联登录连接 ID；省略时保持原关联。 */
    private Long connectionId;
    /** 显式解除关联；与 connectionId 互斥。 */
    private Boolean clearConnection;
}