-- 普通工单执行异常主动通知：观测账本、持久事实与共享上线水位。
-- 通知去重独立于站内通知的已读/删除状态；事实行与生命周期写入同事务，用于重启后的可恢复消费。

CREATE TABLE IF NOT EXISTS `workitem_execution_alert_state` (
  `id`                 BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `tenant_id`          BIGINT UNSIGNED NOT NULL,
  `workitem_id`        BIGINT UNSIGNED NOT NULL,
  `dispatch_id`        BIGINT UNSIGNED DEFAULT NULL COMMENT '最近一次被观测的工单派发（单调不回退）',
  `alert_condition`   VARCHAR(16)     NOT NULL DEFAULT 'OK' COMMENT 'OK/STUCK',
  `episode_open`       TINYINT         NOT NULL DEFAULT 0 COMMENT '当前是否处于异常区间',
  `episode_key`        VARCHAR(128)    DEFAULT NULL COMMENT '异常区间锚点（派发+状态或派发+停滞起点）',
  `notified`           TINYINT         NOT NULL DEFAULT 0 COMMENT '当前区间是否已生成通知（含基线抑制）',
  `episode_started_at` DATETIME(3)     DEFAULT NULL,
  `idle_anchor`        DATETIME(3)     DEFAULT NULL COMMENT '最近一次可确认的进展时间',
  `last_observed_at`   DATETIME(3)     DEFAULT NULL,
  `version`            INT             NOT NULL DEFAULT 0,
  `gmt_create`         DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  `gmt_modified`       DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_alert_state_subject` (`tenant_id`, `workitem_id`),
  KEY `idx_alert_state_open` (`episode_open`, `workitem_id`)
) ENGINE=InnoDB AUTO_INCREMENT=10000 DEFAULT CHARSET=utf8mb4 COMMENT='工单执行异常观测账本';

CREATE TABLE IF NOT EXISTS `workitem_execution_alert_fact` (
  `id`                BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
  `tenant_id`         BIGINT UNSIGNED NOT NULL,
  `workitem_id`       BIGINT UNSIGNED NOT NULL,
  `dispatch_id`       BIGINT UNSIGNED DEFAULT NULL,
  `source`            VARCHAR(32)     NOT NULL COMMENT 'DISPATCH_TERMINAL/STATUS_CATEGORY/WORKITEM_CATEGORY',
  `source_revision`   VARCHAR(160)    NOT NULL COMMENT '来源修订号，保证同一事实只落一行',
  `condition_status`  VARCHAR(32)     DEFAULT NULL COMMENT '失败终态或目标分类',
  `source_time`       DATETIME(3)     NOT NULL COMMENT '事实发生时间（提交时间）',
  `processed`         TINYINT         NOT NULL DEFAULT 0,
  `notified`          TINYINT         NOT NULL DEFAULT 0,
  `gmt_create`        DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_alert_fact_revision` (`tenant_id`, `source`, `source_revision`),
  KEY `idx_alert_fact_pending` (`processed`, `id`),
  KEY `idx_alert_fact_subject` (`tenant_id`, `workitem_id`, `id`)
) ENGINE=InnoDB AUTO_INCREMENT=10000 DEFAULT CHARSET=utf8mb4 COMMENT='工单执行异常持久事实';

CREATE TABLE IF NOT EXISTS `workitem_execution_alert_watermark` (
  `id`              TINYINT UNSIGNED NOT NULL,
  `activation_time` DATETIME(3)      NOT NULL COMMENT '共享上线水位（与 gmt_modified 同一数据库时钟），仅首次启用时写入',
  `gmt_modified`    DATETIME(3)      NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  PRIMARY KEY (`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='工单执行异常上线水位';

-- 扫描为增量索引查询：仅新增索引，不改动既有列。
ALTER TABLE `dispatch` ADD KEY `idx_dispatch_alert_scan` (`is_deleted`, `status`, `gmt_modified`, `id`);
ALTER TABLE `workitem` ADD KEY `idx_workitem_alert_status_node` (`status_node_id`, `is_deleted`, `tenant_id`);
ALTER TABLE `status_node` ADD KEY `idx_status_node_alert_category` (`category`, `id`);
