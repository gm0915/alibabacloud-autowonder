-- 空间工单执行审批与协同讨论（#71782）
-- 规则版本采用发布即不可变；讨论按 (tenant_id, workitem_id) 唯一；批准凭据与派发绑定可回查。
-- 发布顺序：执行本文件建立缺失表，再执行 V166 补齐审批和 Chief 来源字段，最后发布应用。

CREATE TABLE IF NOT EXISTS `workitem_approval_policy` (
  `id`          BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `tenant_id`   BIGINT UNSIGNED NOT NULL,
  `version_no`  INT             NOT NULL,
  `status`      VARCHAR(16)     NOT NULL COMMENT 'PUBLISHED/DISABLED',
  `reason`      VARCHAR(1000)   DEFAULT NULL,
  `created_by`  BIGINT UNSIGNED NOT NULL,
  `published_at` DATETIME(3)    NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  `gmt_create`  DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_approval_policy_version` (`tenant_id`, `version_no`),
  KEY `idx_approval_policy_published` (`tenant_id`, `status`, `version_no`)
) ENGINE=InnoDB AUTO_INCREMENT=10000 DEFAULT CHARSET=utf8mb4 COMMENT='工单执行审批规则版本';

CREATE TABLE IF NOT EXISTS `workitem_approval_module` (
  `id`                BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `policy_id`         BIGINT UNSIGNED NOT NULL,
  `module_key`        VARCHAR(64)     NOT NULL,
  `name`              VARCHAR(128)    NOT NULL,
  `scope_text`        TEXT            NOT NULL,
  `include_examples`  TEXT            DEFAULT NULL,
  `exclude_examples`  TEXT            DEFAULT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_approval_module_key` (`policy_id`, `module_key`)
) ENGINE=InnoDB AUTO_INCREMENT=10000 DEFAULT CHARSET=utf8mb4 COMMENT='审批规则模块';

CREATE TABLE IF NOT EXISTS `workitem_approval_group` (
  `id`               BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `policy_id`        BIGINT UNSIGNED NOT NULL,
  `group_key`        VARCHAR(64)     NOT NULL COMMENT 'MODULE:<moduleKey>/FALLBACK/PROTECTED:<key>',
  `rule_type`        VARCHAR(16)     NOT NULL COMMENT 'ANY/N_OF_M/ALL',
  `threshold`        INT             NOT NULL DEFAULT 1,
  `required_user_id` BIGINT UNSIGNED DEFAULT NULL,
  `fallback_group`   TINYINT         NOT NULL DEFAULT 0,
  `protected_group`  TINYINT         NOT NULL DEFAULT 0,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_approval_group_key` (`policy_id`, `group_key`)
) ENGINE=InnoDB AUTO_INCREMENT=10000 DEFAULT CHARSET=utf8mb4 COMMENT='审批组与通过规则';

CREATE TABLE IF NOT EXISTS `workitem_approval_group_member` (
  `id`        BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `group_id`  BIGINT UNSIGNED NOT NULL,
  `user_id`   BIGINT UNSIGNED NOT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_approval_group_member` (`group_id`, `user_id`)
) ENGINE=InnoDB AUTO_INCREMENT=10000 DEFAULT CHARSET=utf8mb4 COMMENT='审批组成员';

CREATE TABLE IF NOT EXISTS `workitem_module_classification` (
  `id`                 BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `tenant_id`          BIGINT UNSIGNED NOT NULL,
  `workitem_id`        BIGINT UNSIGNED NOT NULL,
  `policy_version`     INT             NOT NULL,
  `input_digest`       VARCHAR(64)     NOT NULL,
  `chief_agent_id`     BIGINT UNSIGNED NOT NULL,
  `capability_version` VARCHAR(128)    NOT NULL,
  `status`             VARCHAR(16)     NOT NULL COMMENT 'SUCCESS/UNKNOWN/FAILED',
  `result_json`        TEXT            DEFAULT NULL,
  `evidence_json`      TEXT            DEFAULT NULL,
  `created_by`         BIGINT UNSIGNED NOT NULL DEFAULT 0,
  `gmt_create`         DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (`id`),
  KEY `idx_classification_lookup` (`tenant_id`, `workitem_id`, `policy_version`, `status`, `id`)
) ENGINE=InnoDB AUTO_INCREMENT=10000 DEFAULT CHARSET=utf8mb4 COMMENT='Chief 模块分类记录（原始结果不可覆盖）';

