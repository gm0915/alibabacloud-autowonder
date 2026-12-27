-- SDLC 版本来源与父版本（工单 #59776）。
-- 背景：版本快照需区分人工编辑与 AI 生成，并记录 AI 优化所基于的来源流程与版本；
--       启用/停用也纳入版本记录，change_type 扩展 ENABLE/DISABLE。
-- 变更类型：新增列。
-- 影响对象：sdlc_version。
-- 兼容性：新列带默认值，存量行自动视为 MANUAL、无父版本；不改既有列语义。
-- 发布顺序：先执行本迁移，再发布服务端（未迁移时版本写入报未知列）。
-- 幂等：MySQL 的 ADD COLUMN 不支持 IF NOT EXISTS，重复执行会报列已存在。

ALTER TABLE `sdlc_version`
  ADD COLUMN `change_source` VARCHAR(16) NOT NULL DEFAULT 'MANUAL'
      COMMENT '变更来源：MANUAL/AI_GEN' AFTER `change_type`,
  ADD COLUMN `parent_sdlc_id` BIGINT UNSIGNED DEFAULT NULL
      COMMENT 'AI 优化来源流程 ID，人工编辑为 NULL' AFTER `change_source`,
  ADD COLUMN `parent_version_no` INT DEFAULT NULL
      COMMENT 'AI 优化基于的来源流程版本号，无父版本为 NULL' AFTER `parent_sdlc_id`;
