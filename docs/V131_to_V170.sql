-- V131 至 V170 手工合并脚本。
-- 原文件仍保留在 docs/migration/，升级器继续按原版本号执行并记录 checksum。
-- 本文件不在 docs/migration/ 契约目录内，不会写入 autowonder_schema_history。
-- 适用：已执行到 V130、尚未执行 V131 至 V170 的库，按本文件一次执行。
-- 已执行过其中任一版本的库不要整文件重跑。
-- 不可重复的语句包括：V133 的 ADD KEY，以及 V162、V163 的 ADD COLUMN。
-- 语句顺序与原 V131 → V170 一致，未改写原 SQL。

-- >>> V131__environment_variable_storage_type.sql
-- 环境变量存储方式：按单个变量选择「明文 / 私密」，存量变量一律按私密处理（工单 #59358）。
-- 存量数据库执行一次本迁移；新建数据库使用 docs/autowonder-schema.sql。
-- 在发布服务端前按社区版升级流程执行迁移。
--
-- 模型：
--   environment_variable.value_type   SECRET = SecretCrypto 密文存储并以脱敏值返回；
--                                     PLAIN  = 明文存储并可在环境变量库查看/编辑。
--                                     存量行由列默认值落为 SECRET，无需回填。
--   environment_variable.plain_value  PLAIN 行的明文值；SECRET 行为 NULL。
--                                     PLAIN 行 credential_ref 写空串，SECRET 行 plain_value 写 NULL，
--                                     同一变量只保留一种值表示，私密转明文须重新提供值。
--   旧客户端请求不传类型时服务端按 SECRET 处理（创建）或保持已有类型（更新）。
--
-- SecretCrypto 的密文含版本前缀、随机数和认证标签，Base64 编码后可能超出 TEXT。
-- 扩容可容纳整个 plain_value 的加密结果；保留已有密文与更宽的自定义列。
SET @ddl = (
  SELECT IF(COUNT(*) > 0,
    'ALTER TABLE `environment_variable` MODIFY COLUMN `credential_ref` MEDIUMTEXT NOT NULL COMMENT ''SECRET 行的 SecretCrypto 密文；PLAIN 行为空串；禁止返回客户端或写入日志''',
    'SELECT 1')
  FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'environment_variable'
    AND COLUMN_NAME = 'credential_ref' AND DATA_TYPE IN ('varchar', 'tinytext', 'text')
);
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @ddl = (
  SELECT IF(COUNT(*) = 0,
    'ALTER TABLE `environment_variable` ADD COLUMN `value_type` VARCHAR(16) NOT NULL DEFAULT ''SECRET'' COMMENT ''存储方式：SECRET 密文 / PLAIN 明文；存量默认私密'' AFTER `name`',
    'SELECT 1')
  FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'environment_variable' AND COLUMN_NAME = 'value_type'
);
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @ddl = (
  SELECT IF(COUNT(*) = 0,
    'ALTER TABLE `environment_variable` ADD COLUMN `plain_value` TEXT DEFAULT NULL COMMENT ''PLAIN 变量的明文值；SECRET 变量为 NULL'' AFTER `credential_ref`',
    'SELECT 1')
  FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'environment_variable' AND COLUMN_NAME = 'plain_value'
);
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- <<< V131__environment_variable_storage_type.sql

-- >>> V132__feishu_group_subscription_mode.sql
-- 飞书共享群聊长连接（工单 #60640）：platform_im_channel_config 增加事件订阅方式。
-- 旧库执行一次本迁移；全新库使用 docs/autowonder-schema.sql。
-- 不提供破坏性 down SQL：旧记录按默认值 ''HTTP'' 继续走原有 HTTP 回调，无需重新保存。
-- MySQL DDL 非事务原子；按 information_schema 判断已完成步骤后可安全续跑。
--
-- 预检（有结果先人工处理，不要删数据求成功）：
--   SELECT provider, purpose, COUNT(*) FROM platform_im_channel_config
--     WHERE is_deleted = 0 GROUP BY provider, purpose HAVING COUNT(*) > 1;

