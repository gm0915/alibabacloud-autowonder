-- V169: 技能展示信息独立持久化（工单 #74236）。仅新增可空列与展示版本，不回填历史、不改唯一键。
SET @ddl = (
  SELECT IF(COUNT(*) = 0,
    'ALTER TABLE `skill` ADD COLUMN `display_name` VARCHAR(128) DEFAULT NULL COMMENT ''自定义展示名称；NULL 表示跟随真实名称''',
    'SELECT 1')
  FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'skill' AND COLUMN_NAME = 'display_name'
);
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @ddl = (
  SELECT IF(COUNT(*) = 0,
    'ALTER TABLE `skill` ADD COLUMN `display_description` VARCHAR(2048) DEFAULT NULL COMMENT ''自定义展示描述；NULL 表示跟随包解析描述，空串表示清空''',
    'SELECT 1')
  FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'skill' AND COLUMN_NAME = 'display_description'
);
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @ddl = (
  SELECT IF(COUNT(*) = 0,
    'ALTER TABLE `skill` ADD COLUMN `display_version` INT NOT NULL DEFAULT 0 COMMENT ''展示信息乐观版本''',
    'SELECT 1')
  FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'skill' AND COLUMN_NAME = 'display_version'
);
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;
