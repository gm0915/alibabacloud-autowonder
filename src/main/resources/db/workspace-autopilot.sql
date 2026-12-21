CREATE TABLE IF NOT EXISTS workspace_autopilot_config (
  tenant_id BIGINT NOT NULL PRIMARY KEY,
  enabled TINYINT NOT NULL DEFAULT 0,
  mode VARCHAR(16) NOT NULL DEFAULT 'DRY_RUN',
  poll_interval_seconds INT NOT NULL DEFAULT 20,
  max_dispatches_per_tick INT NOT NULL DEFAULT 3,
  cooldown_seconds INT NOT NULL DEFAULT 180,
  circuit_breaker_limit INT NOT NULL DEFAULT 3,
  auto_prepare_idle_cards TINYINT NOT NULL DEFAULT 1,
  max_prepares_per_tick INT NOT NULL DEFAULT 3,
  monitored_executor_ids_json TEXT,
  auto_start_new_executor_ids_json TEXT,
  scope_json MEDIUMTEXT,
  operator_user_id BIGINT,
  updated_by BIGINT,
  last_tick_at DATETIME(3),
  last_tick_summary_json TEXT,
  gmt_create DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  gmt_modified DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3)
);

CREATE TABLE IF NOT EXISTS workspace_autopilot_guard (
  tenant_id BIGINT NOT NULL,
  workitem_id BIGINT NOT NULL,
  muted TINYINT NOT NULL DEFAULT 0,
  mute_reason VARCHAR(512),
  muted_by BIGINT,
  last_auto_dispatch_at DATETIME(3),
  last_auto_version INT,
  last_decision_id BIGINT,
  consecutive_auto_count INT NOT NULL DEFAULT 0,
  circuit_broken TINYINT NOT NULL DEFAULT 0,
  failed_retry_count INT NOT NULL DEFAULT 0,
  gmt_create DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  gmt_modified DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (tenant_id, workitem_id)
);

CREATE TABLE IF NOT EXISTS workspace_autopilot_audit (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  tenant_id BIGINT NOT NULL,
  workitem_id BIGINT,
  workitem_title VARCHAR(512),
  executor_id BIGINT,
  executor_name VARCHAR(255),
  agent_id BIGINT,
  agent_name VARCHAR(255),
  actor_user_id BIGINT,
  event_type VARCHAR(64) NOT NULL,
  summary VARCHAR(1000) NOT NULL,
  details_json TEXT,
  created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3)
);
