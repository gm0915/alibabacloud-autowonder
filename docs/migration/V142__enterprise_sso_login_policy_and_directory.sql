-- 企业多身份源 SSO v0.24：平台登录策略与目录同步基础结构（工单 #70356）
--   platform_auth_config.allow_password_login   是否允许普通用户以本地用户名密码登录（默认开启，保持旧行为）
--   platform_auth_config.auto_redirect_enabled  访问登录页是否自动跳转默认 IdP（新装默认关闭；
--                                              升级时按旧默认连接引用保留跳转意图）
--   directory_*                                 目录来源、外部对象、关系边、人员关联与同步批次
--   user_creation_evidence                      账号创建来源证据（注册/管理员/JIT/目录同步）
-- 存量库执行一次；新库使用 docs/autowonder-schema.sql。不会自动执行迁移：先迁移、再发布。
-- 重复执行安全：加列先查 information_schema，建表使用 IF NOT EXISTS。

SET @ddl = (
  SELECT IF(COUNT(*) = 0,
    'ALTER TABLE `platform_auth_config` ADD COLUMN `allow_password_login` TINYINT NOT NULL DEFAULT 1 COMMENT ''1 允许普通用户密码登录 / 0 关闭本地密码入口'' AFTER `default_provider_id`',
    'SELECT 1')
  FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'platform_auth_config' AND COLUMN_NAME = 'allow_password_login'
);
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @auto_redirect_present = (
  SELECT COUNT(*)
  FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'platform_auth_config' AND COLUMN_NAME = 'auto_redirect_enabled'
);
SET @ddl = IF(@auto_redirect_present = 0,
  'ALTER TABLE `platform_auth_config` ADD COLUMN `auto_redirect_enabled` TINYINT NOT NULL DEFAULT 0 COMMENT ''1 访问登录页自动跳转默认连接 / 0 停留在登录页'' AFTER `allow_password_login`',
  'SELECT 1');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- 无感升级：首次加列时沿用旧默认连接引用推导自动跳转意图——有旧引用保留跳转意图，
-- 无旧引用保持关闭。仅列不存在的那一次执行，管理员后续关闭跳转不会被重复迁移改回。
SET @ddl = IF(@auto_redirect_present = 0,
  'UPDATE `platform_auth_config` SET `auto_redirect_enabled` = 1 WHERE `default_provider_id` IS NOT NULL',
  'SELECT 1');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

CREATE TABLE IF NOT EXISTS `directory_source` (
  `id` BIGINT NOT NULL AUTO_INCREMENT,
  `name` VARCHAR(128) NOT NULL COMMENT '管理员可见的来源显示名',
  `source_type` VARCHAR(32) NOT NULL COMMENT 'DINGTALK/FEISHU/WECOM/SCIM/LDAP/AD',
  `connection_id` BIGINT DEFAULT NULL COMMENT '混合用途时关联的登录连接（federation_connection.id）',
  `tenant_scope` VARCHAR(255) DEFAULT NULL COMMENT '企业/租户作用域（corpId、tenant_key、Base DN 等脱敏标识）',
  `credential_hash` VARCHAR(128) DEFAULT NULL COMMENT 'SCIM 入站等推送来源的 Bearer 凭据摘要，明文不落库',
  `credential_hint` VARCHAR(64) DEFAULT NULL COMMENT '凭据提示（末四位），仅用于管理员辨认',
  `enabled` TINYINT NOT NULL DEFAULT 1 COMMENT '1 启用 / 0 暂停',
  `last_successful_sync_at` DATETIME(3) DEFAULT NULL COMMENT '最近一次完整成功同步完成时间',
  `gmt_create` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  `gmt_modified` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  PRIMARY KEY (`id`),
  KEY `idx_directory_source_connection` (`connection_id`)
) ENGINE=InnoDB AUTO_INCREMENT=10000 DEFAULT CHARSET=utf8mb4 COMMENT='企业目录来源（每个连接实例一条）';

