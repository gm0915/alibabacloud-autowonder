-- H2 版 agent / agent_version / agent_skill 建表语句，
-- 按 docs/autowonder-schema.sql 裁剪出能力有效引用查询所需的列与唯一键，
-- 仅用于 AgentSkillDao.listActiveRefsBySkillId 的 DAO 层回归测试。
CREATE TABLE IF NOT EXISTS agent (
    id                 BIGINT       NOT NULL AUTO_INCREMENT,
    tenant_id          BIGINT       NOT NULL,
    name               VARCHAR(128) NOT NULL,
    status             VARCHAR(20)  NOT NULL DEFAULT 'DRAFT',
    online_version_id  BIGINT       DEFAULT NULL,
    editing_version_id BIGINT       DEFAULT NULL,
    latest_version_no  INT          NOT NULL DEFAULT 0,
    is_deleted         TINYINT      NOT NULL DEFAULT 0,
    version            INT          NOT NULL DEFAULT 0,
    PRIMARY KEY (id)
);

CREATE TABLE IF NOT EXISTS agent_version (
    id         BIGINT      NOT NULL AUTO_INCREMENT,
    tenant_id  BIGINT      NOT NULL,
    agent_id   BIGINT      NOT NULL,
    version_no INT         NOT NULL,
    status     VARCHAR(20) NOT NULL DEFAULT 'DRAFT',
    is_deleted TINYINT     NOT NULL DEFAULT 0,
    version    INT         NOT NULL DEFAULT 0,
    PRIMARY KEY (id),
    CONSTRAINT uk_agent_skill_ref_agent_ver UNIQUE (agent_id, version_no)
);

CREATE TABLE IF NOT EXISTS agent_skill (
    id               BIGINT  NOT NULL AUTO_INCREMENT,
    tenant_id        BIGINT  NOT NULL,
    agent_version_id BIGINT  NOT NULL,
    skill_id         BIGINT  NOT NULL,
    PRIMARY KEY (id),
    CONSTRAINT uk_agent_skill_ref_ver_skill UNIQUE (agent_version_id, skill_id)
);

CREATE INDEX IF NOT EXISTS idx_agent_skill_ref_skill ON agent_skill (tenant_id, skill_id);
