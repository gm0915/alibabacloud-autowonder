package com.aliyun.autowonder.user.origin;

import lombok.Getter;
import lombok.Setter;

import java.util.Date;

/**
 * 账号创建来源证据（user_creation_evidence）：每账号一条、写入后不可变。
 * SSO JIT 记录连接、目录同步记录来源，便于审计回答“这个账号是谁、以什么方式建的”。
 */
@Getter
@Setter
public class UserCreationEvidenceDO {
    private Long id;
    private Long userId;
    /** {@link CreationOrigin} 的枚举名。 */
    private String creationOrigin;
    /** 目录同步创建时的来源。 */
    private Long sourceId;
    /** JIT 创建时的登录连接。 */
    private Long connectionId;
    /** 可追溯事务/事件 ID。 */
    private String evidenceRef;
    private Long operatorId;
    private Date createdAt;
}