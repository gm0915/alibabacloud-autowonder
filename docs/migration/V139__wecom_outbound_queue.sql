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
