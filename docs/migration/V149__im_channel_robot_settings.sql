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
