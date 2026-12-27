CREATE TABLE IF NOT EXISTS prd_design_publication (
  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  workspace_id BIGINT UNSIGNED NOT NULL,
  workitem_id BIGINT UNSIGNED NOT NULL,
  agent_id BIGINT UNSIGNED NOT NULL,
  creator_id BIGINT UNSIGNED NOT NULL,
  request_id VARCHAR(100) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  mode VARCHAR(16) NOT NULL,
  expected_artifact_id BIGINT UNSIGNED NULL,
  publication_id BIGINT UNSIGNED NULL,
  version_no INT UNSIGNED NOT NULL,
  version_id BIGINT UNSIGNED NOT NULL,
  design_digest CHAR(64) NOT NULL,
  markdown MEDIUMTEXT NOT NULL,
  conversation_id BIGINT UNSIGNED NOT NULL,
  executor_id BIGINT UNSIGNED NOT NULL,
  source_key VARCHAR(64) NOT NULL,
  repo_id BIGINT UNSIGNED NOT NULL,
  repo_url VARCHAR(1024) NOT NULL,
  route VARCHAR(2048) NOT NULL,
  runtime_revision BIGINT NULL,
  upload_ref VARCHAR(512) NOT NULL,
  oss_ref VARCHAR(512) NULL,
  commit_sha VARCHAR(64) NULL,
  sha256 CHAR(64) NULL,
  archive_size BIGINT NULL,
  status VARCHAR(16) NOT NULL,
  error_key VARCHAR(48) NULL,
  locked TINYINT(1) NOT NULL DEFAULT 0,
  published_at DATETIME(3) NULL,
  deadline DATETIME(3) NOT NULL,
  next_check DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (id),
  UNIQUE KEY uk_prd_publication_request (workspace_id, workitem_id, creator_id, request_id),
  KEY idx_prd_publication_agent (workspace_id, workitem_id, agent_id, id),
  KEY idx_prd_publication_source (workspace_id, conversation_id, source_key, id),
  KEY idx_prd_publication_pending (status, next_check)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS prd_design_handoff_publication (
  review_id BIGINT UNSIGNED NOT NULL,
  artifact_id BIGINT UNSIGNED NOT NULL,
  PRIMARY KEY (review_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS prd_publication_source_check (
  artifact_id BIGINT UNSIGNED NOT NULL PRIMARY KEY,
  checked_turn BIGINT NOT NULL,
  checked_attempt INT NOT NULL,
  clean TINYINT NOT NULL,
  request_turn BIGINT NULL,
  request_attempt INT NULL,
  check_id CHAR(32) NULL,
  retry_at DATETIME(3) NOT NULL
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
