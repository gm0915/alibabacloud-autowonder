-- Full VARCHAR(512) utf8mb4 reference plus tenant uses <=2056 key bytes under InnoDB's 3072-byte limit.
SET @aw_p4_exists = (SELECT COUNT(*) FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name='artifact' AND index_name='idx_artifact_tenant_oss_ref');
SET @aw_p4_sql = IF(@aw_p4_exists=0,'ALTER TABLE artifact ADD INDEX idx_artifact_tenant_oss_ref(tenant_id,oss_ref)','SELECT 1');
PREPARE aw_p4_stmt FROM @aw_p4_sql;
EXECUTE aw_p4_stmt;
DEALLOCATE PREPARE aw_p4_stmt;
