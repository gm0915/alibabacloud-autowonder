-- Result provenance belongs to the existing durable decision, never the public ACK payload.
SET @aw_p4_exists = (SELECT COUNT(*) FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='dispatch_result_decision' AND column_name='managed_origin');
SET @aw_p4_sql = IF(@aw_p4_exists=0,'ALTER TABLE dispatch_result_decision ADD COLUMN managed_origin JSON NULL','SELECT 1');
PREPARE aw_p4_stmt FROM @aw_p4_sql;
EXECUTE aw_p4_stmt;
DEALLOCATE PREPARE aw_p4_stmt;