CREATE TABLE IF NOT EXISTS `directory_object` (
  `id` BIGINT NOT NULL AUTO_INCREMENT,
  `source_id` BIGINT NOT NULL COMMENT 'directory_source.id',
  `object_type` VARCHAR(16) NOT NULL COMMENT 'USER/ORG/GROUP',
  `external_id` VARCHAR(255) NOT NULL COMMENT '来源内稳定标识（employee userId、部门 ID、SCIM 资源 id）',
  `display_name` VARCHAR(255) DEFAULT NULL,
  `parent_external_id` VARCHAR(255) DEFAULT NULL COMMENT '组织/组的父节点稳定标识，用于还原层级',
  `attributes_json` MEDIUMTEXT DEFAULT NULL COMMENT '来源授权字段投影（脱敏后），不含凭据',
  `active` TINYINT NOT NULL DEFAULT 1 COMMENT '1 在职/有效 / 0 已停用或移出',
  `gmt_create` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  `gmt_modified` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_directory_object` (`source_id`, `object_type`, `external_id`),
  KEY `idx_directory_object_parent` (`source_id`, `parent_external_id`)
) ENGINE=InnoDB AUTO_INCREMENT=10000 DEFAULT CHARSET=utf8mb4 COMMENT='来源目录对象（人员、组织、组）';

CREATE TABLE IF NOT EXISTS `directory_relation` (
  `id` BIGINT NOT NULL AUTO_INCREMENT,
  `source_id` BIGINT NOT NULL,
  `owner_type` VARCHAR(16) NOT NULL COMMENT 'USER/GROUP',
  `owner_external_id` VARCHAR(255) NOT NULL,
  `relation_type` VARCHAR(16) NOT NULL COMMENT 'MEMBER_OF',
  `target_external_id` VARCHAR(255) NOT NULL COMMENT '被加入的部门/组稳定标识',
  `is_primary` TINYINT NOT NULL DEFAULT 0 COMMENT '1 来源明示的主部门',
  `gmt_create` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  `gmt_modified` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_directory_relation` (`source_id`, `owner_type`, `owner_external_id`, `relation_type`, `target_external_id`),
  KEY `idx_directory_relation_target` (`source_id`, `target_external_id`)
) ENGINE=InnoDB AUTO_INCREMENT=10000 DEFAULT CHARSET=utf8mb4 COMMENT='来源目录成员关系边';

CREATE TABLE IF NOT EXISTS `directory_user_link` (
  `id` BIGINT NOT NULL AUTO_INCREMENT,
  `source_id` BIGINT NOT NULL,
  `external_id` VARCHAR(255) NOT NULL COMMENT '来源人员稳定标识',
  `user_id` BIGINT NOT NULL COMMENT 'AW 内部用户 ID',
  `status` VARCHAR(16) NOT NULL DEFAULT 'ACTIVE' COMMENT 'ACTIVE/RELEASED',
  `linked_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  `released_at` DATETIME(3) DEFAULT NULL,
  `gmt_create` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  `gmt_modified` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_directory_user_link` (`source_id`, `external_id`),
  KEY `idx_directory_user_link_user` (`user_id`, `status`)
) ENGINE=InnoDB AUTO_INCREMENT=10000 DEFAULT CHARSET=utf8mb4 COMMENT='来源人员与内部账号的映射（脱管保留历史）';

CREATE TABLE IF NOT EXISTS `directory_run` (
  `id` BIGINT NOT NULL AUTO_INCREMENT,
  `source_id` BIGINT NOT NULL,
  `mode` VARCHAR(16) NOT NULL COMMENT 'PREVIEW/FULL/INCREMENTAL/RECONCILE/PUSH',
  `status` VARCHAR(16) NOT NULL COMMENT 'RUNNING/SUCCEEDED/FAILED/SKIPPED',
  `started_at` DATETIME(3) NOT NULL,
  `finished_at` DATETIME(3) DEFAULT NULL,
  `stats_json` TEXT DEFAULT NULL COMMENT '新增/更新/跳过/冲突/待确认计数与脱敏原因',
  `created_by` BIGINT DEFAULT NULL,
  PRIMARY KEY (`id`),
  KEY `idx_directory_run_source` (`source_id`, `started_at`)
) ENGINE=InnoDB AUTO_INCREMENT=10000 DEFAULT CHARSET=utf8mb4 COMMENT='目录同步运行批次';

CREATE TABLE IF NOT EXISTS `user_creation_evidence` (
  `id` BIGINT NOT NULL AUTO_INCREMENT,
  `user_id` BIGINT NOT NULL,
  `creation_origin` VARCHAR(32) NOT NULL COMMENT 'SELF_REGISTRATION/ADMIN_CREATED/SSO_JIT/DIRECTORY_SYNC/UNKNOWN',
  `source_id` BIGINT DEFAULT NULL COMMENT '目录同步创建时的来源',
  `connection_id` BIGINT DEFAULT NULL COMMENT 'JIT 创建时的登录连接',
  `evidence_ref` VARCHAR(128) DEFAULT NULL COMMENT '可追溯事务/事件 ID',
  `operator_id` BIGINT DEFAULT NULL,
  `created_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_user_creation_evidence_user` (`user_id`),
  KEY `idx_user_creation_evidence_origin` (`creation_origin`, `user_id`)
) ENGINE=InnoDB AUTO_INCREMENT=10000 DEFAULT CHARSET=utf8mb4 COMMENT='账号创建来源证据（每账号一条，不可变）';