CREATE TABLE IF NOT EXISTS `workitem_execution_spec` (
  `id`             BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `tenant_id`      BIGINT UNSIGNED NOT NULL,
  `workitem_id`    BIGINT UNSIGNED NOT NULL,
  `spec_no`        INT             NOT NULL,
  `content_digest` VARCHAR(64)     NOT NULL,
  `payload_json`   MEDIUMTEXT      NOT NULL,
  `status`         VARCHAR(16)     NOT NULL DEFAULT 'FROZEN',
  `created_by`     BIGINT UNSIGNED NOT NULL,
  `gmt_create`     DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_execution_spec_no` (`tenant_id`, `workitem_id`, `spec_no`),
  KEY `idx_execution_spec_digest` (`tenant_id`, `workitem_id`, `content_digest`)
) ENGINE=InnoDB AUTO_INCREMENT=10000 DEFAULT CHARSET=utf8mb4 COMMENT='不可变执行版本 ExecutionSpec';

CREATE TABLE IF NOT EXISTS `workitem_approval_round` (
  `id`            BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `tenant_id`     BIGINT UNSIGNED NOT NULL,
  `workitem_id`   BIGINT UNSIGNED NOT NULL,
  `spec_id`       BIGINT UNSIGNED NOT NULL,
  `policy_version` INT            NOT NULL,
  `round_no`      INT             NOT NULL,
  `status`        VARCHAR(32)     NOT NULL COMMENT 'PENDING/APPROVED/REJECTED/CHANGES_REQUESTED/CANCELED',
  `created_by`    BIGINT UNSIGNED NOT NULL,
  `gmt_create`    DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_approval_round_no` (`tenant_id`, `workitem_id`, `round_no`),
  KEY `idx_approval_round_status` (`tenant_id`, `workitem_id`, `status`)
) ENGINE=InnoDB AUTO_INCREMENT=10000 DEFAULT CHARSET=utf8mb4 COMMENT='审批轮次';

CREATE TABLE IF NOT EXISTS `workitem_approval_vote` (
  `id`         BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `round_id`   BIGINT UNSIGNED NOT NULL,
  `group_key`  VARCHAR(64)     NOT NULL,
  `voter_id`   BIGINT UNSIGNED NOT NULL,
  `decision`   VARCHAR(24)     NOT NULL COMMENT 'APPROVE/REJECT/CHANGES_REQUESTED',
  `reason`     VARCHAR(2000)   DEFAULT NULL,
  `lifecycle_version` BIGINT NOT NULL DEFAULT 0,
  `gmt_create` DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_approval_vote` (`round_id`, `group_key`, `voter_id`)
) ENGINE=InnoDB AUTO_INCREMENT=10000 DEFAULT CHARSET=utf8mb4 COMMENT='审批票（按组留票，不跨组套用）';

CREATE TABLE IF NOT EXISTS `workitem_approval_grant` (
  `id`             BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `tenant_id`      BIGINT UNSIGNED NOT NULL,
  `workitem_id`    BIGINT UNSIGNED NOT NULL,
  `round_id`       BIGINT UNSIGNED NOT NULL,
  `spec_id`        BIGINT UNSIGNED NOT NULL,
  `policy_version` INT             NOT NULL,
  `spec_digest`    VARCHAR(64)     NOT NULL,
  `expires_at`     DATETIME(3)     NOT NULL,
  `status`         VARCHAR(16)     NOT NULL COMMENT 'ACTIVE/REVOKED/EXPIRED/STALE',
  `revoked_reason` VARCHAR(1000)   DEFAULT NULL,
  `gmt_create`     DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_approval_grant_round` (`round_id`),
  KEY `idx_approval_grant_active` (`tenant_id`, `workitem_id`, `status`, `expires_at`, `id`)
) ENGINE=InnoDB AUTO_INCREMENT=10000 DEFAULT CHARSET=utf8mb4 COMMENT='业务批准凭据 WorkitemApprovalGrant';

