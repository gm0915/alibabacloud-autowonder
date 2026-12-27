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
