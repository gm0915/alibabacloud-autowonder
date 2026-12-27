-- SDLC 流程版本记录（工单 #70493）。
-- 背景：sdlc.version 仅用于乐观锁计数，sdlc_step 只保留当前有效行，配置改动无法追溯与回退。
-- 变更类型：新增表。
-- 影响对象：sdlc_version。
-- 兼容性：纯新增表，不改现有表结构，存量流程在首次内容变更时补记 BASELINE 版本。
-- 发布顺序：先执行本迁移，再发布服务端（未迁移时版本接口报数据库错误）。
-- 幂等：CREATE TABLE IF NOT EXISTS，可重复执行。

CREATE TABLE IF NOT EXISTS `sdlc_version` (
  `id`                 BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `tenant_id`          BIGINT UNSIGNED NOT NULL COMMENT '工作空间 ID，与 sdlc.tenant_id 一致',
  `sdlc_id`            BIGINT UNSIGNED NOT NULL COMMENT '所属 SDLC 流程 ID',
  `version_no`         INT NOT NULL COMMENT '流程内递增的内容版本号，从 1 开始',
  `status_at_capture`  VARCHAR(16) NOT NULL COMMENT '快照生成时的流程状态：DRAFT/ENABLED/DISABLED',
  `change_type`        VARCHAR(32) NOT NULL COMMENT 'CREATE/BASELINE/UPDATE_INFO/ADD_STEP/UPDATE_STEP/DELETE_STEP/REORDER_STEPS/ROLLBACK',
  `change_summary`     VARCHAR(512) DEFAULT NULL COMMENT '服务端自动生成的变更摘要',
  `content_hash`       CHAR(64) NOT NULL COMMENT 'configuration_json 的 SHA-256，用于无变化去重',
  `configuration_json` MEDIUMTEXT NOT NULL COMMENT '基础信息 + 全量步骤快照（不含数据库主键）',
  `creator_id`         BIGINT UNSIGNED DEFAULT NULL COMMENT '触发本次变更的用户 ID',
  `gmt_create`         DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  `gmt_modified`       DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  `is_deleted`         TINYINT(1) NOT NULL DEFAULT 0,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_sdlc_version` (`tenant_id`, `sdlc_id`, `version_no`),
  KEY `idx_sdlc_version_list` (`tenant_id`, `sdlc_id`, `version_no`)
) ENGINE=InnoDB AUTO_INCREMENT=10000 DEFAULT CHARSET=utf8mb4 COMMENT='SDLC 流程配置版本快照';
