-- P1 additive foundation only: no managed consumers are enabled. NULL fields preserve legacy behavior.
-- Two independent entities: instance lifecycle and durable instance operation; Executor remains the binding.
-- Re-run convention: information_schema guard + prepared ALTER, CREATE IF NOT EXISTS.
-- Closed operations are retained by tenant/finished_at keyset batches; no heartbeat history rows.


CREATE TABLE IF NOT EXISTS `runtime_instance` (
  `id` BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `workspace_id` BIGINT UNSIGNED NOT NULL,
  `installation_id` VARCHAR(128) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_bin NOT NULL,
  `display_name` VARCHAR(128) NULL,
  `credential_ref` VARCHAR(256) NULL,
  `workspace_authorization` JSON NULL,
  `desired_release` VARCHAR(256) NULL,
  `observed_release` VARCHAR(256) NULL,
  `manager_epoch` BIGINT NOT NULL DEFAULT 0,
  `desired_revision` BIGINT NOT NULL DEFAULT 0,
  `observed_revision` BIGINT NOT NULL DEFAULT 0,
  `commit_revision` BIGINT NOT NULL DEFAULT 0,
  `admission_state` VARCHAR(32) NOT NULL DEFAULT 'CLOSED',
  `lifecycle_state` VARCHAR(32) NOT NULL DEFAULT 'REGISTERED',
  `active_operation_id` BIGINT UNSIGNED NULL,
  `last_seen` DATETIME(3) NULL,
  `capabilities` JSON NULL,
  `resource_summary` JSON NULL,
  `gmt_create` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  `gmt_modified` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_runtime_installation` (`workspace_id`, `installation_id`),
  KEY `idx_runtime_workspace` (`workspace_id`, `id`),
  KEY `idx_runtime_status` (`workspace_id`, `lifecycle_state`, `id`)
) ENGINE=InnoDB AUTO_INCREMENT=10000 DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS `runtime_instance_operation` (
  `id` BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `workspace_id` BIGINT UNSIGNED NOT NULL,
  `runtime_instance_id` BIGINT UNSIGNED NOT NULL,
  `request_id` VARCHAR(128) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_bin NOT NULL,
  `operation_type` VARCHAR(32) NOT NULL,
  `target_release` VARCHAR(256) NULL,
  `target_digest` VARCHAR(256) NOT NULL,
  `phase` VARCHAR(32) NOT NULL,
  `op_version` BIGINT NOT NULL DEFAULT 0,
  `receipt` JSON NULL,
  `frozen_inventory` JSON NOT NULL,
  `finished_at` DATETIME(3) NULL,
  `gmt_create` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  `gmt_modified` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_runtime_request` (`workspace_id`, `runtime_instance_id`, `request_id`),
  KEY `idx_runtime_operation` (`workspace_id`, `runtime_instance_id`, `id`),
  KEY `idx_runtime_retention` (`workspace_id`, `finished_at`, `id`)
) ENGINE=InnoDB AUTO_INCREMENT=10000 DEFAULT CHARSET=utf8mb4;

