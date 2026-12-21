-- Immutable execution owner and accepted stop evidence on the existing business operation.
SET @aw_p4_owner = (SELECT COUNT(*) FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='delivery_external_operation' AND column_name='managed_owner');
SET @aw_p4_sql = IF(@aw_p4_owner=0,'ALTER TABLE delivery_external_operation ADD COLUMN managed_owner JSON NULL','SELECT 1');
PREPARE aw_p4_stmt FROM @aw_p4_sql;
EXECUTE aw_p4_stmt;
DEALLOCATE PREPARE aw_p4_stmt;
