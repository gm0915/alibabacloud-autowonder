-- Immutable provider/account/environment identity, separate from mutable launch options.
-- NULL historical identities remain unknown; never backfill from current defaults.
SET @ddl = (SELECT IF(COUNT(*) = 0, 'ALTER TABLE `executor` ADD COLUMN `provider_identity` JSON NULL', 'SELECT 1') FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'executor' AND COLUMN_NAME = 'provider_identity');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;
