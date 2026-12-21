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
