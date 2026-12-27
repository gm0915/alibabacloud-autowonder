SET @ddl = (SELECT IF(COUNT(*) = 0, 'ALTER TABLE executor ADD COLUMN provider_credential_ref TEXT NULL', 'SELECT 1') FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'executor' AND COLUMN_NAME = 'provider_credential_ref');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

CREATE TABLE IF NOT EXISTS qca_binding_provision (
    tenant_id BIGINT NOT NULL,
    runtime_instance_id BIGINT NOT NULL,
    request_id VARCHAR(128) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_bin NOT NULL,
    request_sha256 VARCHAR(64) NOT NULL,
    authority_ref VARCHAR(128) NOT NULL,
    credential_ref TEXT NOT NULL,
    stage VARCHAR(32) NOT NULL,
    claim_owner VARCHAR(36) NULL,
    claim_until BIGINT NOT NULL DEFAULT 0,
    PRIMARY KEY (tenant_id, runtime_instance_id, request_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
