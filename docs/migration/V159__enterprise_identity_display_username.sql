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