SET @ddl = (SELECT IF(COUNT(*) = 0, 'ALTER TABLE `executor` ADD COLUMN `runtime_instance_id` BIGINT NULL', 'SELECT 1') FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'executor' AND COLUMN_NAME = 'runtime_instance_id');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @ddl = (SELECT IF(COUNT(*) = 0, 'ALTER TABLE `executor` ADD COLUMN `management_mode` VARCHAR(16) NULL', 'SELECT 1') FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'executor' AND COLUMN_NAME = 'management_mode');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @ddl = (SELECT IF(COUNT(*) = 0, 'ALTER TABLE `executor` ADD COLUMN `provider_id` VARCHAR(128) NULL', 'SELECT 1') FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'executor' AND COLUMN_NAME = 'provider_id');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @ddl = (SELECT IF(COUNT(*) = 0, 'ALTER TABLE `executor` ADD COLUMN `desired_state` VARCHAR(32) NULL', 'SELECT 1') FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'executor' AND COLUMN_NAME = 'desired_state');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @ddl = (SELECT IF(COUNT(*) = 0, 'ALTER TABLE `executor` ADD COLUMN `observed_config_version` BIGINT NULL', 'SELECT 1') FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'executor' AND COLUMN_NAME = 'observed_config_version');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @ddl = (SELECT IF(COUNT(*) = 0, 'ALTER TABLE `executor` ADD COLUMN `worker_generation` BIGINT NULL', 'SELECT 1') FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'executor' AND COLUMN_NAME = 'worker_generation');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @ddl = (SELECT IF(COUNT(*) = 0, 'ALTER TABLE `executor` ADD KEY `idx_executor_runtime` (`tenant_id`, `runtime_instance_id`, `id`)', 'SELECT 1') FROM information_schema.STATISTICS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'executor' AND INDEX_NAME = 'idx_executor_runtime');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @ddl = (SELECT IF(COUNT(*) = 0, 'ALTER TABLE `dispatch` ADD COLUMN `execution_epoch` BIGINT NULL', 'SELECT 1') FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'dispatch' AND COLUMN_NAME = 'execution_epoch');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @ddl = (SELECT IF(COUNT(*) = 0, 'ALTER TABLE `dispatch` ADD COLUMN `owner_worker_generation` BIGINT NULL', 'SELECT 1') FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'dispatch' AND COLUMN_NAME = 'owner_worker_generation');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @ddl = (SELECT IF(COUNT(*) = 0, 'ALTER TABLE `dispatch` ADD COLUMN `lease_expires_at` DATETIME(3) NULL', 'SELECT 1') FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'dispatch' AND COLUMN_NAME = 'lease_expires_at');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @ddl = (SELECT IF(COUNT(*) = 0, 'ALTER TABLE `dispatch` ADD COLUMN `provider_config_snapshot` JSON NULL', 'SELECT 1') FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'dispatch' AND COLUMN_NAME = 'provider_config_snapshot');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @ddl = (SELECT IF(COUNT(*) = 0, 'ALTER TABLE `dispatch` ADD KEY `idx_dispatch_managed_active` (`tenant_id`, `executor_id`, `status`, `lease_expires_at`, `id`)', 'SELECT 1') FROM information_schema.STATISTICS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'dispatch' AND INDEX_NAME = 'idx_dispatch_managed_active');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @ddl = (SELECT IF(COUNT(*) = 0, 'ALTER TABLE `agent_conversation` ADD COLUMN `session_ref` JSON NULL', 'SELECT 1') FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'agent_conversation' AND COLUMN_NAME = 'session_ref');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @ddl = (SELECT IF(COUNT(*) = 0, 'ALTER TABLE `agent_conversation` ADD COLUMN `session_ref_version` INT NULL', 'SELECT 1') FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'agent_conversation' AND COLUMN_NAME = 'session_ref_version');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @ddl = (SELECT IF(COUNT(*) = 0, 'ALTER TABLE `agent_conversation` ADD COLUMN `session_config_revision` BIGINT NULL', 'SELECT 1') FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'agent_conversation' AND COLUMN_NAME = 'session_config_revision');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @ddl = (SELECT IF(COUNT(*) = 0, 'ALTER TABLE `agent_conversation_turn` ADD COLUMN `owner_executor_id` BIGINT NULL', 'SELECT 1') FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'agent_conversation_turn' AND COLUMN_NAME = 'owner_executor_id');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @ddl = (SELECT IF(COUNT(*) = 0, 'ALTER TABLE `agent_conversation_turn` ADD COLUMN `execution_epoch` BIGINT NULL', 'SELECT 1') FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'agent_conversation_turn' AND COLUMN_NAME = 'execution_epoch');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @ddl = (SELECT IF(COUNT(*) = 0, 'ALTER TABLE `agent_conversation_turn` ADD COLUMN `owner_worker_generation` BIGINT NULL', 'SELECT 1') FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'agent_conversation_turn' AND COLUMN_NAME = 'owner_worker_generation');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @ddl = (SELECT IF(COUNT(*) = 0, 'ALTER TABLE `agent_conversation_turn` ADD COLUMN `lease_expires_at` DATETIME(3) NULL', 'SELECT 1') FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'agent_conversation_turn' AND COLUMN_NAME = 'lease_expires_at');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @ddl = (SELECT IF(COUNT(*) = 0, 'ALTER TABLE `agent_conversation_turn` ADD COLUMN `provider_config_snapshot` JSON NULL', 'SELECT 1') FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'agent_conversation_turn' AND COLUMN_NAME = 'provider_config_snapshot');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @ddl = (SELECT IF(COUNT(*) = 0, 'ALTER TABLE `agent_conversation_turn` ADD KEY `idx_turn_managed_active` (`tenant_id`, `owner_executor_id`, `status`, `lease_expires_at`, `id`)', 'SELECT 1') FROM information_schema.STATISTICS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'agent_conversation_turn' AND INDEX_NAME = 'idx_turn_managed_active');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;
