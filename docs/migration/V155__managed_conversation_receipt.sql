SET @aw_p4_exists=(SELECT COUNT(*) FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='agent_conversation_turn' AND column_name='managed_receipt');
SET @aw_p4_sql=IF(@aw_p4_exists=0,'ALTER TABLE agent_conversation_turn ADD COLUMN managed_receipt JSON NULL COMMENT ''managed terminal receipt origin and digest''','SELECT 1');
PREPARE aw_p4_stmt FROM @aw_p4_sql;
EXECUTE aw_p4_stmt;
DEALLOCATE PREPARE aw_p4_stmt;

SET @aw_p4_exists=(SELECT COUNT(*) FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='agent_conversation_turn_event' AND column_name='managed_origin_sha256');
SET @aw_p4_sql=IF(@aw_p4_exists=0,'ALTER TABLE agent_conversation_turn_event ADD COLUMN managed_origin_sha256 CHAR(64) NULL COMMENT ''original managed admission capsule digest''','SELECT 1');
PREPARE aw_p4_stmt FROM @aw_p4_sql;
EXECUTE aw_p4_stmt;
DEALLOCATE PREPARE aw_p4_stmt;

SET @aw_p4_exists=(SELECT COUNT(*) FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='agent_conversation_elicitation' AND column_name='managed_origin_sha256');
SET @aw_p4_sql=IF(@aw_p4_exists=0,'ALTER TABLE agent_conversation_elicitation ADD COLUMN managed_origin_sha256 CHAR(64) NULL COMMENT ''original managed admission capsule digest''','SELECT 1');
PREPARE aw_p4_stmt FROM @aw_p4_sql;
EXECUTE aw_p4_stmt;
DEALLOCATE PREPARE aw_p4_stmt;