SET @sql := IF((SELECT COUNT(*) FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'platform_im_channel_config'
      AND COLUMN_NAME = 'subscription_mode') = 0,
  'ALTER TABLE `platform_im_channel_config` ADD COLUMN `subscription_mode` VARCHAR(16) NOT NULL DEFAULT ''HTTP'' COMMENT ''飞书共享群聊事件订阅方式：HTTP 回调 / LONG_CONNECTION 长连接'' AFTER `purpose`',
  'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- <<< V132__feishu_group_subscription_mode.sql

-- >>> V133__workitem_execution_alert.sql
-- 普通工单执行异常主动通知：观测账本、持久事实与共享上线水位。
-- 通知去重独立于站内通知的已读/删除状态；事实行与生命周期写入同事务，用于重启后的可恢复消费。

CREATE TABLE IF NOT EXISTS `workitem_execution_alert_state` (
  `id`                 BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `tenant_id`          BIGINT UNSIGNED NOT NULL,
  `workitem_id`        BIGINT UNSIGNED NOT NULL,
  `dispatch_id`        BIGINT UNSIGNED DEFAULT NULL COMMENT '最近一次被观测的工单派发（单调不回退）',
  `alert_condition`   VARCHAR(16)     NOT NULL DEFAULT 'OK' COMMENT 'OK/STUCK',
  `episode_open`       TINYINT         NOT NULL DEFAULT 0 COMMENT '当前是否处于异常区间',
  `episode_key`        VARCHAR(128)    DEFAULT NULL COMMENT '异常区间锚点（派发+状态或派发+停滞起点）',
  `notified`           TINYINT         NOT NULL DEFAULT 0 COMMENT '当前区间是否已生成通知（含基线抑制）',
  `episode_started_at` DATETIME(3)     DEFAULT NULL,
  `idle_anchor`        DATETIME(3)     DEFAULT NULL COMMENT '最近一次可确认的进展时间',
  `last_observed_at`   DATETIME(3)     DEFAULT NULL,
  `version`            INT             NOT NULL DEFAULT 0,
  `gmt_create`         DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  `gmt_modified`       DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_alert_state_subject` (`tenant_id`, `workitem_id`),
  KEY `idx_alert_state_open` (`episode_open`, `workitem_id`)
) ENGINE=InnoDB AUTO_INCREMENT=10000 DEFAULT CHARSET=utf8mb4 COMMENT='工单执行异常观测账本';

CREATE TABLE IF NOT EXISTS `workitem_execution_alert_fact` (
  `id`                BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `tenant_id`         BIGINT UNSIGNED NOT NULL,
  `workitem_id`       BIGINT UNSIGNED NOT NULL,
  `dispatch_id`       BIGINT UNSIGNED DEFAULT NULL,
  `source`            VARCHAR(32)     NOT NULL COMMENT 'DISPATCH_TERMINAL/STATUS_CATEGORY/WORKITEM_CATEGORY',
  `source_revision`   VARCHAR(160)    NOT NULL COMMENT '来源修订号，保证同一事实只落一行',
  `condition_status`  VARCHAR(32)     DEFAULT NULL COMMENT '失败终态或目标分类',
  `source_time`       DATETIME(3)     NOT NULL COMMENT '事实发生时间（提交时间）',
  `processed`         TINYINT         NOT NULL DEFAULT 0,
  `notified`          TINYINT         NOT NULL DEFAULT 0,
  `gmt_create`        DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_alert_fact_revision` (`tenant_id`, `source`, `source_revision`),
  KEY `idx_alert_fact_pending` (`processed`, `id`),
  KEY `idx_alert_fact_subject` (`tenant_id`, `workitem_id`, `id`)
) ENGINE=InnoDB AUTO_INCREMENT=10000 DEFAULT CHARSET=utf8mb4 COMMENT='工单执行异常持久事实';

CREATE TABLE IF NOT EXISTS `workitem_execution_alert_watermark` (
  `id`              TINYINT UNSIGNED NOT NULL,
  `activation_time` DATETIME(3)      NOT NULL COMMENT '共享上线水位（与 gmt_modified 同一数据库时钟），仅首次启用时写入',
  `gmt_modified`    DATETIME(3)      NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  PRIMARY KEY (`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='工单执行异常上线水位';

-- 扫描为增量索引查询：仅新增索引，不改动既有列。
ALTER TABLE `dispatch` ADD KEY `idx_dispatch_alert_scan` (`is_deleted`, `status`, `gmt_modified`, `id`);
ALTER TABLE `workitem` ADD KEY `idx_workitem_alert_status_node` (`status_node_id`, `is_deleted`, `tenant_id`);
ALTER TABLE `status_node` ADD KEY `idx_status_node_alert_category` (`category`, `id`);

-- <<< V133__workitem_execution_alert.sql

-- >>> V134__qca_binding_credentials.sql
SET @ddl = (SELECT IF(COUNT(*) = 0, 'ALTER TABLE executor ADD COLUMN provider_credential_ref TEXT NULL', 'SELECT 1') FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'executor' AND COLUMN_NAME = 'provider_credential_ref');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

CREATE TABLE IF NOT EXISTS qca_binding_provision (
    tenant_id BIGINT NOT NULL,
    runtime_instance_id BIGINT NOT NULL,
    request_id VARCHAR(128) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_bin NOT NULL,
    request_sha256 VARCHAR(64) NOT NULL,
    authority_ref VARCHAR(128) NOT NULL,
    credential_ref TEXT NOT NULL,
    stage VARCHAR(32) NOT NULL,
    claim_owner VARCHAR(36) NULL,
    claim_until BIGINT NOT NULL DEFAULT 0,
    PRIMARY KEY (tenant_id, runtime_instance_id, request_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- <<< V134__qca_binding_credentials.sql

-- >>> V135__runtime_instance_foundation.sql
-- P1 additive foundation only: no managed consumers are enabled. NULL fields preserve legacy behavior.
-- Two independent entities: instance lifecycle and durable instance operation; Executor remains the binding.
-- Re-run convention: information_schema guard + prepared ALTER, CREATE IF NOT EXISTS.
-- Closed operations are retained by tenant/finished_at keyset batches; no heartbeat history rows.


CREATE TABLE IF NOT EXISTS `runtime_instance` (
  `id` BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `workspace_id` BIGINT UNSIGNED NOT NULL,
  `installation_id` VARCHAR(128) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_bin NOT NULL,
  `display_name` VARCHAR(128) NULL,
  `credential_ref` VARCHAR(256) NULL,
  `workspace_authorization` JSON NULL,
  `desired_release` VARCHAR(256) NULL,
  `observed_release` VARCHAR(256) NULL,
  `manager_epoch` BIGINT NOT NULL DEFAULT 0,
  `desired_revision` BIGINT NOT NULL DEFAULT 0,
  `observed_revision` BIGINT NOT NULL DEFAULT 0,
  `commit_revision` BIGINT NOT NULL DEFAULT 0,
  `admission_state` VARCHAR(32) NOT NULL DEFAULT 'CLOSED',
  `lifecycle_state` VARCHAR(32) NOT NULL DEFAULT 'REGISTERED',
  `active_operation_id` BIGINT UNSIGNED NULL,
  `last_seen` DATETIME(3) NULL,
  `capabilities` JSON NULL,
  `resource_summary` JSON NULL,
  `gmt_create` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  `gmt_modified` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_runtime_installation` (`workspace_id`, `installation_id`),
  KEY `idx_runtime_workspace` (`workspace_id`, `id`),
  KEY `idx_runtime_status` (`workspace_id`, `lifecycle_state`, `id`)
) ENGINE=InnoDB AUTO_INCREMENT=10000 DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS `runtime_instance_operation` (
  `id` BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `workspace_id` BIGINT UNSIGNED NOT NULL,
  `runtime_instance_id` BIGINT UNSIGNED NOT NULL,
  `request_id` VARCHAR(128) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_bin NOT NULL,
  `operation_type` VARCHAR(32) NOT NULL,
  `target_release` VARCHAR(256) NULL,
  `target_digest` VARCHAR(256) NOT NULL,
  `phase` VARCHAR(32) NOT NULL,
  `op_version` BIGINT NOT NULL DEFAULT 0,
  `receipt` JSON NULL,
  `frozen_inventory` JSON NOT NULL,
  `finished_at` DATETIME(3) NULL,
  `gmt_create` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  `gmt_modified` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_runtime_request` (`workspace_id`, `runtime_instance_id`, `request_id`),
  KEY `idx_runtime_operation` (`workspace_id`, `runtime_instance_id`, `id`),
  KEY `idx_runtime_retention` (`workspace_id`, `finished_at`, `id`)
) ENGINE=InnoDB AUTO_INCREMENT=10000 DEFAULT CHARSET=utf8mb4;

SET @ddl = (SELECT IF(COUNT(*) = 0, 'ALTER TABLE `executor` ADD COLUMN `runtime_instance_id` BIGINT NULL', 'SELECT 1') FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'executor' AND COLUMN_NAME = 'runtime_instance_id');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @ddl = (SELECT IF(COUNT(*) = 0, 'ALTER TABLE `executor` ADD COLUMN `management_mode` VARCHAR(16) NULL', 'SELECT 1') FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'executor' AND COLUMN_NAME = 'management_mode');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @ddl = (SELECT IF(COUNT(*) = 0, 'ALTER TABLE `executor` ADD COLUMN `provider_id` VARCHAR(128) NULL', 'SELECT 1') FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'executor' AND COLUMN_NAME = 'provider_id');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @ddl = (SELECT IF(COUNT(*) = 0, 'ALTER TABLE `executor` ADD COLUMN `desired_state` VARCHAR(32) NULL', 'SELECT 1') FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'executor' AND COLUMN_NAME = 'desired_state');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @ddl = (SELECT IF(COUNT(*) = 0, 'ALTER TABLE `executor` ADD COLUMN `observed_config_version` BIGINT NULL', 'SELECT 1') FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'executor' AND COLUMN_NAME = 'observed_config_version');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @ddl = (SELECT IF(COUNT(*) = 0, 'ALTER TABLE `executor` ADD COLUMN `worker_generation` BIGINT NULL', 'SELECT 1') FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'executor' AND COLUMN_NAME = 'worker_generation');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @ddl = (SELECT IF(COUNT(*) = 0, 'ALTER TABLE `executor` ADD KEY `idx_executor_runtime` (`tenant_id`, `runtime_instance_id`, `id`)', 'SELECT 1') FROM information_schema.STATISTICS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'executor' AND INDEX_NAME = 'idx_executor_runtime');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @ddl = (SELECT IF(COUNT(*) = 0, 'ALTER TABLE `dispatch` ADD COLUMN `execution_epoch` BIGINT NULL', 'SELECT 1') FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'dispatch' AND COLUMN_NAME = 'execution_epoch');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @ddl = (SELECT IF(COUNT(*) = 0, 'ALTER TABLE `dispatch` ADD COLUMN `owner_worker_generation` BIGINT NULL', 'SELECT 1') FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'dispatch' AND COLUMN_NAME = 'owner_worker_generation');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @ddl = (SELECT IF(COUNT(*) = 0, 'ALTER TABLE `dispatch` ADD COLUMN `lease_expires_at` DATETIME(3) NULL', 'SELECT 1') FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'dispatch' AND COLUMN_NAME = 'lease_expires_at');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @ddl = (SELECT IF(COUNT(*) = 0, 'ALTER TABLE `dispatch` ADD COLUMN `provider_config_snapshot` JSON NULL', 'SELECT 1') FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'dispatch' AND COLUMN_NAME = 'provider_config_snapshot');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @ddl = (SELECT IF(COUNT(*) = 0, 'ALTER TABLE `dispatch` ADD KEY `idx_dispatch_managed_active` (`tenant_id`, `executor_id`, `status`, `lease_expires_at`, `id`)', 'SELECT 1') FROM information_schema.STATISTICS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'dispatch' AND INDEX_NAME = 'idx_dispatch_managed_active');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @ddl = (SELECT IF(COUNT(*) = 0, 'ALTER TABLE `agent_conversation` ADD COLUMN `session_ref` JSON NULL', 'SELECT 1') FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'agent_conversation' AND COLUMN_NAME = 'session_ref');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @ddl = (SELECT IF(COUNT(*) = 0, 'ALTER TABLE `agent_conversation` ADD COLUMN `session_ref_version` INT NULL', 'SELECT 1') FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'agent_conversation' AND COLUMN_NAME = 'session_ref_version');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @ddl = (SELECT IF(COUNT(*) = 0, 'ALTER TABLE `agent_conversation` ADD COLUMN `session_config_revision` BIGINT NULL', 'SELECT 1') FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'agent_conversation' AND COLUMN_NAME = 'session_config_revision');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @ddl = (SELECT IF(COUNT(*) = 0, 'ALTER TABLE `agent_conversation_turn` ADD COLUMN `owner_executor_id` BIGINT NULL', 'SELECT 1') FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'agent_conversation_turn' AND COLUMN_NAME = 'owner_executor_id');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @ddl = (SELECT IF(COUNT(*) = 0, 'ALTER TABLE `agent_conversation_turn` ADD COLUMN `execution_epoch` BIGINT NULL', 'SELECT 1') FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'agent_conversation_turn' AND COLUMN_NAME = 'execution_epoch');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @ddl = (SELECT IF(COUNT(*) = 0, 'ALTER TABLE `agent_conversation_turn` ADD COLUMN `owner_worker_generation` BIGINT NULL', 'SELECT 1') FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'agent_conversation_turn' AND COLUMN_NAME = 'owner_worker_generation');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @ddl = (SELECT IF(COUNT(*) = 0, 'ALTER TABLE `agent_conversation_turn` ADD COLUMN `lease_expires_at` DATETIME(3) NULL', 'SELECT 1') FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'agent_conversation_turn' AND COLUMN_NAME = 'lease_expires_at');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @ddl = (SELECT IF(COUNT(*) = 0, 'ALTER TABLE `agent_conversation_turn` ADD COLUMN `provider_config_snapshot` JSON NULL', 'SELECT 1') FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'agent_conversation_turn' AND COLUMN_NAME = 'provider_config_snapshot');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @ddl = (SELECT IF(COUNT(*) = 0, 'ALTER TABLE `agent_conversation_turn` ADD KEY `idx_turn_managed_active` (`tenant_id`, `owner_executor_id`, `status`, `lease_expires_at`, `id`)', 'SELECT 1') FROM information_schema.STATISTICS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'agent_conversation_turn' AND INDEX_NAME = 'idx_turn_managed_active');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- <<< V135__runtime_instance_foundation.sql

-- >>> V136__wecom_im_channel.sql
-- 企业微信智能机器人（工单 #60652）：新增空间群绑定与持久收件箱。
-- 仅新增表，可重复执行；Bot ID 与长连接 Secret 保存在 platform_im_channel_config 的 WECOM/NOTIFY 行，
-- 不需要回填旧数据。群 ID 按企微协议原样保留大小写，因此使用 utf8mb4_bin 精确匹配。
-- 发布顺序：新代码在缺少本迁移时不会路由企微消息，需先应用本迁移再启用企业微信渠道。

CREATE TABLE IF NOT EXISTS `wecom_robot_binding` (
  `id` BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `tenant_id` BIGINT NOT NULL,
  `platform_config_id` BIGINT UNSIGNED NOT NULL COMMENT 'platform_im_channel_config.id（WECOM/NOTIFY）',
  `group_id` VARCHAR(256) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NOT NULL COMMENT '企微群 chatid，去空白后精确匹配',
  `agent_id` BIGINT NOT NULL COMMENT '关联数字人',
  `route_version` BIGINT NOT NULL DEFAULT 0 COMMENT '群/数字人/启停等路由变化时递增',
  `status` VARCHAR(16) NOT NULL DEFAULT 'ENABLED',
  `last_success_at` DATETIME NULL,
  `last_error` VARCHAR(1024) NULL,
  `creator_id` BIGINT NULL,
  `modifier_id` BIGINT NULL,
  `version` INT NOT NULL DEFAULT 0,
  `gmt_create` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `gmt_modified` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_wecom_group` (`platform_config_id`, `group_id`),
  KEY `idx_wecom_tenant_agent` (`tenant_id`, `agent_id`)
) ENGINE=InnoDB AUTO_INCREMENT=10000 DEFAULT CHARSET=utf8mb4 COMMENT='企业微信群聊绑定';

CREATE TABLE IF NOT EXISTS `wecom_message_inbox` (
  `id` BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `binding_id` BIGINT NOT NULL,
  `tenant_id` BIGINT NOT NULL,
  `agent_id` BIGINT NOT NULL COMMENT '接收时的数字人；绑定变更后不再改路由',
  `platform_config_id` BIGINT UNSIGNED NOT NULL,
  `group_id` VARCHAR(256) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NOT NULL,
  `message_id` VARCHAR(128) NOT NULL COMMENT '企微回调 msgid，用于重复投递去重',
  `payload` MEDIUMTEXT NOT NULL COMMENT '消息正文与发送人 userid',
  `receipt_context` MEDIUMTEXT NULL COMMENT '接收时路由快照 JSON',
  `status` VARCHAR(16) NOT NULL DEFAULT 'PENDING',
  `attempts` INT NOT NULL DEFAULT 0,
  `available_at` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `last_error` VARCHAR(1024) NULL,
  `gmt_create` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_wecom_inbound` (`platform_config_id`, `group_id`, `message_id`),
  KEY `idx_wecom_inbox_poll` (`status`, `available_at`, `id`)
) ENGINE=InnoDB AUTO_INCREMENT=10000 DEFAULT CHARSET=utf8mb4 COMMENT='企业微信持久化收件箱';

-- <<< V136__wecom_im_channel.sql

-- >>> V137__repo_cloud_access_token.sql
SET @ddl = (SELECT IF(COUNT(*) = 0, 'ALTER TABLE repo ADD COLUMN access_token_ref TEXT NULL', 'SELECT 1') FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'repo' AND COLUMN_NAME = 'access_token_ref');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @ddl = (SELECT IF(COUNT(*) = 0, 'ALTER TABLE repo ADD COLUMN access_token_updated_at DATETIME NULL', 'SELECT 1') FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'repo' AND COLUMN_NAME = 'access_token_updated_at');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- <<< V137__repo_cloud_access_token.sql

-- >>> V138__runtime_instance_control.sql
-- P2: bounded encrypted credential state and separate immutable bootstrap release fact.
ALTER TABLE runtime_instance MODIFY COLUMN credential_ref TEXT NULL;
SET @aw_p2_manifest = (SELECT COUNT(*) FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='runtime_instance' AND column_name='bootstrap_manifest');
SET @aw_p2_sql = IF(@aw_p2_manifest=0,'ALTER TABLE runtime_instance ADD COLUMN bootstrap_manifest JSON NULL AFTER credential_ref','SELECT 1');
PREPARE aw_p2_stmt FROM @aw_p2_sql;
EXECUTE aw_p2_stmt;
DEALLOCATE PREPARE aw_p2_stmt;

-- <<< V138__runtime_instance_control.sql

-- >>> V139__wecom_outbound_queue.sql
-- 企业微信跨节点持久出站队列（工单 #60652 返工）：非持有长连接实例的发送先落库，
-- 由当前持有者领取并经唯一 Socket 发出。仅新增表，可重复执行，无存量回填。
-- 发布顺序：先应用本迁移，再发布支持企微的实例；缺表时跨节点发送会失败，钉钉/飞书不受影响。

CREATE TABLE IF NOT EXISTS `wecom_outbound_message` (
  `id` BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `platform_config_id` BIGINT UNSIGNED NOT NULL COMMENT 'platform_im_channel_config.id（WECOM/NOTIFY）',
  `logical_key` VARCHAR(160) NOT NULL COMMENT '稳定逻辑消息键，重试复用同一行',
  `chat_id` VARCHAR(256) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NOT NULL COMMENT '群 chatid 或用户 userid，区分大小写',
  `chat_type` INT NOT NULL COMMENT '1=单聊 2=群聊',
  `content` MEDIUMTEXT NOT NULL,
  `route_version` BIGINT NOT NULL DEFAULT 0 COMMENT '入队时的机器人路由版本，换 Bot ID 后旧行不再发送',
  `status` VARCHAR(16) NOT NULL DEFAULT 'PENDING',
  `attempts` INT NOT NULL DEFAULT 0,
  `request_id` VARCHAR(64) NULL COMMENT '企微回执请求 ID',
  `error_code` VARCHAR(64) NULL COMMENT '分类错误码：CATEGORY:code',
  `available_at` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `gmt_create` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_wecom_outbound_logical` (`platform_config_id`, `logical_key`),
  KEY `idx_wecom_outbound_poll` (`platform_config_id`, `status`, `available_at`, `id`)
) ENGINE=InnoDB AUTO_INCREMENT=10000 DEFAULT CHARSET=utf8mb4 COMMENT='企业微信跨节点持久出站队列';

-- <<< V139__wecom_outbound_queue.sql

-- >>> V140__execution_authority.sql
-- One bounded authority descriptor on each existing business owner, never a parallel ledger.
SET @aw_p3_dispatch = (SELECT COUNT(*) FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='dispatch' AND column_name='execution_authority');
SET @aw_p3_sql = IF(@aw_p3_dispatch=0,'ALTER TABLE dispatch ADD COLUMN execution_authority JSON NULL','SELECT 1');
PREPARE aw_p3_stmt FROM @aw_p3_sql;
EXECUTE aw_p3_stmt;
DEALLOCATE PREPARE aw_p3_stmt;
SET @aw_p3_turn = (SELECT COUNT(*) FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='agent_conversation_turn' AND column_name='execution_authority');
SET @aw_p3_sql = IF(@aw_p3_turn=0,'ALTER TABLE agent_conversation_turn ADD COLUMN execution_authority JSON NULL','SELECT 1');
PREPARE aw_p3_stmt FROM @aw_p3_sql;
EXECUTE aw_p3_stmt;
DEALLOCATE PREPARE aw_p3_stmt;

-- <<< V140__execution_authority.sql

-- >>> V141__managed_external_operation_owner.sql
-- Immutable execution owner and accepted stop evidence on the existing business operation.
SET @aw_p4_owner = (SELECT COUNT(*) FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='delivery_external_operation' AND column_name='managed_owner');
SET @aw_p4_sql = IF(@aw_p4_owner=0,'ALTER TABLE delivery_external_operation ADD COLUMN managed_owner JSON NULL','SELECT 1');
PREPARE aw_p4_stmt FROM @aw_p4_sql;
EXECUTE aw_p4_stmt;
DEALLOCATE PREPARE aw_p4_stmt;

-- <<< V141__managed_external_operation_owner.sql

-- >>> V142__enterprise_sso_login_policy_and_directory.sql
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

-- <<< V142__enterprise_sso_login_policy_and_directory.sql

-- >>> V143__managed_memory_continuations.sql
-- Immutable authority on existing memory business leases; legacy rows remain NULL.
SET @aw_p4_exists = (SELECT COUNT(*) FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='memory_store' AND column_name='maintenance_managed_owner');
SET @aw_p4_sql = IF(@aw_p4_exists=0,'ALTER TABLE memory_store ADD COLUMN maintenance_managed_owner JSON NULL, ALGORITHM=INSTANT','SELECT 1');
PREPARE aw_p4_stmt FROM @aw_p4_sql;
EXECUTE aw_p4_stmt;
DEALLOCATE PREPARE aw_p4_stmt;
SET @aw_p4_exists = (SELECT COUNT(*) FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='memory_import_snapshot' AND column_name='managed_claim_owner');
SET @aw_p4_sql = IF(@aw_p4_exists=0,'ALTER TABLE memory_import_snapshot ADD COLUMN managed_claim_owner JSON NULL, ALGORITHM=INSTANT','SELECT 1');
PREPARE aw_p4_stmt FROM @aw_p4_sql;
EXECUTE aw_p4_stmt;
DEALLOCATE PREPARE aw_p4_stmt;
SET @aw_p4_exists = (SELECT COUNT(*) FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='memory_import_snapshot' AND column_name='managed_claim_dispatch_id');
SET @aw_p4_sql = IF(@aw_p4_exists=0,'ALTER TABLE memory_import_snapshot ADD COLUMN managed_claim_dispatch_id BIGINT UNSIGNED GENERATED ALWAYS AS (CAST(JSON_UNQUOTE(JSON_EXTRACT(managed_claim_owner, _utf8mb4''$.identity.fence.dispatchId'')) AS UNSIGNED)) VIRTUAL, ALGORITHM=INPLACE, LOCK=NONE','SELECT 1');
PREPARE aw_p4_stmt FROM @aw_p4_sql;
EXECUTE aw_p4_stmt;
DEALLOCATE PREPARE aw_p4_stmt;
SET @aw_p4_exists = (SELECT COUNT(*) FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name='memory_import_snapshot' AND index_name='idx_memory_import_managed_claim');
SET @aw_p4_sql = IF(@aw_p4_exists=0,'ALTER TABLE memory_import_snapshot ADD INDEX idx_memory_import_managed_claim(tenant_id,managed_claim_dispatch_id), ALGORITHM=INPLACE, LOCK=NONE','SELECT 1');
PREPARE aw_p4_stmt FROM @aw_p4_sql;
EXECUTE aw_p4_stmt;
DEALLOCATE PREPARE aw_p4_stmt;

-- <<< V143__managed_memory_continuations.sql

-- >>> V144__prd_design_publication.sql
CREATE TABLE IF NOT EXISTS prd_design_publication (
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  workspace_id BIGINT UNSIGNED NOT NULL,
  workitem_id BIGINT UNSIGNED NOT NULL,
  agent_id BIGINT UNSIGNED NOT NULL,
  creator_id BIGINT UNSIGNED NOT NULL,
  request_id VARCHAR(100) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  mode VARCHAR(16) NOT NULL,
  expected_artifact_id BIGINT UNSIGNED NULL,
  publication_id BIGINT UNSIGNED NULL,
  version_no INT UNSIGNED NOT NULL,
  version_id BIGINT UNSIGNED NOT NULL,
  design_digest CHAR(64) NOT NULL,
  markdown MEDIUMTEXT NOT NULL,
  conversation_id BIGINT UNSIGNED NOT NULL,
  executor_id BIGINT UNSIGNED NOT NULL,
  source_key VARCHAR(64) NOT NULL,
  repo_id BIGINT UNSIGNED NOT NULL,
  repo_url VARCHAR(1024) NOT NULL,
  route VARCHAR(2048) NOT NULL,
  runtime_revision BIGINT NULL,
  upload_ref VARCHAR(512) NOT NULL,
  oss_ref VARCHAR(512) NULL,
  commit_sha VARCHAR(64) NULL,
  sha256 CHAR(64) NULL,
  archive_size BIGINT NULL,
  status VARCHAR(16) NOT NULL,
  error_key VARCHAR(48) NULL,
  locked TINYINT(1) NOT NULL DEFAULT 0,
  published_at DATETIME(3) NULL,
  deadline DATETIME(3) NOT NULL,
  next_check DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (id),
  UNIQUE KEY uk_prd_publication_request (workspace_id, workitem_id, creator_id, request_id),
  KEY idx_prd_publication_agent (workspace_id, workitem_id, agent_id, id),
  KEY idx_prd_publication_source (workspace_id, conversation_id, source_key, id),
  KEY idx_prd_publication_pending (status, next_check)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS prd_design_handoff_publication (
  review_id BIGINT UNSIGNED NOT NULL,
  artifact_id BIGINT UNSIGNED NOT NULL,
  PRIMARY KEY (review_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS prd_publication_source_check (
  artifact_id BIGINT UNSIGNED NOT NULL PRIMARY KEY,
  checked_turn BIGINT NOT NULL,
  checked_attempt INT NOT NULL,
  clean TINYINT NOT NULL,
  request_turn BIGINT NULL,
  request_attempt INT NULL,
  check_id CHAR(32) NULL,
  retry_at DATETIME(3) NOT NULL
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- <<< V144__prd_design_publication.sql

-- >>> V145__enterprise_email_projection.sql
-- 企业多身份源 SSO v0.25：企业邮箱投影与本地密码找回邮箱隔离（工单 #70485）
--   user.enterprise_email  IdP/目录维护的企业联系邮箱（只用于企业会话展示）
-- 本地 email / verified_email / verified_at 等仍代表本地密码登录与密码找回依据；
-- SSO 与目录同步只写企业投影，不覆盖本地恢复邮箱、不代验、不签发本地验证状态。
-- 存量数据不回填：缺少来源证据的历史邮箱保持原值与语义，不猜测、不批量改写。
-- 重复执行安全：加列先查 information_schema。不会自动执行迁移：先迁移、再发布。

SET @ddl = (
  SELECT IF(COUNT(*) = 0,
    'ALTER TABLE `user` ADD COLUMN `enterprise_email` VARCHAR(128) DEFAULT NULL COMMENT ''IdP/目录维护的企业邮箱投影；本地密码找回仍使用 email/verified_email'' AFTER `first_verified_at`',
    'SELECT 1')
  FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'user' AND COLUMN_NAME = 'enterprise_email'
);
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- <<< V145__enterprise_email_projection.sql

-- >>> V146__managed_result_origin.sql
-- Result provenance belongs to the existing durable decision, never the public ACK payload.
SET @aw_p4_exists = (SELECT COUNT(*) FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='dispatch_result_decision' AND column_name='managed_origin');
SET @aw_p4_sql = IF(@aw_p4_exists=0,'ALTER TABLE dispatch_result_decision ADD COLUMN managed_origin JSON NULL','SELECT 1');
PREPARE aw_p4_stmt FROM @aw_p4_sql;
EXECUTE aw_p4_stmt;
DEALLOCATE PREPARE aw_p4_stmt;

-- <<< V146__managed_result_origin.sql

-- >>> V147__prd_comment_publication.sql
CREATE TABLE IF NOT EXISTS prd_review_comment_publication (
  comment_id BIGINT UNSIGNED NOT NULL PRIMARY KEY,
  publication_id BIGINT UNSIGNED NOT NULL,
  artifact_id BIGINT UNSIGNED NOT NULL
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- <<< V147__prd_comment_publication.sql

-- >>> V148__workitem_quick_decision.sql
CREATE TABLE IF NOT EXISTS `workitem_quick_decision` (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  tenant_id BIGINT NOT NULL,
  workitem_id BIGINT NOT NULL,
  subject_key VARCHAR(100) NOT NULL,
  revision INT NOT NULL DEFAULT 1,
  generation_id CHAR(36) NOT NULL,
  agent_id BIGINT,
  prompt MEDIUMTEXT NOT NULL,
  actor_id BIGINT,
  chosen_action VARCHAR(16),
  chosen_option INT,
  instruction TEXT,
  applied_at DATETIME(3),
  question TEXT,
  options_json TEXT,
  state VARCHAR(16) NOT NULL,
  next_poll DATETIME(3) NOT NULL,
  created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  UNIQUE KEY uk_quick_decision_subject (tenant_id,workitem_id,subject_key),
  KEY idx_quick_decision_jobs (state,next_poll)
) ENGINE=InnoDB AUTO_INCREMENT=10000 DEFAULT CHARSET=utf8mb4;

-- <<< V148__workitem_quick_decision.sql

-- >>> V149__im_channel_robot_settings.sql
-- 消息渠道统一机器人配置（工单 #70504）：渠道级机器人模式与飞书事件订阅方式。
-- 全新库使用 docs/autowonder-schema.sql；旧库执行一次本迁移。
-- 兼容规则：无显式模式的飞书/钉钉按 SPLIT 读取；飞书渠道级订阅方式继承原 GROUP_CHAT
-- 行（没有群聊行或值为空时为 HTTP），旧 NOTIFY 行的数据库默认值不覆盖旧群聊长连接。
-- 本迁移不改动 platform_im_channel_config 的任何行、ID、密文或绑定。

CREATE TABLE IF NOT EXISTS `platform_im_channel_settings` (
  `provider`          VARCHAR(32) NOT NULL COMMENT 'IM provider canonical key',
  `robot_mode`        VARCHAR(16) NOT NULL DEFAULT 'SPLIT' COMMENT 'COMBINED 合一 / SPLIT 拆分',
  `subscription_mode` VARCHAR(16) NOT NULL DEFAULT 'HTTP' COMMENT '飞书渠道级事件订阅方式：HTTP / LONG_CONNECTION',
  `version`           INT         NOT NULL DEFAULT 0 COMMENT '渠道配置统一版本',
  `gmt_create`        DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  `gmt_modified`      DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  PRIMARY KEY (`provider`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='平台 IM 渠道级机器人模式与订阅方式';

INSERT IGNORE INTO `platform_im_channel_settings`
  (`provider`, `robot_mode`, `subscription_mode`, `version`)
VALUES
  ('FEISHU', 'SPLIT', 'HTTP', 0),
  ('DINGTALK', 'SPLIT', 'HTTP', 0);

UPDATE `platform_im_channel_settings`
SET `subscription_mode` = 'LONG_CONNECTION'
WHERE `provider` = 'FEISHU'
  AND `version` = 0
  AND `subscription_mode` = 'HTTP'
  AND EXISTS (
    SELECT 1 FROM `platform_im_channel_config` c
    WHERE c.`provider` = 'FEISHU'
      AND c.`purpose` = 'GROUP_CHAT'
      AND c.`is_deleted` = 0
      AND c.`subscription_mode` = 'LONG_CONNECTION'
  );

-- <<< V149__im_channel_robot_settings.sql

-- >>> V150__managed_requirement_reference_index.sql
-- Full VARCHAR(512) utf8mb4 reference plus tenant uses <=2056 key bytes under InnoDB's 3072-byte limit.
SET @aw_p4_exists = (SELECT COUNT(*) FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name='artifact' AND index_name='idx_artifact_tenant_oss_ref');
SET @aw_p4_sql = IF(@aw_p4_exists=0,'ALTER TABLE artifact ADD INDEX idx_artifact_tenant_oss_ref(tenant_id,oss_ref)','SELECT 1');
PREPARE aw_p4_stmt FROM @aw_p4_sql;
EXECUTE aw_p4_stmt;
DEALLOCATE PREPARE aw_p4_stmt;

-- <<< V150__managed_requirement_reference_index.sql

-- >>> V151__sdlc_version_history.sql
-- SDLC 流程版本记录（工单 #70493）。
-- 背景：sdlc.version 仅用于乐观锁计数，sdlc_step 只保留当前有效行，配置改动无法追溯与回退。
-- 变更类型：新增表。
-- 影响对象：sdlc_version。
-- 兼容性：纯新增表，不改现有表结构，存量流程在首次内容变更时补记 BASELINE 版本。
-- 发布顺序：先执行本迁移，再发布服务端（未迁移时版本接口报数据库错误）。
-- 幂等：CREATE TABLE IF NOT EXISTS，可重复执行。

CREATE TABLE IF NOT EXISTS `sdlc_version` (
  `id`                 BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `tenant_id`          BIGINT UNSIGNED NOT NULL COMMENT '工作空间 ID，与 sdlc.tenant_id 一致',
  `sdlc_id`            BIGINT UNSIGNED NOT NULL COMMENT '所属 SDLC 流程 ID',
  `version_no`         INT NOT NULL COMMENT '流程内递增的内容版本号，从 1 开始',
  `status_at_capture`  VARCHAR(16) NOT NULL COMMENT '快照生成时的流程状态：DRAFT/ENABLED/DISABLED',
  `change_type`        VARCHAR(32) NOT NULL COMMENT 'CREATE/BASELINE/UPDATE_INFO/ADD_STEP/UPDATE_STEP/DELETE_STEP/REORDER_STEPS/ROLLBACK',
  `change_summary`     VARCHAR(512) DEFAULT NULL COMMENT '服务端自动生成的变更摘要',
  `content_hash`       CHAR(64) NOT NULL COMMENT 'configuration_json 的 SHA-256，用于无变化去重',
  `configuration_json` MEDIUMTEXT NOT NULL COMMENT '基础信息 + 全量步骤快照（不含数据库主键）',
  `creator_id`         BIGINT UNSIGNED DEFAULT NULL COMMENT '触发本次变更的用户 ID',
  `gmt_create`         DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  `gmt_modified`       DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  `is_deleted`         TINYINT(1) NOT NULL DEFAULT 0,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_sdlc_version` (`tenant_id`, `sdlc_id`, `version_no`),
  KEY `idx_sdlc_version_list` (`tenant_id`, `sdlc_id`, `version_no`)
) ENGINE=InnoDB AUTO_INCREMENT=10000 DEFAULT CHARSET=utf8mb4 COMMENT='SDLC 流程配置版本快照';

-- <<< V151__sdlc_version_history.sql

-- >>> V152__im_channel_explicit_saved_and_rebind.sql
-- 消息渠道统一机器人配置返工（工单 #70504）：显式迁移标记与共享绑定需重绑标记。
-- 全新库使用 docs/autowonder-schema.sql；旧库执行一次本迁移。
-- explicit_saved：渠道是否已通过统一配置入口显式保存；仅该标记（或 COMBINED 模式）阻止旧单用途写入，
--   未显式迁移的存量配置继续走原入口加锁逻辑。
-- needs_rebind：群聊应用身份变更后，引用该平台配置的共享群聊绑定需在空间侧重新确认；
--   标记期间禁止投递，空间管理员重新保存绑定后清零。不删除绑定或历史。
-- 本迁移不改动 platform_im_channel_config 的任何行、ID、密文或绑定数据。
-- 重复执行安全：加列先查 information_schema（MySQL 不支持 ADD COLUMN IF NOT EXISTS）。

SET @ddl = (
  SELECT IF(COUNT(*) = 0,
    'ALTER TABLE `platform_im_channel_settings` ADD COLUMN `explicit_saved` TINYINT NOT NULL DEFAULT 0 COMMENT ''是否已通过统一配置入口显式保存''',
    'SELECT 1')
  FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = DATABASE()
    AND TABLE_NAME = 'platform_im_channel_settings'
    AND COLUMN_NAME = 'explicit_saved'
);
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @ddl = (
  SELECT IF(COUNT(*) = 0,
    'ALTER TABLE `feishu_robot_binding` ADD COLUMN `needs_rebind` TINYINT NOT NULL DEFAULT 0 COMMENT ''共享绑定需在空间侧重新确认''',
    'SELECT 1')
  FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = DATABASE()
    AND TABLE_NAME = 'feishu_robot_binding'
    AND COLUMN_NAME = 'needs_rebind'
);
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @ddl = (
  SELECT IF(COUNT(*) = 0,
    'ALTER TABLE `dingtalk_robot_binding` ADD COLUMN `needs_rebind` TINYINT NOT NULL DEFAULT 0 COMMENT ''共享绑定需在空间侧重新确认''',
    'SELECT 1')
  FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = DATABASE()
    AND TABLE_NAME = 'dingtalk_robot_binding'
    AND COLUMN_NAME = 'needs_rebind'
);
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- <<< V152__im_channel_explicit_saved_and_rebind.sql

-- >>> V153__managed_debug_storage.sql
-- Existing debug row retains logical object_key; only managed physical publication metadata is additive.
SET @aw_p4_exists=(SELECT COUNT(*) FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='debug_log' AND column_name='managed_storage');
SET @aw_p4_sql=IF(@aw_p4_exists=0,'ALTER TABLE debug_log ADD COLUMN managed_storage JSON NULL COMMENT ''managed origin and private storage references''','SELECT 1');
PREPARE aw_p4_stmt FROM @aw_p4_sql;
EXECUTE aw_p4_stmt;
DEALLOCATE PREPARE aw_p4_stmt;

-- <<< V153__managed_debug_storage.sql

-- >>> V154__enterprise_identity_protocol_and_reset_generation.sql
-- Additive, repeatable upgrade preserving existing IDs, callbacks and secrets.
SET @ddl = (SELECT IF(COUNT(*) = 0,
 'ALTER TABLE federation_connection ADD COLUMN protocol_config TEXT NULL', 'SELECT 1')
 FROM information_schema.COLUMNS
 WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'federation_connection' AND COLUMN_NAME = 'protocol_config');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;
SET @ddl = (SELECT IF(COUNT(*) = 0,
 'ALTER TABLE platform_auth_config ADD COLUMN password_reset_generation BIGINT NOT NULL DEFAULT 0', 'SELECT 1')
 FROM information_schema.COLUMNS
 WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'platform_auth_config' AND COLUMN_NAME = 'password_reset_generation');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @ddl = (SELECT IF(COUNT(*) = 0,
 'ALTER TABLE federation_connection ADD COLUMN version BIGINT NOT NULL DEFAULT 0', 'SELECT 1')
 FROM information_schema.COLUMNS
 WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'federation_connection' AND COLUMN_NAME = 'version');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @ddl = (SELECT IF(COUNT(*) = 0,
 'ALTER TABLE platform_auth_config ADD COLUMN version BIGINT NOT NULL DEFAULT 0', 'SELECT 1')
 FROM information_schema.COLUMNS
 WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'platform_auth_config' AND COLUMN_NAME = 'version');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @ddl = (SELECT IF(DATA_TYPE IN ('mediumtext', 'longtext'), 'SELECT 1',
 'ALTER TABLE federation_connection MODIFY COLUMN client_secret MEDIUMTEXT NULL COMMENT ''客户端密钥密文（SecretCrypto 加密后落库）''')
 FROM information_schema.COLUMNS
 WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'federation_connection' AND COLUMN_NAME = 'client_secret');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @ddl = (SELECT IF(COUNT(*) = 0,
 'ALTER TABLE federation_connection ADD COLUMN authentication_version BIGINT NOT NULL DEFAULT 0', 'SELECT 1')
 FROM information_schema.COLUMNS
 WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'federation_connection' AND COLUMN_NAME = 'authentication_version');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @ddl = (SELECT IF(COUNT(*) = 0,
 'ALTER TABLE federation_connection ADD COLUMN tested_version BIGINT DEFAULT 0', 'SELECT 1')
 FROM information_schema.COLUMNS
 WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'federation_connection' AND COLUMN_NAME = 'tested_version');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @ddl = (SELECT IF(COUNT(*) = 0,
 'ALTER TABLE federation_connection ADD COLUMN verification_required TINYINT NOT NULL DEFAULT 0', 'SELECT 1')
 FROM information_schema.COLUMNS
 WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'federation_connection' AND COLUMN_NAME = 'verification_required');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

CREATE TABLE IF NOT EXISTS `federation_connection_audit` (
 id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT PRIMARY KEY,
 connection_id BIGINT NOT NULL,
 actor_id BIGINT DEFAULT NULL,
 action VARCHAR(64) NOT NULL,
 authentication_version BIGINT NOT NULL,
 gmt_create DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
 KEY idx_federation_audit_connection(connection_id,gmt_create)
) ENGINE=InnoDB AUTO_INCREMENT=10000 DEFAULT CHARSET=utf8mb4;

-- <<< V154__enterprise_identity_protocol_and_reset_generation.sql

-- >>> V155__managed_conversation_receipt.sql
SET @aw_p4_exists=(SELECT COUNT(*) FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='agent_conversation_turn' AND column_name='managed_receipt');
SET @aw_p4_sql=IF(@aw_p4_exists=0,'ALTER TABLE agent_conversation_turn ADD COLUMN managed_receipt JSON NULL COMMENT ''managed terminal receipt origin and digest''','SELECT 1');
PREPARE aw_p4_stmt FROM @aw_p4_sql;
EXECUTE aw_p4_stmt;
DEALLOCATE PREPARE aw_p4_stmt;

SET @aw_p4_exists=(SELECT COUNT(*) FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='agent_conversation_turn_event' AND column_name='managed_origin_sha256');
SET @aw_p4_sql=IF(@aw_p4_exists=0,'ALTER TABLE agent_conversation_turn_event ADD COLUMN managed_origin_sha256 CHAR(64) NULL COMMENT ''original managed admission capsule digest''','SELECT 1');
PREPARE aw_p4_stmt FROM @aw_p4_sql;
EXECUTE aw_p4_stmt;
DEALLOCATE PREPARE aw_p4_stmt;

SET @aw_p4_exists=(SELECT COUNT(*) FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='agent_conversation_elicitation' AND column_name='managed_origin_sha256');
SET @aw_p4_sql=IF(@aw_p4_exists=0,'ALTER TABLE agent_conversation_elicitation ADD COLUMN managed_origin_sha256 CHAR(64) NULL COMMENT ''original managed admission capsule digest''','SELECT 1');
PREPARE aw_p4_stmt FROM @aw_p4_sql;
EXECUTE aw_p4_stmt;
DEALLOCATE PREPARE aw_p4_stmt;

-- <<< V155__managed_conversation_receipt.sql

-- >>> V156__workspace_autopilot.sql
-- Workspace-level Slot Autopilot configuration, workitem guards, and audit logs.
CREATE TABLE IF NOT EXISTS `workspace_autopilot_config` (
  `tenant_id` BIGINT NOT NULL COMMENT '工作空间 ID',
  `enabled` TINYINT(1) NOT NULL DEFAULT 0 COMMENT '是否启用后台自动调度',
  `mode` VARCHAR(16) NOT NULL DEFAULT 'DRY_RUN' COMMENT 'DRY_RUN / LIVE',
  `poll_interval_seconds` INT NOT NULL DEFAULT 20 COMMENT '调度周期（秒）',
  `max_dispatches_per_tick` INT NOT NULL DEFAULT 3 COMMENT '单轮最大自动派发数',
  `cooldown_seconds` INT NOT NULL DEFAULT 180 COMMENT '同工单连续自动派发冷却时间（秒）',
  `circuit_breaker_limit` INT NOT NULL DEFAULT 3 COMMENT '同工单连续自动推进熔断阈值',
  `auto_prepare_idle_cards` TINYINT(1) NOT NULL DEFAULT 1 COMMENT '是否受控预热待生成决策卡',
  `max_prepares_per_tick` INT NOT NULL DEFAULT 3 COMMENT '单轮最大决策卡预热数',
  `monitored_executor_ids_json` TEXT DEFAULT NULL COMMENT '纳管执行器 ID 列表 JSON',
  `auto_start_new_executor_ids_json` TEXT DEFAULT NULL COMMENT '允许接新单（NEW）的执行器 ID 列表 JSON',
  `scope_json` MEDIUMTEXT DEFAULT NULL COMMENT '工单调度范围配置 JSON',
  `operator_user_id` BIGINT DEFAULT NULL COMMENT '最近开启/授权自动调度的空间成员 ID',
  `updated_by` BIGINT DEFAULT NULL COMMENT '最近修改配置的用户 ID',
  `last_tick_at` DATETIME(3) DEFAULT NULL COMMENT '最近一次调度执行时间',
  `last_tick_summary_json` TEXT DEFAULT NULL COMMENT '最近一次调度摘要 JSON',
  `gmt_create` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  `gmt_modified` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  PRIMARY KEY (`tenant_id`),
  KEY `idx_autopilot_config_enabled` (`enabled`, `last_tick_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='空间级执行器槽位自动调度配置';

CREATE TABLE IF NOT EXISTS `workspace_autopilot_guard` (
  `tenant_id` BIGINT NOT NULL COMMENT '工作空间 ID',
  `workitem_id` BIGINT NOT NULL COMMENT '工单 ID',
  `muted` TINYINT(1) NOT NULL DEFAULT 0 COMMENT '是否静音（移出待人类处理队列且不自动推进）',
  `mute_reason` VARCHAR(512) DEFAULT NULL COMMENT '静音原因',
  `muted_by` BIGINT DEFAULT NULL COMMENT '静音操作人 ID',
  `last_auto_dispatch_at` DATETIME(3) DEFAULT NULL COMMENT '最近一次自动派发时间',
  `last_auto_version` INT DEFAULT NULL COMMENT '最近一次自动派发时的工单版本',
  `last_decision_id` BIGINT DEFAULT NULL COMMENT '最近一次自动派发对应的决策卡 ID',
  `consecutive_auto_count` INT NOT NULL DEFAULT 0 COMMENT '连续自动派发计数',
  `circuit_broken` TINYINT(1) NOT NULL DEFAULT 0 COMMENT '是否已触发防空跑熔断',
  `failed_retry_count` INT NOT NULL DEFAULT 0 COMMENT '连续异常重试计数',
  `gmt_create` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  `gmt_modified` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  PRIMARY KEY (`tenant_id`, `workitem_id`),
  KEY `idx_autopilot_guard_muted` (`tenant_id`, `muted`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='自动调度工单级防空跑保护与静音状态';

CREATE TABLE IF NOT EXISTS `workspace_autopilot_audit` (
  `id` BIGINT NOT NULL AUTO_INCREMENT,
  `tenant_id` BIGINT NOT NULL COMMENT '工作空间 ID',
  `workitem_id` BIGINT DEFAULT NULL COMMENT '工单 ID',
  `workitem_title` VARCHAR(512) DEFAULT NULL COMMENT '工单标题快照',
  `executor_id` BIGINT DEFAULT NULL COMMENT '执行器 ID',
  `executor_name` VARCHAR(255) DEFAULT NULL COMMENT '执行器名称快照',
  `agent_id` BIGINT DEFAULT NULL COMMENT '数字员工 ID',
  `agent_name` VARCHAR(255) DEFAULT NULL COMMENT '数字员工名称快照',
  `actor_user_id` BIGINT DEFAULT NULL COMMENT '操作人/授权人用户 ID',
  `event_type` VARCHAR(64) NOT NULL COMMENT '事件类型',
  `summary` VARCHAR(1000) NOT NULL COMMENT '人类可读摘要',
  `details_json` TEXT DEFAULT NULL COMMENT '结构化扩展详情 JSON',
  `created_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (`id`),
  KEY `idx_autopilot_audit_tenant_time` (`tenant_id`, `created_at` DESC),
  KEY `idx_autopilot_audit_workitem` (`tenant_id`, `workitem_id`, `id` DESC)
) ENGINE=InnoDB AUTO_INCREMENT=10000 DEFAULT CHARSET=utf8mb4 COMMENT='自动调度与人工拍板审计流水';

-- <<< V156__workspace_autopilot.sql

-- >>> V157__enterprise_directory_runtime.sql
-- 企业目录生产写入：配置版本与历史、独立生命周期、完整快照缺失确认。
-- 仅新增独立结构，不改现存身份、用户状态、邮箱验证或登录连接。
CREATE TABLE IF NOT EXISTS `directory_configuration` (
 source_id BIGINT NOT NULL PRIMARY KEY,
 version BIGINT NOT NULL DEFAULT 1,
 checked_version BIGINT DEFAULT NULL,
 config_json MEDIUMTEXT NOT NULL,
 mappings_json MEDIUMTEXT NOT NULL,
 credential_ref MEDIUMTEXT DEFAULT NULL
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS `directory_configuration_history` (
 source_id BIGINT NOT NULL,
 version BIGINT NOT NULL,
 config_json MEDIUMTEXT NOT NULL,
 mappings_json MEDIUMTEXT NOT NULL,
 created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
 PRIMARY KEY(source_id,version)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS `directory_lifecycle_authority` (
 id TINYINT NOT NULL PRIMARY KEY,
 source_id BIGINT DEFAULT NULL
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
INSERT IGNORE INTO directory_lifecycle_authority(id,source_id) VALUES(1,NULL);
CREATE TABLE IF NOT EXISTS `directory_user_suspension` (
 source_id BIGINT NOT NULL,
 user_id BIGINT NOT NULL,
 active TINYINT NOT NULL DEFAULT 0,
 revoked_at DATETIME(3) NOT NULL,
 PRIMARY KEY(source_id,user_id),
 KEY idx_directory_suspension_user(user_id,active)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS `directory_missing_object` (
 source_id BIGINT NOT NULL,
 object_type VARCHAR(16) NOT NULL,
 external_id VARCHAR(255) NOT NULL,
 misses INT NOT NULL DEFAULT 0,
 PRIMARY KEY(source_id,object_type,external_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS `directory_role_rule` (
 id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
 source_id BIGINT NOT NULL,
 node_type VARCHAR(16) NOT NULL,
 node_external_id VARCHAR(255) NOT NULL,
 include_descendants TINYINT NOT NULL DEFAULT 0,
 workspace_id BIGINT NOT NULL,
 role_id BIGINT NOT NULL,
 priority INT NOT NULL DEFAULT 0,
 operator_id BIGINT NOT NULL,
 KEY idx_directory_role_rule_source(source_id)
) ENGINE=InnoDB AUTO_INCREMENT=10000 DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS `directory_role_contribution` (
 source_id BIGINT NOT NULL,
 user_id BIGINT NOT NULL,
 workspace_id BIGINT NOT NULL,
 role_id BIGINT NOT NULL,
 priority INT NOT NULL,
 PRIMARY KEY(source_id,user_id,workspace_id,role_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS `directory_role_projection` (
 source_id BIGINT NOT NULL,
 workspace_id BIGINT NOT NULL,
 user_id BIGINT NOT NULL,
 role_id BIGINT NOT NULL,
 member_modified_at DATETIME(3) NOT NULL,
 PRIMARY KEY(workspace_id,user_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS `directory_publish_proposal` (
 id VARCHAR(36) NOT NULL PRIMARY KEY,
 source_id BIGINT NOT NULL,
 version BIGINT NOT NULL,
 status VARCHAR(32) NOT NULL,
 payload_json MEDIUMTEXT NOT NULL,
 fingerprint VARCHAR(64) NOT NULL,
 stats_json TEXT NOT NULL,
 created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
 reviewed_by BIGINT DEFAULT NULL,
 reviewed_at DATETIME(3) DEFAULT NULL,
 KEY idx_directory_proposal_source(source_id,created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS `directory_sync_lease` (
 source_id BIGINT NOT NULL PRIMARY KEY,
 owner VARCHAR(36) DEFAULT NULL,
 expires_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS `directory_attribute_value` (
 source_id BIGINT NOT NULL,
 user_id BIGINT NOT NULL,
 target VARCHAR(32) NOT NULL,
 value TEXT NOT NULL,
 priority INT NOT NULL DEFAULT 0,
 PRIMARY KEY(source_id,user_id,target)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS `directory_attribute_projection` (
 source_id BIGINT NOT NULL,
 user_id BIGINT NOT NULL,
 target VARCHAR(32) NOT NULL,
 value TEXT NOT NULL,
 priority INT NOT NULL DEFAULT 0,
 PRIMARY KEY(user_id,target)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS `directory_conflict` (
 source_id BIGINT NOT NULL,
 user_id BIGINT NOT NULL,
 target VARCHAR(32) NOT NULL,
 category VARCHAR(32) NOT NULL,
 status VARCHAR(16) NOT NULL,
 gmt_modified DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
 PRIMARY KEY(source_id,user_id,target)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS `directory_audit` (
 id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
 source_id BIGINT NOT NULL,
 user_id BIGINT DEFAULT NULL,
 run_id BIGINT DEFAULT NULL,
 config_version BIGINT DEFAULT NULL,
 event_type VARCHAR(64) NOT NULL,
 target VARCHAR(64) DEFAULT NULL,
 old_value VARCHAR(512) DEFAULT NULL,
 new_value VARCHAR(512) DEFAULT NULL,
 category VARCHAR(64) DEFAULT NULL,
 operator_id BIGINT DEFAULT NULL,
 created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
 KEY idx_directory_audit_source(source_id,id)
) ENGINE=InnoDB AUTO_INCREMENT=10000 DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS `directory_schema` (
 source_id BIGINT NOT NULL PRIMARY KEY,
 config_version BIGINT NOT NULL,
 schema_json MEDIUMTEXT NOT NULL,
 checked_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS `directory_event_credential` (
 source_id BIGINT NOT NULL PRIMARY KEY,
 version BIGINT NOT NULL,
 token_ref MEDIUMTEXT NOT NULL,
 encrypt_key_ref MEDIUMTEXT NOT NULL
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS `directory_event` (
 id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
 source_id BIGINT NOT NULL,
 credential_version BIGINT NOT NULL,
 event_id VARCHAR(255) NOT NULL,
 event_type VARCHAR(64) NOT NULL,
 external_id VARCHAR(255) DEFAULT NULL,
 status VARCHAR(32) NOT NULL,
 attempts INT NOT NULL DEFAULT 0,
 next_attempt_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
 created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
 UNIQUE KEY uk_directory_event(source_id,event_id),
 KEY idx_directory_event_pending(status,next_attempt_at)
) ENGINE=InnoDB AUTO_INCREMENT=10000 DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS `directory_stage_session` (
 source_id BIGINT NOT NULL PRIMARY KEY,
 config_version BIGINT NOT NULL,
 generation VARCHAR(36) NOT NULL,
 status VARCHAR(16) NOT NULL,
 bytes_staged BIGINT NOT NULL DEFAULT 0,
 expires_at DATETIME(3) NOT NULL,
 UNIQUE KEY uk_directory_stage_generation(generation)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS `directory_stage_page` (
 generation VARCHAR(36) NOT NULL,
 request_key VARCHAR(64) NOT NULL,
 response_json MEDIUMTEXT NOT NULL,
 created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
 PRIMARY KEY(generation,request_key)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS `directory_sync_cursor` (
 source_id BIGINT NOT NULL PRIMARY KEY,
 config_version BIGINT NOT NULL,
 cursor_json TEXT NOT NULL,
 last_full_at DATETIME(3) DEFAULT NULL
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS `directory_scim_username` (
 source_id BIGINT NOT NULL,
 normalized_name VARCHAR(255) COLLATE utf8mb4_bin NOT NULL,
 resource_id VARCHAR(255) COLLATE utf8mb4_bin NOT NULL,
 PRIMARY KEY(source_id,normalized_name),
 UNIQUE KEY uk_directory_scim_resource(source_id,resource_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
INSERT IGNORE INTO directory_scim_username(source_id,normalized_name,resource_id)
 SELECT o.source_id,LOWER(JSON_UNQUOTE(JSON_EXTRACT(IF(JSON_VALID(o.attributes_json),o.attributes_json,'{}'),'$.userName'))),o.external_id
 FROM directory_object o JOIN directory_source s ON s.id=o.source_id
 WHERE s.source_type='SCIM' AND o.object_type='USER'
 AND JSON_EXTRACT(IF(JSON_VALID(o.attributes_json),o.attributes_json,'{}'),'$._deleted') IS NULL
 AND JSON_UNQUOTE(JSON_EXTRACT(IF(JSON_VALID(o.attributes_json),o.attributes_json,'{}'),'$.userName')) IS NOT NULL;
-- 稳定主体按协议区分大小写，不能使用数据库默认不区分大小写比较。
ALTER TABLE directory_object MODIFY external_id VARCHAR(255) COLLATE utf8mb4_bin NOT NULL,
 MODIFY parent_external_id VARCHAR(255) COLLATE utf8mb4_bin DEFAULT NULL;
ALTER TABLE directory_user_link MODIFY external_id VARCHAR(255) COLLATE utf8mb4_bin NOT NULL;
ALTER TABLE directory_relation MODIFY owner_external_id VARCHAR(255) COLLATE utf8mb4_bin NOT NULL,
 MODIFY target_external_id VARCHAR(255) COLLATE utf8mb4_bin NOT NULL;
SET @ddl = (SELECT IF(COUNT(*)=0,
 'ALTER TABLE directory_source ADD UNIQUE KEY uk_directory_source_connection(connection_id)',
 'SELECT 1') FROM information_schema.statistics WHERE table_schema=DATABASE()
 AND table_name='directory_source' AND index_name='uk_directory_source_connection');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;
CREATE TABLE IF NOT EXISTS `directory_reference_conflict` (
 source_id BIGINT NOT NULL,
 owner_external_id VARCHAR(255) COLLATE utf8mb4_bin NOT NULL,
 target_external_id VARCHAR(255) COLLATE utf8mb4_bin NOT NULL,
 relation_type VARCHAR(32) NOT NULL,
 config_version BIGINT NOT NULL,
 status VARCHAR(16) NOT NULL,
 PRIMARY KEY(source_id,owner_external_id,target_external_id,relation_type)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS `directory_login_subject` (
 source_id BIGINT NOT NULL,
 connection_id BIGINT NOT NULL,
 issuer TEXT NOT NULL,
 issuer_hash CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 subject TEXT NOT NULL,
 subject_hash CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 user_external_id VARCHAR(255) COLLATE utf8mb4_bin NOT NULL,
 config_version BIGINT NOT NULL,
 PRIMARY KEY(connection_id,issuer_hash,subject_hash),
 UNIQUE KEY uk_directory_login_object(source_id,user_external_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS `directory_schedule_state` (
 source_id BIGINT NOT NULL PRIMARY KEY,
 last_attempt_at DATETIME(3) NOT NULL,
 next_attempt_at DATETIME(3) DEFAULT NULL,
 consecutive_failures INT NOT NULL DEFAULT 0,
 last_status VARCHAR(32) NOT NULL
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- <<< V157__enterprise_directory_runtime.sql

-- >>> V158__provider_binding_identity.sql
-- Immutable provider/account/environment identity, separate from mutable launch options.
-- NULL historical identities remain unknown; never backfill from current defaults.
SET @ddl = (SELECT IF(COUNT(*) = 0, 'ALTER TABLE `executor` ADD COLUMN `provider_identity` JSON NULL', 'SELECT 1') FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'executor' AND COLUMN_NAME = 'provider_identity');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- <<< V158__provider_binding_identity.sql

-- >>> V159__enterprise_identity_display_username.sql
-- 企业用户名仅用于管理展示；认证绑定仍使用 provider_id / issuer / subject。
-- 不改写 user.username、本地 email 或邮箱验证/密码找回依据。
-- 历史目录用户名从已保存的目录属性读取；其他旧身份等待下次成功登录补齐。
-- 先执行迁移再发布；重复执行安全，不按邮箱或用户名合并身份。
SET @ddl = (
  SELECT IF(COUNT(*) = 0,
    'ALTER TABLE `federated_identity` ADD COLUMN `external_username` VARCHAR(256) DEFAULT NULL COMMENT ''最近一次登录同步的 IdP 用户名，仅展示，不参与认证匹配'' AFTER `display_name`',
    'SELECT 1')
  FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'federated_identity' AND COLUMN_NAME = 'external_username'
);
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- <<< V159__enterprise_identity_display_username.sql

-- >>> V160__runtime_repair_release_lookup.sql
-- R4b: retain existing operation/receipt facts; bound current committed-release lookup.
SET @ddl = (SELECT IF(COUNT(*) = 0, 'ALTER TABLE `runtime_instance_operation` ADD KEY `idx_runtime_repair_release` (`workspace_id`, `runtime_instance_id`, `operation_type`, `phase`, `id`)', 'SELECT 1') FROM information_schema.STATISTICS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'runtime_instance_operation' AND INDEX_NAME = 'idx_runtime_repair_release');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- <<< V160__runtime_repair_release_lookup.sql

-- >>> V161__runtime_binding_request_identity.sql
-- Additive request identity on the existing executor row; no independent request ledger.
SET @ddl = (SELECT IF(COUNT(*) = 0, 'ALTER TABLE executor ADD COLUMN runtime_binding_request_id VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NULL, ADD COLUMN runtime_binding_request_sha256 VARCHAR(64) NULL, ADD UNIQUE KEY uk_runtime_binding_request (tenant_id, runtime_instance_id, runtime_binding_request_id)', 'SELECT 1') FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'executor' AND COLUMN_NAME = 'runtime_binding_request_id');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- <<< V161__runtime_binding_request_identity.sql

-- >>> V162__sdlc_version_source_parent.sql
-- SDLC 版本来源与父版本（工单 #59776）。
-- 背景：版本快照需区分人工编辑与 AI 生成，并记录 AI 优化所基于的来源流程与版本；
--       启用/停用也纳入版本记录，change_type 扩展 ENABLE/DISABLE。
-- 变更类型：新增列。
-- 影响对象：sdlc_version。
-- 兼容性：新列带默认值，存量行自动视为 MANUAL、无父版本；不改既有列语义。
-- 发布顺序：先执行本迁移，再发布服务端（未迁移时版本写入报未知列）。
-- 幂等：MySQL 的 ADD COLUMN 不支持 IF NOT EXISTS，重复执行会报列已存在。

ALTER TABLE `sdlc_version`
  ADD COLUMN `change_source` VARCHAR(16) NOT NULL DEFAULT 'MANUAL'
      COMMENT '变更来源：MANUAL/AI_GEN' AFTER `change_type`,
  ADD COLUMN `parent_sdlc_id` BIGINT UNSIGNED DEFAULT NULL
      COMMENT 'AI 优化来源流程 ID，人工编辑为 NULL' AFTER `change_source`,
  ADD COLUMN `parent_version_no` INT DEFAULT NULL
      COMMENT 'AI 优化基于的来源流程版本号，无父版本为 NULL' AFTER `parent_sdlc_id`;

-- <<< V162__sdlc_version_source_parent.sql

-- >>> V163__ai_session_biz_ref_version.sql
-- AI 会话固化的来源流程版本（工单 #59776）。
-- 背景：SDLC AI 优化在确认时新建流程，需标注「相对哪一版优化」。若等到确认时再取最新版本，
--       生成到确认之间源流程被修改会把父版本标成 AI 并未使用过的新版本，因此在会话创建时固化。
-- 变更类型：新增列。
-- 影响对象：ai_session。
-- 兼容性：新列为可空；存量会话无固化值时，确认链路回退为确认时最新版本。不改既有列语义。
-- 发布顺序：先执行本迁移，再发布服务端（未迁移时会话插入报未知列）。
-- 幂等：MySQL 的 ADD COLUMN 不支持 IF NOT EXISTS，重复执行会报列已存在。

ALTER TABLE `ai_session`
  ADD COLUMN `biz_ref_version_no` INT DEFAULT NULL
      COMMENT '会话创建时固化的来源流程版本号（AI 优化场景），无来源版本为 NULL' AFTER `biz_ref_id`;

-- <<< V163__ai_session_biz_ref_version.sql

-- >>> V164__platform_branding_default_theme.sql
-- V164: 平台品牌默认主题收敛为产品默认「默认」(alicloud-blue / #0064C8)
-- 原有的列默认值与种子行写死为橙色，导致全新部署首次打开「平台与主题」选中橙色。
-- 本迁移只处理从未通过界面保存过品牌配置（version = 0）且仍是原始橙色种子的单行，
-- 保留 version 不变以维持「从未保存」信号；gmt_modified 由 ON UPDATE 记录修复时间。
-- 边界：version > 0 的存量部署（含管理员主动选择橙色、只改过平台名或 Logo）一律不覆盖，
-- 这类部署需管理员在页面手动切换。迁移可重复执行：MODIFY COLUMN 为元数据变更，
-- UPDATE 条件精确命中，第二次执行不再修改任何行。
ALTER TABLE platform_branding_config
  MODIFY COLUMN theme_key VARCHAR(64) NOT NULL DEFAULT 'alicloud-blue' COMMENT '主题配色 key';

ALTER TABLE platform_branding_config
  MODIFY COLUMN primary_color VARCHAR(16) NOT NULL DEFAULT '#0064C8' COMMENT '主品牌色';

UPDATE platform_branding_config
SET theme_key = 'alicloud-blue',
    primary_color = '#0064C8'
WHERE id = 1
  AND is_deleted = 0
  AND version = 0
  AND theme_key = 'aliyun-orange'
  AND primary_color = '#f97316';

-- <<< V164__platform_branding_default_theme.sql

-- >>> V165__workitem_execution_approval_discussion.sql
-- 空间工单执行审批与协同讨论（#71782）
-- 规则版本采用发布即不可变；讨论按 (tenant_id, workitem_id) 唯一；批准凭据与派发绑定可回查。
-- 发布顺序：执行本文件建立缺失表，再执行 V166 补齐审批和 Chief 来源字段，最后发布应用。

CREATE TABLE IF NOT EXISTS `workitem_approval_policy` (
  `id`          BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `tenant_id`   BIGINT UNSIGNED NOT NULL,
  `version_no`  INT             NOT NULL,
  `status`      VARCHAR(16)     NOT NULL COMMENT 'PUBLISHED/DISABLED',
  `reason`      VARCHAR(1000)   DEFAULT NULL,
  `created_by`  BIGINT UNSIGNED NOT NULL,
  `published_at` DATETIME(3)    NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  `gmt_create`  DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_approval_policy_version` (`tenant_id`, `version_no`),
  KEY `idx_approval_policy_published` (`tenant_id`, `status`, `version_no`)
) ENGINE=InnoDB AUTO_INCREMENT=10000 DEFAULT CHARSET=utf8mb4 COMMENT='工单执行审批规则版本';

CREATE TABLE IF NOT EXISTS `workitem_approval_module` (
  `id`                BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `policy_id`         BIGINT UNSIGNED NOT NULL,
  `module_key`        VARCHAR(64)     NOT NULL,
  `name`              VARCHAR(128)    NOT NULL,
  `scope_text`        TEXT            NOT NULL,
  `include_examples`  TEXT            DEFAULT NULL,
  `exclude_examples`  TEXT            DEFAULT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_approval_module_key` (`policy_id`, `module_key`)
) ENGINE=InnoDB AUTO_INCREMENT=10000 DEFAULT CHARSET=utf8mb4 COMMENT='审批规则模块';

CREATE TABLE IF NOT EXISTS `workitem_approval_group` (
  `id`               BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `policy_id`        BIGINT UNSIGNED NOT NULL,
  `group_key`        VARCHAR(64)     NOT NULL COMMENT 'MODULE:<moduleKey>/FALLBACK/PROTECTED:<key>',
  `rule_type`        VARCHAR(16)     NOT NULL COMMENT 'ANY/N_OF_M/ALL',
  `threshold`        INT             NOT NULL DEFAULT 1,
  `required_user_id` BIGINT UNSIGNED DEFAULT NULL,
  `fallback_group`   TINYINT         NOT NULL DEFAULT 0,
  `protected_group`  TINYINT         NOT NULL DEFAULT 0,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_approval_group_key` (`policy_id`, `group_key`)
) ENGINE=InnoDB AUTO_INCREMENT=10000 DEFAULT CHARSET=utf8mb4 COMMENT='审批组与通过规则';

CREATE TABLE IF NOT EXISTS `workitem_approval_group_member` (
  `id`        BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `group_id`  BIGINT UNSIGNED NOT NULL,
  `user_id`   BIGINT UNSIGNED NOT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_approval_group_member` (`group_id`, `user_id`)
) ENGINE=InnoDB AUTO_INCREMENT=10000 DEFAULT CHARSET=utf8mb4 COMMENT='审批组成员';

CREATE TABLE IF NOT EXISTS `workitem_module_classification` (
  `id`                 BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `tenant_id`          BIGINT UNSIGNED NOT NULL,
  `workitem_id`        BIGINT UNSIGNED NOT NULL,
  `policy_version`     INT             NOT NULL,
  `input_digest`       VARCHAR(64)     NOT NULL,
  `chief_agent_id`     BIGINT UNSIGNED NOT NULL,
  `capability_version` VARCHAR(128)    NOT NULL,
  `status`             VARCHAR(16)     NOT NULL COMMENT 'SUCCESS/UNKNOWN/FAILED',
  `result_json`        TEXT            DEFAULT NULL,
  `evidence_json`      TEXT            DEFAULT NULL,
  `created_by`         BIGINT UNSIGNED NOT NULL DEFAULT 0,
  `gmt_create`         DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (`id`),
  KEY `idx_classification_lookup` (`tenant_id`, `workitem_id`, `policy_version`, `status`, `id`)
) ENGINE=InnoDB AUTO_INCREMENT=10000 DEFAULT CHARSET=utf8mb4 COMMENT='Chief 模块分类记录（原始结果不可覆盖）';

CREATE TABLE IF NOT EXISTS `workitem_execution_spec` (
  `id`             BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `tenant_id`      BIGINT UNSIGNED NOT NULL,
  `workitem_id`    BIGINT UNSIGNED NOT NULL,
  `spec_no`        INT             NOT NULL,
  `content_digest` VARCHAR(64)     NOT NULL,
  `payload_json`   MEDIUMTEXT      NOT NULL,
  `status`         VARCHAR(16)     NOT NULL DEFAULT 'FROZEN',
  `created_by`     BIGINT UNSIGNED NOT NULL,
  `gmt_create`     DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_execution_spec_no` (`tenant_id`, `workitem_id`, `spec_no`),
  KEY `idx_execution_spec_digest` (`tenant_id`, `workitem_id`, `content_digest`)
) ENGINE=InnoDB AUTO_INCREMENT=10000 DEFAULT CHARSET=utf8mb4 COMMENT='不可变执行版本 ExecutionSpec';

CREATE TABLE IF NOT EXISTS `workitem_approval_round` (
  `id`            BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `tenant_id`     BIGINT UNSIGNED NOT NULL,
  `workitem_id`   BIGINT UNSIGNED NOT NULL,
  `spec_id`       BIGINT UNSIGNED NOT NULL,
  `policy_version` INT            NOT NULL,
  `round_no`      INT             NOT NULL,
  `status`        VARCHAR(32)     NOT NULL COMMENT 'PENDING/APPROVED/REJECTED/CHANGES_REQUESTED/CANCELED',
  `created_by`    BIGINT UNSIGNED NOT NULL,
  `gmt_create`    DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_approval_round_no` (`tenant_id`, `workitem_id`, `round_no`),
  KEY `idx_approval_round_status` (`tenant_id`, `workitem_id`, `status`)
) ENGINE=InnoDB AUTO_INCREMENT=10000 DEFAULT CHARSET=utf8mb4 COMMENT='审批轮次';

CREATE TABLE IF NOT EXISTS `workitem_approval_vote` (
  `id`         BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `round_id`   BIGINT UNSIGNED NOT NULL,
  `group_key`  VARCHAR(64)     NOT NULL,
  `voter_id`   BIGINT UNSIGNED NOT NULL,
  `decision`   VARCHAR(24)     NOT NULL COMMENT 'APPROVE/REJECT/CHANGES_REQUESTED',
  `reason`     VARCHAR(2000)   DEFAULT NULL,
  `lifecycle_version` BIGINT NOT NULL DEFAULT 0,
  `gmt_create` DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_approval_vote` (`round_id`, `group_key`, `voter_id`)
) ENGINE=InnoDB AUTO_INCREMENT=10000 DEFAULT CHARSET=utf8mb4 COMMENT='审批票（按组留票，不跨组套用）';

CREATE TABLE IF NOT EXISTS `workitem_approval_grant` (
  `id`             BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `tenant_id`      BIGINT UNSIGNED NOT NULL,
  `workitem_id`    BIGINT UNSIGNED NOT NULL,
  `round_id`       BIGINT UNSIGNED NOT NULL,
  `spec_id`        BIGINT UNSIGNED NOT NULL,
  `policy_version` INT             NOT NULL,
  `spec_digest`    VARCHAR(64)     NOT NULL,
  `expires_at`     DATETIME(3)     NOT NULL,
  `status`         VARCHAR(16)     NOT NULL COMMENT 'ACTIVE/REVOKED/EXPIRED/STALE',
  `revoked_reason` VARCHAR(1000)   DEFAULT NULL,
  `gmt_create`     DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_approval_grant_round` (`round_id`),
  KEY `idx_approval_grant_active` (`tenant_id`, `workitem_id`, `status`, `expires_at`, `id`)
) ENGINE=InnoDB AUTO_INCREMENT=10000 DEFAULT CHARSET=utf8mb4 COMMENT='业务批准凭据 WorkitemApprovalGrant';

CREATE TABLE IF NOT EXISTS `dispatch_approval_binding` (
  `id`          BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `tenant_id`   BIGINT UNSIGNED NOT NULL,
  `dispatch_id` BIGINT UNSIGNED NOT NULL,
  `grant_id`    BIGINT UNSIGNED NOT NULL,
  `spec_digest` VARCHAR(64)     NOT NULL,
  `gmt_create`  DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_dispatch_approval_binding` (`dispatch_id`)
) ENGINE=InnoDB AUTO_INCREMENT=10000 DEFAULT CHARSET=utf8mb4 COMMENT='派发与批准凭据绑定（审计链）';

CREATE TABLE IF NOT EXISTS `workitem_discussion` (
  `id`                BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `tenant_id`         BIGINT UNSIGNED NOT NULL,
  `workitem_id`       BIGINT UNSIGNED NOT NULL,
  `discussion_key`    VARCHAR(64)     NOT NULL COMMENT '不可猜测的公开定位 ID，不是授权凭据',
  `lifecycle`         VARCHAR(16)     NOT NULL DEFAULT 'OPEN' COMMENT 'OPEN/READ_ONLY',
  `lifecycle_version` BIGINT          NOT NULL DEFAULT 1,
  `closed_reason`     VARCHAR(64)     DEFAULT NULL,
  `closed_at`         DATETIME(3)     DEFAULT NULL,
  `created_by`        BIGINT UNSIGNED NOT NULL,
  `gmt_create`        DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  `gmt_modified`      DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_discussion_workitem` (`tenant_id`, `workitem_id`),
  UNIQUE KEY `uk_discussion_key` (`discussion_key`)
) ENGINE=InnoDB AUTO_INCREMENT=10000 DEFAULT CHARSET=utf8mb4 COMMENT='每工单唯一讨论';

CREATE TABLE IF NOT EXISTS `workitem_discussion_participant` (
  `id`            BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `discussion_id` BIGINT UNSIGNED NOT NULL,
  `user_id`       BIGINT UNSIGNED NOT NULL,
  `role`          VARCHAR(24)     NOT NULL DEFAULT 'MEMBER' COMMENT 'CREATOR/MEMBER/APPROVER',
  `last_read_message_id` BIGINT UNSIGNED NOT NULL DEFAULT 0,
  `gmt_create`    DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_discussion_participant` (`discussion_id`, `user_id`)
) ENGINE=InnoDB AUTO_INCREMENT=10000 DEFAULT CHARSET=utf8mb4 COMMENT='讨论参与资格';

CREATE TABLE IF NOT EXISTS `workitem_discussion_message` (
  `id`              BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `tenant_id`       BIGINT UNSIGNED NOT NULL,
  `discussion_id`   BIGINT UNSIGNED NOT NULL,
  `sender_type`     VARCHAR(16)     NOT NULL COMMENT 'HUMAN/CHIEF/SYSTEM',
  `sender_id`       BIGINT UNSIGNED NOT NULL DEFAULT 0,
  `kind`            VARCHAR(16)     NOT NULL DEFAULT 'TEXT',
  `content`         MEDIUMTEXT      DEFAULT NULL,
  `reply_to_id`     BIGINT UNSIGNED DEFAULT NULL,
  `attachment_refs` TEXT            DEFAULT NULL,
  `client_msg_id`   VARCHAR(64)     NOT NULL,
  `lifecycle_version` BIGINT NOT NULL DEFAULT 0,
  `revoked_at`      DATETIME(3)     DEFAULT NULL,
  `gmt_create`      DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_discussion_message_idem` (`discussion_id`, `client_msg_id`),
  KEY `idx_discussion_message_page` (`discussion_id`, `id`),
  KEY `idx_discussion_message_sender` (`discussion_id`, `sender_id`, `id`)
) ENGINE=InnoDB AUTO_INCREMENT=10000 DEFAULT CHARSET=utf8mb4 COMMENT='讨论消息（发送后不可原位编辑）';

-- <<< V165__workitem_execution_approval_discussion.sql

-- >>> V166__approval_round_and_chief_provenance.sql
-- #71782：审批命中组快照与 Chief 请求来源。
-- 顺序：在目标业务数据库执行 V165，再执行本文件，然后发布服务端。
-- 每列按真实 information_schema 判定，可重复执行。
-- 不推断或伪造历史 Chief 身份，不改写旧消息/分类/投票正文。
-- 旧轮次没有审核组快照时停止后续放行，保留历史并要求重新申请。

SET @aw_ddl = IF((SELECT COUNT(*) FROM information_schema.columns
    WHERE table_schema = DATABASE() AND table_name = 'workitem_approval_round'
      AND column_name = 'selected_group_keys_json') = 0,
    'ALTER TABLE workitem_approval_round ADD COLUMN selected_group_keys_json TEXT NULL AFTER round_no',
    'SELECT 1');
PREPARE aw_migration_stmt FROM @aw_ddl;
EXECUTE aw_migration_stmt;
DEALLOCATE PREPARE aw_migration_stmt;

SET @aw_ddl = IF((SELECT COUNT(*) FROM information_schema.columns
    WHERE table_schema = DATABASE() AND table_name = 'workitem_module_classification'
      AND column_name = 'chief_agent_version_id') = 0,
    'ALTER TABLE workitem_module_classification ADD COLUMN chief_agent_version_id BIGINT UNSIGNED NULL AFTER chief_agent_id',
    'SELECT 1');
PREPARE aw_migration_stmt FROM @aw_ddl;
EXECUTE aw_migration_stmt;
DEALLOCATE PREPARE aw_migration_stmt;

SET @aw_ddl = IF((SELECT COUNT(*) FROM information_schema.columns
    WHERE table_schema = DATABASE() AND table_name = 'workitem_discussion_message'
      AND column_name = 'mentions') = 0,
    'ALTER TABLE workitem_discussion_message ADD COLUMN mentions TEXT NULL AFTER attachment_refs',
    'SELECT 1');
PREPARE aw_migration_stmt FROM @aw_ddl;
EXECUTE aw_migration_stmt;
DEALLOCATE PREPARE aw_migration_stmt;

SET @aw_ddl = IF((SELECT COUNT(*) FROM information_schema.columns
    WHERE table_schema = DATABASE() AND table_name = 'workitem_discussion_message'
      AND column_name = 'chief_action') = 0,
    'ALTER TABLE workitem_discussion_message ADD COLUMN chief_action VARCHAR(16) NULL AFTER mentions',
    'SELECT 1');
PREPARE aw_migration_stmt FROM @aw_ddl;
EXECUTE aw_migration_stmt;
DEALLOCATE PREPARE aw_migration_stmt;

SET @aw_ddl = IF((SELECT COUNT(*) FROM information_schema.columns
    WHERE table_schema = DATABASE() AND table_name = 'workitem_discussion_message'
      AND column_name = 'chief_request_id') = 0,
    'ALTER TABLE workitem_discussion_message ADD COLUMN chief_request_id VARCHAR(128) NULL AFTER chief_action',
    'SELECT 1');
PREPARE aw_migration_stmt FROM @aw_ddl;
EXECUTE aw_migration_stmt;
DEALLOCATE PREPARE aw_migration_stmt;

SET @aw_ddl = IF((SELECT COUNT(*) FROM information_schema.columns
    WHERE table_schema = DATABASE() AND table_name = 'workitem_discussion_message'
      AND column_name = 'source_content_hash') = 0,
    'ALTER TABLE workitem_discussion_message ADD COLUMN source_content_hash CHAR(64) NULL AFTER chief_request_id',
    'SELECT 1');
PREPARE aw_migration_stmt FROM @aw_ddl;
EXECUTE aw_migration_stmt;
DEALLOCATE PREPARE aw_migration_stmt;

UPDATE workitem_approval_grant g
JOIN workitem_approval_round r ON r.id = g.round_id
SET g.status = 'STALE', g.revoked_reason = 'Approval group provenance missing; submit a new round'
WHERE g.status = 'ACTIVE' AND r.selected_group_keys_json IS NULL;

UPDATE workitem_approval_round
SET status = 'STALE'
WHERE selected_group_keys_json IS NULL AND status IN ('PENDING', 'APPROVED');

SET @aw_ddl = NULL;

-- <<< V166__approval_round_and_chief_provenance.sql

-- >>> V167__squad_initial_plan.sql
-- Existing squads have no onboarding state, including squads without members.
SET @ddl = (
  SELECT IF(COUNT(*) = 0,
    'ALTER TABLE squad ADD COLUMN initial_plan MEDIUMTEXT DEFAULT NULL',
    'SELECT 1')
  FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'squad' AND COLUMN_NAME = 'initial_plan'
);
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- <<< V167__squad_initial_plan.sql

-- >>> V168__audit_log_query_indexes.sql
-- LTT-112: audit log keyset pagination and filtered list queries.
-- Add keyset-friendly composite indexes; each statement is idempotent and safe to re-run.
-- ONLINE DDL is left to the DBA release window (large table, review row counts first).
SET @ddl = (SELECT IF(COUNT(*) = 0, 'ALTER TABLE `audit_log` ADD KEY `idx_audit_tenant_time_id` (`tenant_id`, `gmt_create`, `id`)', 'SELECT 1') FROM information_schema.STATISTICS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'audit_log' AND INDEX_NAME = 'idx_audit_tenant_time_id');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @ddl = (SELECT IF(COUNT(*) = 0, 'ALTER TABLE `audit_log` ADD KEY `idx_audit_tenant_module_time` (`tenant_id`, `module`, `gmt_create`, `id`)', 'SELECT 1') FROM information_schema.STATISTICS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'audit_log' AND INDEX_NAME = 'idx_audit_tenant_module_time');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @ddl = (SELECT IF(COUNT(*) = 0, 'ALTER TABLE `audit_log` ADD KEY `idx_audit_tenant_action_time` (`tenant_id`, `action`, `gmt_create`, `id`)', 'SELECT 1') FROM information_schema.STATISTICS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'audit_log' AND INDEX_NAME = 'idx_audit_tenant_action_time');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @ddl = (SELECT IF(COUNT(*) = 0, 'ALTER TABLE `audit_log` ADD KEY `idx_audit_tenant_actor_time` (`tenant_id`, `actor_id`, `gmt_create`, `id`)', 'SELECT 1') FROM information_schema.STATISTICS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'audit_log' AND INDEX_NAME = 'idx_audit_tenant_actor_time');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @ddl = (SELECT IF(COUNT(*) = 0, 'ALTER TABLE `audit_log` ADD KEY `idx_audit_tenant_target_time` (`tenant_id`, `target_type`, `target_id`, `gmt_create`, `id`)', 'SELECT 1') FROM information_schema.STATISTICS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'audit_log' AND INDEX_NAME = 'idx_audit_tenant_target_time');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- <<< V168__audit_log_query_indexes.sql

-- >>> V169__skill_display.sql
-- V169: 技能展示信息独立持久化（工单 #74236）。仅新增可空列与展示版本，不回填历史、不改唯一键。
SET @ddl = (
  SELECT IF(COUNT(*) = 0,
    'ALTER TABLE `skill` ADD COLUMN `display_name` VARCHAR(128) DEFAULT NULL COMMENT ''自定义展示名称；NULL 表示跟随真实名称''',
    'SELECT 1')
  FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'skill' AND COLUMN_NAME = 'display_name'
);
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @ddl = (
  SELECT IF(COUNT(*) = 0,
    'ALTER TABLE `skill` ADD COLUMN `display_description` VARCHAR(2048) DEFAULT NULL COMMENT ''自定义展示描述；NULL 表示跟随包解析描述，空串表示清空''',
    'SELECT 1')
  FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'skill' AND COLUMN_NAME = 'display_description'
);
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @ddl = (
  SELECT IF(COUNT(*) = 0,
    'ALTER TABLE `skill` ADD COLUMN `display_version` INT NOT NULL DEFAULT 0 COMMENT ''展示信息乐观版本''',
    'SELECT 1')
  FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'skill' AND COLUMN_NAME = 'display_version'
);
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- <<< V169__skill_display.sql

-- >>> V170__workitem_activity_launch.sql
CREATE TABLE IF NOT EXISTS workitem_activity_launch (
    workspace_id BIGINT NOT NULL,
    workitem_id BIGINT NOT NULL,
    conversation_id BIGINT NOT NULL,
    activity VARCHAR(16) NOT NULL,
    squad_id BIGINT NOT NULL,
    agent_id BIGINT NOT NULL,
    repo_id BIGINT,
    creator_id BIGINT NOT NULL,
    phase VARCHAR(24) NOT NULL,
    attempt INT NOT NULL DEFAULT 1,
    next_check DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    started_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (workspace_id, conversation_id),
    KEY idx_launch_workitem (workspace_id, workitem_id, activity),
    KEY idx_launch_due (phase, next_check)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- <<< V170__workitem_activity_launch.sql

