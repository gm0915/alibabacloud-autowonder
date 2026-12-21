-- Existing squads have no onboarding state, including squads without members.
SET @ddl = (
  SELECT IF(COUNT(*) = 0,
    'ALTER TABLE squad ADD COLUMN initial_plan MEDIUMTEXT DEFAULT NULL',
    'SELECT 1')
  FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'squad' AND COLUMN_NAME = 'initial_plan'
);
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;
