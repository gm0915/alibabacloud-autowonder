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
