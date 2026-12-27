package com.aliyun.autowonder.user.origin;

/**
 * 账号创建来源证据的取值域（与 {@code user_creation_evidence.creation_origin} 列一致）。
 * 每个账号只有一条不可变证据，用于平台管理按来源筛选与审计追溯。
 */
public enum CreationOrigin {
    /** 自助注册（可能仍需平台管理员审核）。 */
    SELF_REGISTRATION,
    /** 平台管理员创建。 */
    ADMIN_CREATED,
    /** SSO 首次登录即时创建。 */
    SSO_JIT,
    /** 目录同步创建。 */
    DIRECTORY_SYNC,
    /** 存量迁移或来源不明的历史账号。 */
    UNKNOWN
}