-- Additive request identity on the existing executor row; no independent request ledger.
SET @ddl = (SELECT IF(COUNT(*) = 0, 'ALTER TABLE executor ADD COLUMN runtime_binding_request_id VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NULL, ADD COLUMN runtime_binding_request_sha256 VARCHAR(64) NULL, ADD UNIQUE KEY uk_runtime_binding_request (tenant_id, runtime_instance_id, runtime_binding_request_id)', 'SELECT 1') FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'executor' AND COLUMN_NAME = 'runtime_binding_request_id');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;
