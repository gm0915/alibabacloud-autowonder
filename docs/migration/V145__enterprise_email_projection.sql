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