CREATE TABLE IF NOT EXISTS `dispatch_approval_binding` (
  `id`          BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `tenant_id`   BIGINT UNSIGNED NOT NULL,
  `dispatch_id` BIGINT UNSIGNED NOT NULL,
  `grant_id`    BIGINT UNSIGNED NOT NULL,
  `spec_digest` VARCHAR(64)     NOT NULL,
  `gmt_create`  DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_dispatch_approval_binding` (`dispatch_id`)
) ENGINE=InnoDB AUTO_INCREMENT=10000 DEFAULT CHARSET=utf8mb4 COMMENT='派发与批准凭据绑定（审计链）';

CREATE TABLE IF NOT EXISTS `workitem_discussion` (
  `id`                BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `tenant_id`         BIGINT UNSIGNED NOT NULL,
  `workitem_id`       BIGINT UNSIGNED NOT NULL,
  `discussion_key`    VARCHAR(64)     NOT NULL COMMENT '不可猜测的公开定位 ID，不是授权凭据',
  `lifecycle`         VARCHAR(16)     NOT NULL DEFAULT 'OPEN' COMMENT 'OPEN/READ_ONLY',
  `lifecycle_version` BIGINT          NOT NULL DEFAULT 1,
  `closed_reason`     VARCHAR(64)     DEFAULT NULL,
  `closed_at`         DATETIME(3)     DEFAULT NULL,
  `created_by`        BIGINT UNSIGNED NOT NULL,
  `gmt_create`        DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  `gmt_modified`      DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_discussion_workitem` (`tenant_id`, `workitem_id`),
  UNIQUE KEY `uk_discussion_key` (`discussion_key`)
) ENGINE=InnoDB AUTO_INCREMENT=10000 DEFAULT CHARSET=utf8mb4 COMMENT='每工单唯一讨论';

CREATE TABLE IF NOT EXISTS `workitem_discussion_participant` (
  `id`            BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `discussion_id` BIGINT UNSIGNED NOT NULL,
  `user_id`       BIGINT UNSIGNED NOT NULL,
  `role`          VARCHAR(24)     NOT NULL DEFAULT 'MEMBER' COMMENT 'CREATOR/MEMBER/APPROVER',
  `last_read_message_id` BIGINT UNSIGNED NOT NULL DEFAULT 0,
  `gmt_create`    DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_discussion_participant` (`discussion_id`, `user_id`)
) ENGINE=InnoDB AUTO_INCREMENT=10000 DEFAULT CHARSET=utf8mb4 COMMENT='讨论参与资格';

CREATE TABLE IF NOT EXISTS `workitem_discussion_message` (
  `id`              BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `tenant_id`       BIGINT UNSIGNED NOT NULL,
  `discussion_id`   BIGINT UNSIGNED NOT NULL,
  `sender_type`     VARCHAR(16)     NOT NULL COMMENT 'HUMAN/CHIEF/SYSTEM',
  `sender_id`       BIGINT UNSIGNED NOT NULL DEFAULT 0,
  `kind`            VARCHAR(16)     NOT NULL DEFAULT 'TEXT',
  `content`         MEDIUMTEXT      DEFAULT NULL,
  `reply_to_id`     BIGINT UNSIGNED DEFAULT NULL,
  `attachment_refs` TEXT            DEFAULT NULL,
  `client_msg_id`   VARCHAR(64)     NOT NULL,
  `lifecycle_version` BIGINT NOT NULL DEFAULT 0,
  `revoked_at`      DATETIME(3)     DEFAULT NULL,
  `gmt_create`      DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_discussion_message_idem` (`discussion_id`, `client_msg_id`),
  KEY `idx_discussion_message_page` (`discussion_id`, `id`),
  KEY `idx_discussion_message_sender` (`discussion_id`, `sender_id`, `id`)
) ENGINE=InnoDB AUTO_INCREMENT=10000 DEFAULT CHARSET=utf8mb4 COMMENT='讨论消息（发送后不可原位编辑）';
