-- LTT-112: audit log keyset pagination and filtered list queries.
-- Add keyset-friendly composite indexes; each statement is idempotent and safe to re-run.
-- ONLINE DDL is left to the DBA release window (large table, review row counts first).
SET @ddl = (SELECT IF(COUNT(*) = 0, 'ALTER TABLE `audit_log` ADD KEY `idx_audit_tenant_time_id` (`tenant_id`, `gmt_create`, `id`)', 'SELECT 1') FROM information_schema.STATISTICS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'audit_log' AND INDEX_NAME = 'idx_audit_tenant_time_id');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @ddl = (SELECT IF(COUNT(*) = 0, 'ALTER TABLE `audit_log` ADD KEY `idx_audit_tenant_module_time` (`tenant_id`, `module`, `gmt_create`, `id`)', 'SELECT 1') FROM information_schema.STATISTICS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'audit_log' AND INDEX_NAME = 'idx_audit_tenant_module_time');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @ddl = (SELECT IF(COUNT(*) = 0, 'ALTER TABLE `audit_log` ADD KEY `idx_audit_tenant_action_time` (`tenant_id`, `action`, `gmt_create`, `id`)', 'SELECT 1') FROM information_schema.STATISTICS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'audit_log' AND INDEX_NAME = 'idx_audit_tenant_action_time');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @ddl = (SELECT IF(COUNT(*) = 0, 'ALTER TABLE `audit_log` ADD KEY `idx_audit_tenant_actor_time` (`tenant_id`, `actor_id`, `gmt_create`, `id`)', 'SELECT 1') FROM information_schema.STATISTICS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'audit_log' AND INDEX_NAME = 'idx_audit_tenant_actor_time');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @ddl = (SELECT IF(COUNT(*) = 0, 'ALTER TABLE `audit_log` ADD KEY `idx_audit_tenant_target_time` (`tenant_id`, `target_type`, `target_id`, `gmt_create`, `id`)', 'SELECT 1') FROM information_schema.STATISTICS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'audit_log' AND INDEX_NAME = 'idx_audit_tenant_target_time');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;
