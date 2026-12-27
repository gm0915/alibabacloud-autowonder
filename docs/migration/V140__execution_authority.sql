-- One bounded authority descriptor on each existing business owner, never a parallel ledger.
SET @aw_p3_dispatch = (SELECT COUNT(*) FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='dispatch' AND column_name='execution_authority');
SET @aw_p3_sql = IF(@aw_p3_dispatch=0,'ALTER TABLE dispatch ADD COLUMN execution_authority JSON NULL','SELECT 1');
PREPARE aw_p3_stmt FROM @aw_p3_sql;
EXECUTE aw_p3_stmt;
DEALLOCATE PREPARE aw_p3_stmt;
SET @aw_p3_turn = (SELECT COUNT(*) FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='agent_conversation_turn' AND column_name='execution_authority');
SET @aw_p3_sql = IF(@aw_p3_turn=0,'ALTER TABLE agent_conversation_turn ADD COLUMN execution_authority JSON NULL','SELECT 1');
PREPARE aw_p3_stmt FROM @aw_p3_sql;
EXECUTE aw_p3_stmt;
DEALLOCATE PREPARE aw_p3_stmt;
