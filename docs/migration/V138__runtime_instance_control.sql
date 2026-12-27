-- P2: bounded encrypted credential state and separate immutable bootstrap release fact.
ALTER TABLE runtime_instance MODIFY COLUMN credential_ref TEXT NULL;
SET @aw_p2_manifest = (SELECT COUNT(*) FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='runtime_instance' AND column_name='bootstrap_manifest');
SET @aw_p2_sql = IF(@aw_p2_manifest=0,'ALTER TABLE runtime_instance ADD COLUMN bootstrap_manifest JSON NULL AFTER credential_ref','SELECT 1');
PREPARE aw_p2_stmt FROM @aw_p2_sql;
EXECUTE aw_p2_stmt;
DEALLOCATE PREPARE aw_p2_stmt;
