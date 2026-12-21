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
