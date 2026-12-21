-- 企业目录生产写入：配置版本与历史、独立生命周期、完整快照缺失确认。
-- 仅新增独立结构，不改现存身份、用户状态、邮箱验证或登录连接。
CREATE TABLE IF NOT EXISTS `directory_configuration` (
 source_id BIGINT NOT NULL PRIMARY KEY,
 version BIGINT NOT NULL DEFAULT 1,
 checked_version BIGINT DEFAULT NULL,
 config_json MEDIUMTEXT NOT NULL,
 mappings_json MEDIUMTEXT NOT NULL,
 credential_ref MEDIUMTEXT DEFAULT NULL
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS `directory_configuration_history` (
 source_id BIGINT NOT NULL,
 version BIGINT NOT NULL,
 config_json MEDIUMTEXT NOT NULL,
 mappings_json MEDIUMTEXT NOT NULL,
 created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
 PRIMARY KEY(source_id,version)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS `directory_lifecycle_authority` (
 id TINYINT NOT NULL PRIMARY KEY,
 source_id BIGINT DEFAULT NULL
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
INSERT IGNORE INTO directory_lifecycle_authority(id,source_id) VALUES(1,NULL);
CREATE TABLE IF NOT EXISTS `directory_user_suspension` (
 source_id BIGINT NOT NULL,
 user_id BIGINT NOT NULL,
 active TINYINT NOT NULL DEFAULT 0,
 revoked_at DATETIME(3) NOT NULL,
 PRIMARY KEY(source_id,user_id),
 KEY idx_directory_suspension_user(user_id,active)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS `directory_missing_object` (
 source_id BIGINT NOT NULL,
 object_type VARCHAR(16) NOT NULL,
 external_id VARCHAR(255) NOT NULL,
 misses INT NOT NULL DEFAULT 0,
 PRIMARY KEY(source_id,object_type,external_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS `directory_role_rule` (
 id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
 source_id BIGINT NOT NULL,
 node_type VARCHAR(16) NOT NULL,
 node_external_id VARCHAR(255) NOT NULL,
 include_descendants TINYINT NOT NULL DEFAULT 0,
 workspace_id BIGINT NOT NULL,
 role_id BIGINT NOT NULL,
 priority INT NOT NULL DEFAULT 0,
 operator_id BIGINT NOT NULL,
 KEY idx_directory_role_rule_source(source_id)
) ENGINE=InnoDB AUTO_INCREMENT=10000 DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS `directory_role_contribution` (
 source_id BIGINT NOT NULL,
 user_id BIGINT NOT NULL,
 workspace_id BIGINT NOT NULL,
 role_id BIGINT NOT NULL,
 priority INT NOT NULL,
 PRIMARY KEY(source_id,user_id,workspace_id,role_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS `directory_role_projection` (
 source_id BIGINT NOT NULL,
 workspace_id BIGINT NOT NULL,
 user_id BIGINT NOT NULL,
 role_id BIGINT NOT NULL,
 member_modified_at DATETIME(3) NOT NULL,
 PRIMARY KEY(workspace_id,user_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS `directory_publish_proposal` (
 id VARCHAR(36) NOT NULL PRIMARY KEY,
 source_id BIGINT NOT NULL,
 version BIGINT NOT NULL,
 status VARCHAR(32) NOT NULL,
 payload_json MEDIUMTEXT NOT NULL,
 fingerprint VARCHAR(64) NOT NULL,
 stats_json TEXT NOT NULL,
 created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
 reviewed_by BIGINT DEFAULT NULL,
 reviewed_at DATETIME(3) DEFAULT NULL,
 KEY idx_directory_proposal_source(source_id,created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS `directory_sync_lease` (
 source_id BIGINT NOT NULL PRIMARY KEY,
 owner VARCHAR(36) DEFAULT NULL,
 expires_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS `directory_attribute_value` (
 source_id BIGINT NOT NULL,
 user_id BIGINT NOT NULL,
 target VARCHAR(32) NOT NULL,
 value TEXT NOT NULL,
 priority INT NOT NULL DEFAULT 0,
 PRIMARY KEY(source_id,user_id,target)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS `directory_attribute_projection` (
 source_id BIGINT NOT NULL,
 user_id BIGINT NOT NULL,
 target VARCHAR(32) NOT NULL,
 value TEXT NOT NULL,
 priority INT NOT NULL DEFAULT 0,
 PRIMARY KEY(user_id,target)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS `directory_conflict` (
 source_id BIGINT NOT NULL,
 user_id BIGINT NOT NULL,
 target VARCHAR(32) NOT NULL,
 category VARCHAR(32) NOT NULL,
 status VARCHAR(16) NOT NULL,
 gmt_modified DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
 PRIMARY KEY(source_id,user_id,target)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS `directory_audit` (
 id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
 source_id BIGINT NOT NULL,
 user_id BIGINT DEFAULT NULL,
 run_id BIGINT DEFAULT NULL,
 config_version BIGINT DEFAULT NULL,
 event_type VARCHAR(64) NOT NULL,
 target VARCHAR(64) DEFAULT NULL,
 old_value VARCHAR(512) DEFAULT NULL,
 new_value VARCHAR(512) DEFAULT NULL,
 category VARCHAR(64) DEFAULT NULL,
 operator_id BIGINT DEFAULT NULL,
 created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
 KEY idx_directory_audit_source(source_id,id)
) ENGINE=InnoDB AUTO_INCREMENT=10000 DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS `directory_schema` (
 source_id BIGINT NOT NULL PRIMARY KEY,
 config_version BIGINT NOT NULL,
 schema_json MEDIUMTEXT NOT NULL,
 checked_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS `directory_event_credential` (
 source_id BIGINT NOT NULL PRIMARY KEY,
 version BIGINT NOT NULL,
 token_ref MEDIUMTEXT NOT NULL,
 encrypt_key_ref MEDIUMTEXT NOT NULL
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS `directory_event` (
 id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
 source_id BIGINT NOT NULL,
 credential_version BIGINT NOT NULL,
 event_id VARCHAR(255) NOT NULL,
 event_type VARCHAR(64) NOT NULL,
 external_id VARCHAR(255) DEFAULT NULL,
 status VARCHAR(32) NOT NULL,
 attempts INT NOT NULL DEFAULT 0,
 next_attempt_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
 created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
 UNIQUE KEY uk_directory_event(source_id,event_id),
 KEY idx_directory_event_pending(status,next_attempt_at)
) ENGINE=InnoDB AUTO_INCREMENT=10000 DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS `directory_stage_session` (
 source_id BIGINT NOT NULL PRIMARY KEY,
 config_version BIGINT NOT NULL,
 generation VARCHAR(36) NOT NULL,
 status VARCHAR(16) NOT NULL,
 bytes_staged BIGINT NOT NULL DEFAULT 0,
 expires_at DATETIME(3) NOT NULL,
 UNIQUE KEY uk_directory_stage_generation(generation)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS `directory_stage_page` (
 generation VARCHAR(36) NOT NULL,
 request_key VARCHAR(64) NOT NULL,
 response_json MEDIUMTEXT NOT NULL,
 created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
 PRIMARY KEY(generation,request_key)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS `directory_sync_cursor` (
 source_id BIGINT NOT NULL PRIMARY KEY,
 config_version BIGINT NOT NULL,
 cursor_json TEXT NOT NULL,
 last_full_at DATETIME(3) DEFAULT NULL
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS `directory_scim_username` (
 source_id BIGINT NOT NULL,
 normalized_name VARCHAR(255) COLLATE utf8mb4_bin NOT NULL,
 resource_id VARCHAR(255) COLLATE utf8mb4_bin NOT NULL,
 PRIMARY KEY(source_id,normalized_name),
 UNIQUE KEY uk_directory_scim_resource(source_id,resource_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
INSERT IGNORE INTO directory_scim_username(source_id,normalized_name,resource_id)
 SELECT o.source_id,LOWER(JSON_UNQUOTE(JSON_EXTRACT(IF(JSON_VALID(o.attributes_json),o.attributes_json,'{}'),'$.userName'))),o.external_id
 FROM directory_object o JOIN directory_source s ON s.id=o.source_id
 WHERE s.source_type='SCIM' AND o.object_type='USER'
 AND JSON_EXTRACT(IF(JSON_VALID(o.attributes_json),o.attributes_json,'{}'),'$._deleted') IS NULL
 AND JSON_UNQUOTE(JSON_EXTRACT(IF(JSON_VALID(o.attributes_json),o.attributes_json,'{}'),'$.userName')) IS NOT NULL;
-- 稳定主体按协议区分大小写，不能使用数据库默认不区分大小写比较。
ALTER TABLE directory_object MODIFY external_id VARCHAR(255) COLLATE utf8mb4_bin NOT NULL,
 MODIFY parent_external_id VARCHAR(255) COLLATE utf8mb4_bin DEFAULT NULL;
ALTER TABLE directory_user_link MODIFY external_id VARCHAR(255) COLLATE utf8mb4_bin NOT NULL;
ALTER TABLE directory_relation MODIFY owner_external_id VARCHAR(255) COLLATE utf8mb4_bin NOT NULL,
 MODIFY target_external_id VARCHAR(255) COLLATE utf8mb4_bin NOT NULL;
SET @ddl = (SELECT IF(COUNT(*)=0,
 'ALTER TABLE directory_source ADD UNIQUE KEY uk_directory_source_connection(connection_id)',
 'SELECT 1') FROM information_schema.statistics WHERE table_schema=DATABASE()
 AND table_name='directory_source' AND index_name='uk_directory_source_connection');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;
CREATE TABLE IF NOT EXISTS `directory_reference_conflict` (
 source_id BIGINT NOT NULL,
 owner_external_id VARCHAR(255) COLLATE utf8mb4_bin NOT NULL,
 target_external_id VARCHAR(255) COLLATE utf8mb4_bin NOT NULL,
 relation_type VARCHAR(32) NOT NULL,
 config_version BIGINT NOT NULL,
 status VARCHAR(16) NOT NULL,
 PRIMARY KEY(source_id,owner_external_id,target_external_id,relation_type)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS `directory_login_subject` (
 source_id BIGINT NOT NULL,
 connection_id BIGINT NOT NULL,
 issuer TEXT NOT NULL,
 issuer_hash CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 subject TEXT NOT NULL,
 subject_hash CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 user_external_id VARCHAR(255) COLLATE utf8mb4_bin NOT NULL,
 config_version BIGINT NOT NULL,
 PRIMARY KEY(connection_id,issuer_hash,subject_hash),
 UNIQUE KEY uk_directory_login_object(source_id,user_external_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS `directory_schedule_state` (
 source_id BIGINT NOT NULL PRIMARY KEY,
 last_attempt_at DATETIME(3) NOT NULL,
 next_attempt_at DATETIME(3) DEFAULT NULL,
 consecutive_failures INT NOT NULL DEFAULT 0,
 last_status VARCHAR(32) NOT NULL
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
