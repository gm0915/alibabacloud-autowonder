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
