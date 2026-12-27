-- H2 版 sdlc_version 建表语句，镜像 docs/migrations/V100__sdlc_version_history.sql 的列与唯一键；
-- sdlc 头表只保留回退乐观锁更新所需字段。
CREATE TABLE IF NOT EXISTS sdlc (
    id                   BIGINT       NOT NULL,
    tenant_id            BIGINT       NOT NULL,
    name                 VARCHAR(128) NOT NULL,
    description          CLOB         DEFAULT NULL,
    work_type            VARCHAR(32)  DEFAULT NULL,
    stage_timing_enabled TINYINT      NOT NULL DEFAULT 0,
    status               VARCHAR(16)  NOT NULL,
    is_default           TINYINT      NOT NULL DEFAULT 0,
    entry_step_id        BIGINT       DEFAULT NULL,
    creator_id           BIGINT       DEFAULT NULL,
    modifier_id          BIGINT       DEFAULT NULL,
    version              INT          NOT NULL DEFAULT 0,
    gmt_create           TIMESTAMP    DEFAULT NULL,
    gmt_modified         TIMESTAMP    DEFAULT NULL,
    is_deleted           TINYINT      NOT NULL DEFAULT 0,
    PRIMARY KEY (id)
);

CREATE TABLE IF NOT EXISTS sdlc_version (
    id                   BIGINT       NOT NULL AUTO_INCREMENT,
    tenant_id            BIGINT       NOT NULL,
    sdlc_id              BIGINT       NOT NULL,
    version_no           INT          NOT NULL,
    status_at_capture    VARCHAR(16)  NOT NULL,
    change_type          VARCHAR(32)  NOT NULL,
    change_source        VARCHAR(16)  NOT NULL DEFAULT 'MANUAL',
    parent_sdlc_id       BIGINT       DEFAULT NULL,
    parent_version_no    INT          DEFAULT NULL,
    change_summary       VARCHAR(512) DEFAULT NULL,
    content_hash         CHAR(64)     NOT NULL,
    configuration_json   CLOB         NOT NULL,
    creator_id           BIGINT       DEFAULT NULL,
    gmt_create           TIMESTAMP    DEFAULT CURRENT_TIMESTAMP,
    gmt_modified         TIMESTAMP    DEFAULT CURRENT_TIMESTAMP,
    is_deleted           TINYINT      NOT NULL DEFAULT 0,
    PRIMARY KEY (id),
    CONSTRAINT uk_sdlc_version UNIQUE (tenant_id, sdlc_id, version_no)
);

-- 与线上一致：自增从 10000 起步
ALTER TABLE sdlc_version ALTER COLUMN id RESTART WITH 10000;