-- #71782：审批命中组快照与 Chief 请求来源。
-- 顺序：在目标业务数据库执行 V165，再执行本文件，然后发布服务端。
-- 每列按真实 information_schema 判定，可重复执行。
-- 不推断或伪造历史 Chief 身份，不改写旧消息/分类/投票正文。
-- 旧轮次没有审核组快照时停止后续放行，保留历史并要求重新申请。

SET @aw_ddl = IF((SELECT COUNT(*) FROM information_schema.columns
    WHERE table_schema = DATABASE() AND table_name = 'workitem_approval_round'
      AND column_name = 'selected_group_keys_json') = 0,
    'ALTER TABLE workitem_approval_round ADD COLUMN selected_group_keys_json TEXT NULL AFTER round_no',
    'SELECT 1');
PREPARE aw_migration_stmt FROM @aw_ddl;
EXECUTE aw_migration_stmt;
DEALLOCATE PREPARE aw_migration_stmt;

SET @aw_ddl = IF((SELECT COUNT(*) FROM information_schema.columns
    WHERE table_schema = DATABASE() AND table_name = 'workitem_module_classification'
      AND column_name = 'chief_agent_version_id') = 0,
    'ALTER TABLE workitem_module_classification ADD COLUMN chief_agent_version_id BIGINT UNSIGNED NULL AFTER chief_agent_id',
    'SELECT 1');
PREPARE aw_migration_stmt FROM @aw_ddl;
EXECUTE aw_migration_stmt;
DEALLOCATE PREPARE aw_migration_stmt;

SET @aw_ddl = IF((SELECT COUNT(*) FROM information_schema.columns
    WHERE table_schema = DATABASE() AND table_name = 'workitem_discussion_message'
      AND column_name = 'mentions') = 0,
    'ALTER TABLE workitem_discussion_message ADD COLUMN mentions TEXT NULL AFTER attachment_refs',
    'SELECT 1');
PREPARE aw_migration_stmt FROM @aw_ddl;
EXECUTE aw_migration_stmt;
DEALLOCATE PREPARE aw_migration_stmt;

SET @aw_ddl = IF((SELECT COUNT(*) FROM information_schema.columns
    WHERE table_schema = DATABASE() AND table_name = 'workitem_discussion_message'
      AND column_name = 'chief_action') = 0,
    'ALTER TABLE workitem_discussion_message ADD COLUMN chief_action VARCHAR(16) NULL AFTER mentions',
    'SELECT 1');
PREPARE aw_migration_stmt FROM @aw_ddl;
EXECUTE aw_migration_stmt;
DEALLOCATE PREPARE aw_migration_stmt;

SET @aw_ddl = IF((SELECT COUNT(*) FROM information_schema.columns
    WHERE table_schema = DATABASE() AND table_name = 'workitem_discussion_message'
      AND column_name = 'chief_request_id') = 0,
    'ALTER TABLE workitem_discussion_message ADD COLUMN chief_request_id VARCHAR(128) NULL AFTER chief_action',
    'SELECT 1');
PREPARE aw_migration_stmt FROM @aw_ddl;
EXECUTE aw_migration_stmt;
DEALLOCATE PREPARE aw_migration_stmt;

SET @aw_ddl = IF((SELECT COUNT(*) FROM information_schema.columns
    WHERE table_schema = DATABASE() AND table_name = 'workitem_discussion_message'
      AND column_name = 'source_content_hash') = 0,
    'ALTER TABLE workitem_discussion_message ADD COLUMN source_content_hash CHAR(64) NULL AFTER chief_request_id',
    'SELECT 1');
PREPARE aw_migration_stmt FROM @aw_ddl;
EXECUTE aw_migration_stmt;
DEALLOCATE PREPARE aw_migration_stmt;

UPDATE workitem_approval_grant g
JOIN workitem_approval_round r ON r.id = g.round_id
SET g.status = 'STALE', g.revoked_reason = 'Approval group provenance missing; submit a new round'
WHERE g.status = 'ACTIVE' AND r.selected_group_keys_json IS NULL;

UPDATE workitem_approval_round
SET status = 'STALE'
WHERE selected_group_keys_json IS NULL AND status IN ('PENDING', 'APPROVED');

SET @aw_ddl = NULL;
