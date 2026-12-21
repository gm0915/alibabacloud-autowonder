-- AI 会话固化的来源流程版本（工单 #59776）。
-- 背景：SDLC AI 优化在确认时新建流程，需标注「相对哪一版优化」。若等到确认时再取最新版本，
--       生成到确认之间源流程被修改会把父版本标成 AI 并未使用过的新版本，因此在会话创建时固化。
-- 变更类型：新增列。
-- 影响对象：ai_session。
-- 兼容性：新列为可空；存量会话无固化值时，确认链路回退为确认时最新版本。不改既有列语义。
-- 发布顺序：先执行本迁移，再发布服务端（未迁移时会话插入报未知列）。
-- 幂等：MySQL 的 ADD COLUMN 不支持 IF NOT EXISTS，重复执行会报列已存在。

ALTER TABLE `ai_session`
  ADD COLUMN `biz_ref_version_no` INT DEFAULT NULL
      COMMENT '会话创建时固化的来源流程版本号（AI 优化场景），无来源版本为 NULL' AFTER `biz_ref_id`;
