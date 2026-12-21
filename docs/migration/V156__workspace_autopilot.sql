-- Workspace-level Slot Autopilot configuration, workitem guards, and audit logs.
CREATE TABLE IF NOT EXISTS `workspace_autopilot_config` (
  `tenant_id` BIGINT NOT NULL COMMENT '工作空间 ID',
  `enabled` TINYINT(1) NOT NULL DEFAULT 0 COMMENT '是否启用后台自动调度',
  `mode` VARCHAR(16) NOT NULL DEFAULT 'DRY_RUN' COMMENT 'DRY_RUN / LIVE',
  `poll_interval_seconds` INT NOT NULL DEFAULT 20 COMMENT '调度周期（秒）',
  `max_dispatches_per_tick` INT NOT NULL DEFAULT 3 COMMENT '单轮最大自动派发数',
  `cooldown_seconds` INT NOT NULL DEFAULT 180 COMMENT '同工单连续自动派发冷却时间（秒）',
  `circuit_breaker_limit` INT NOT NULL DEFAULT 3 COMMENT '同工单连续自动推进熔断阈值',
  `auto_prepare_idle_cards` TINYINT(1) NOT NULL DEFAULT 1 COMMENT '是否受控预热待生成决策卡',
  `max_prepares_per_tick` INT NOT NULL DEFAULT 3 COMMENT '单轮最大决策卡预热数',
  `monitored_executor_ids_json` TEXT DEFAULT NULL COMMENT '纳管执行器 ID 列表 JSON',
  `auto_start_new_executor_ids_json` TEXT DEFAULT NULL COMMENT '允许接新单（NEW）的执行器 ID 列表 JSON',
  `scope_json` MEDIUMTEXT DEFAULT NULL COMMENT '工单调度范围配置 JSON',
  `operator_user_id` BIGINT DEFAULT NULL COMMENT '最近开启/授权自动调度的空间成员 ID',
  `updated_by` BIGINT DEFAULT NULL COMMENT '最近修改配置的用户 ID',
  `last_tick_at` DATETIME(3) DEFAULT NULL COMMENT '最近一次调度执行时间',
  `last_tick_summary_json` TEXT DEFAULT NULL COMMENT '最近一次调度摘要 JSON',
  `gmt_create` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  `gmt_modified` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  PRIMARY KEY (`tenant_id`),
  KEY `idx_autopilot_config_enabled` (`enabled`, `last_tick_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='空间级执行器槽位自动调度配置';

CREATE TABLE IF NOT EXISTS `workspace_autopilot_guard` (
  `tenant_id` BIGINT NOT NULL COMMENT '工作空间 ID',
  `workitem_id` BIGINT NOT NULL COMMENT '工单 ID',
  `muted` TINYINT(1) NOT NULL DEFAULT 0 COMMENT '是否静音（移出待人类处理队列且不自动推进）',
  `mute_reason` VARCHAR(512) DEFAULT NULL COMMENT '静音原因',
  `muted_by` BIGINT DEFAULT NULL COMMENT '静音操作人 ID',
  `last_auto_dispatch_at` DATETIME(3) DEFAULT NULL COMMENT '最近一次自动派发时间',
  `last_auto_version` INT DEFAULT NULL COMMENT '最近一次自动派发时的工单版本',
  `last_decision_id` BIGINT DEFAULT NULL COMMENT '最近一次自动派发对应的决策卡 ID',
  `consecutive_auto_count` INT NOT NULL DEFAULT 0 COMMENT '连续自动派发计数',
  `circuit_broken` TINYINT(1) NOT NULL DEFAULT 0 COMMENT '是否已触发防空跑熔断',
  `failed_retry_count` INT NOT NULL DEFAULT 0 COMMENT '连续异常重试计数',
  `gmt_create` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  `gmt_modified` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  PRIMARY KEY (`tenant_id`, `workitem_id`),
  KEY `idx_autopilot_guard_muted` (`tenant_id`, `muted`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='自动调度工单级防空跑保护与静音状态';

CREATE TABLE IF NOT EXISTS `workspace_autopilot_audit` (
  `id` BIGINT NOT NULL AUTO_INCREMENT,
  `tenant_id` BIGINT NOT NULL COMMENT '工作空间 ID',
  `workitem_id` BIGINT DEFAULT NULL COMMENT '工单 ID',
  `workitem_title` VARCHAR(512) DEFAULT NULL COMMENT '工单标题快照',
  `executor_id` BIGINT DEFAULT NULL COMMENT '执行器 ID',
  `executor_name` VARCHAR(255) DEFAULT NULL COMMENT '执行器名称快照',
  `agent_id` BIGINT DEFAULT NULL COMMENT '数字员工 ID',
  `agent_name` VARCHAR(255) DEFAULT NULL COMMENT '数字员工名称快照',
  `actor_user_id` BIGINT DEFAULT NULL COMMENT '操作人/授权人用户 ID',
  `event_type` VARCHAR(64) NOT NULL COMMENT '事件类型',
  `summary` VARCHAR(1000) NOT NULL COMMENT '人类可读摘要',
  `details_json` TEXT DEFAULT NULL COMMENT '结构化扩展详情 JSON',
  `created_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (`id`),
  KEY `idx_autopilot_audit_tenant_time` (`tenant_id`, `created_at` DESC),
  KEY `idx_autopilot_audit_workitem` (`tenant_id`, `workitem_id`, `id` DESC)
) ENGINE=InnoDB AUTO_INCREMENT=10000 DEFAULT CHARSET=utf8mb4 COMMENT='自动调度与人工拍板审计流水';
