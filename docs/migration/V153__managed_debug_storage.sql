-- Existing debug row retains logical object_key; only managed physical publication metadata is additive.
SET @aw_p4_exists=(SELECT COUNT(*) FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='debug_log' AND column_name='managed_storage');
SET @aw_p4_sql=IF(@aw_p4_exists=0,'ALTER TABLE debug_log ADD COLUMN managed_storage JSON NULL COMMENT ''managed origin and private storage references''','SELECT 1');
PREPARE aw_p4_stmt FROM @aw_p4_sql;
EXECUTE aw_p4_stmt;
DEALLOCATE PREPARE aw_p4_stmt;
