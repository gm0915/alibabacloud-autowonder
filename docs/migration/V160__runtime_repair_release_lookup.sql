-- R4b: retain existing operation/receipt facts; bound current committed-release lookup.
SET @ddl = (SELECT IF(COUNT(*) = 0, 'ALTER TABLE `runtime_instance_operation` ADD KEY `idx_runtime_repair_release` (`workspace_id`, `runtime_instance_id`, `operation_type`, `phase`, `id`)', 'SELECT 1') FROM information_schema.STATISTICS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'runtime_instance_operation' AND INDEX_NAME = 'idx_runtime_repair_release');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;
