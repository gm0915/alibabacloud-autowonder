package com.aliyun.autowonder.approval;

import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;

import java.sql.Timestamp;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** Executes the real DAO SQL against an in-memory MySQL-mode schema. */
class ApprovalSqlTest {

    private static JdbcTemplate jdbc;
    private static ApprovalDao approvals;
    private static DiscussionDao discussions;

    private static final String[] DDL = {
            "CREATE TABLE workitem_approval_policy (id BIGINT AUTO_INCREMENT PRIMARY KEY, tenant_id BIGINT NOT NULL, version_no INT NOT NULL, status VARCHAR(16) NOT NULL, reason VARCHAR(1000), created_by BIGINT NOT NULL, published_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP, gmt_create TIMESTAMP DEFAULT CURRENT_TIMESTAMP, UNIQUE (tenant_id, version_no))",
            "CREATE TABLE workitem_approval_module (id BIGINT AUTO_INCREMENT PRIMARY KEY, policy_id BIGINT NOT NULL, module_key VARCHAR(64) NOT NULL, name VARCHAR(128) NOT NULL, scope_text CLOB NOT NULL, include_examples CLOB, exclude_examples CLOB, UNIQUE (policy_id, module_key))",
            "CREATE TABLE workitem_approval_group (id BIGINT AUTO_INCREMENT PRIMARY KEY, policy_id BIGINT NOT NULL, group_key VARCHAR(64) NOT NULL, rule_type VARCHAR(16) NOT NULL, threshold INT NOT NULL, required_user_id BIGINT, fallback_group TINYINT NOT NULL DEFAULT 0, protected_group TINYINT NOT NULL DEFAULT 0, UNIQUE (policy_id, group_key))",
            "CREATE TABLE workitem_approval_group_member (id BIGINT AUTO_INCREMENT PRIMARY KEY, group_id BIGINT NOT NULL, user_id BIGINT NOT NULL, UNIQUE (group_id, user_id))",
            "CREATE TABLE workitem_module_classification (id BIGINT AUTO_INCREMENT PRIMARY KEY, tenant_id BIGINT NOT NULL, workitem_id BIGINT NOT NULL, policy_version INT NOT NULL, input_digest VARCHAR(64) NOT NULL, chief_agent_id BIGINT NOT NULL, chief_agent_version_id BIGINT, capability_version VARCHAR(128) NOT NULL, status VARCHAR(16) NOT NULL, result_json CLOB, evidence_json CLOB, created_by BIGINT NOT NULL, gmt_create TIMESTAMP DEFAULT CURRENT_TIMESTAMP)",
            "CREATE TABLE workitem_execution_spec (id BIGINT AUTO_INCREMENT PRIMARY KEY, tenant_id BIGINT NOT NULL, workitem_id BIGINT NOT NULL, spec_no INT NOT NULL, content_digest VARCHAR(64) NOT NULL, payload_json CLOB NOT NULL, status VARCHAR(16) NOT NULL DEFAULT 'FROZEN', created_by BIGINT NOT NULL, gmt_create TIMESTAMP DEFAULT CURRENT_TIMESTAMP, UNIQUE (tenant_id, workitem_id, spec_no))",
            "CREATE TABLE workitem_approval_round (id BIGINT AUTO_INCREMENT PRIMARY KEY, tenant_id BIGINT NOT NULL, workitem_id BIGINT NOT NULL, spec_id BIGINT NOT NULL, policy_version INT NOT NULL, round_no INT NOT NULL, selected_group_keys_json CLOB, status VARCHAR(32) NOT NULL, created_by BIGINT NOT NULL, gmt_create TIMESTAMP DEFAULT CURRENT_TIMESTAMP, UNIQUE (tenant_id, workitem_id, round_no))",
            "CREATE TABLE workitem_approval_vote (id BIGINT AUTO_INCREMENT PRIMARY KEY, round_id BIGINT NOT NULL, group_key VARCHAR(64) NOT NULL, voter_id BIGINT NOT NULL, decision VARCHAR(24) NOT NULL, reason VARCHAR(2000), lifecycle_version BIGINT NOT NULL DEFAULT 0, gmt_create TIMESTAMP DEFAULT CURRENT_TIMESTAMP, UNIQUE (round_id, group_key, voter_id))",
            "CREATE TABLE workitem_approval_grant (id BIGINT AUTO_INCREMENT PRIMARY KEY, tenant_id BIGINT NOT NULL, workitem_id BIGINT NOT NULL, round_id BIGINT NOT NULL, spec_id BIGINT NOT NULL, policy_version INT NOT NULL, spec_digest VARCHAR(64) NOT NULL, expires_at TIMESTAMP NOT NULL, status VARCHAR(16) NOT NULL, revoked_reason VARCHAR(1000), gmt_create TIMESTAMP DEFAULT CURRENT_TIMESTAMP, UNIQUE (round_id))",
            "CREATE TABLE dispatch_approval_binding (id BIGINT AUTO_INCREMENT PRIMARY KEY, tenant_id BIGINT NOT NULL, dispatch_id BIGINT NOT NULL, grant_id BIGINT NOT NULL, spec_digest VARCHAR(64) NOT NULL, gmt_create TIMESTAMP DEFAULT CURRENT_TIMESTAMP, UNIQUE (dispatch_id))",
            "CREATE TABLE workitem_discussion (id BIGINT AUTO_INCREMENT PRIMARY KEY, tenant_id BIGINT NOT NULL, workitem_id BIGINT NOT NULL, discussion_key VARCHAR(64) NOT NULL, lifecycle VARCHAR(16) NOT NULL DEFAULT 'OPEN', lifecycle_version BIGINT NOT NULL DEFAULT 1, closed_reason VARCHAR(64), closed_at TIMESTAMP, created_by BIGINT NOT NULL, gmt_create TIMESTAMP DEFAULT CURRENT_TIMESTAMP, gmt_modified TIMESTAMP DEFAULT CURRENT_TIMESTAMP, UNIQUE (tenant_id, workitem_id), UNIQUE (discussion_key))",
            "CREATE TABLE workitem_discussion_participant (id BIGINT AUTO_INCREMENT PRIMARY KEY, discussion_id BIGINT NOT NULL, user_id BIGINT NOT NULL, role VARCHAR(24) NOT NULL DEFAULT 'MEMBER', last_read_message_id BIGINT NOT NULL DEFAULT 0, gmt_create TIMESTAMP DEFAULT CURRENT_TIMESTAMP, UNIQUE (discussion_id, user_id))",
            "CREATE TABLE workitem_discussion_message (id BIGINT AUTO_INCREMENT PRIMARY KEY, tenant_id BIGINT NOT NULL, discussion_id BIGINT NOT NULL, sender_type VARCHAR(16) NOT NULL, sender_id BIGINT NOT NULL DEFAULT 0, kind VARCHAR(16) NOT NULL DEFAULT 'TEXT', content CLOB, mentions CLOB, chief_action VARCHAR(16), chief_request_id VARCHAR(128), source_content_hash CHAR(64), reply_to_id BIGINT, attachment_refs CLOB, client_msg_id VARCHAR(64) NOT NULL, lifecycle_version BIGINT NOT NULL DEFAULT 0, revoked_at TIMESTAMP, gmt_create TIMESTAMP DEFAULT CURRENT_TIMESTAMP, UNIQUE (discussion_id, client_msg_id))",
            "CREATE TABLE workitem (id BIGINT PRIMARY KEY, tenant_id BIGINT NOT NULL, title VARCHAR(255), content_md CLOB, status_node_id BIGINT, sdlc_id BIGINT, assignee_type VARCHAR(16), assignee_ref BIGINT, assign_operator_id BIGINT, current_step_id BIGINT, is_deleted TINYINT NOT NULL DEFAULT 0)",
            "CREATE TABLE agent (id BIGINT PRIMARY KEY, tenant_id BIGINT NOT NULL, online_version_id BIGINT, is_deleted TINYINT NOT NULL DEFAULT 0)",
            "CREATE TABLE agent_version (id BIGINT PRIMARY KEY, tenant_id BIGINT, role_name VARCHAR(128), role_code VARCHAR(64), business_background CLOB, responsibilities CLOB, identity_json CLOB, is_deleted TINYINT DEFAULT 0)",
            "CREATE TABLE repo (id BIGINT PRIMARY KEY, tenant_id BIGINT, name VARCHAR(128), url VARCHAR(512), default_branch VARCHAR(128), design_base_branch VARCHAR(128), description VARCHAR(512), version INT, is_deleted TINYINT DEFAULT 0)",
            "CREATE TABLE agent_skill (id BIGINT AUTO_INCREMENT PRIMARY KEY, tenant_id BIGINT, agent_version_id BIGINT, skill_id BIGINT)",
            "CREATE TABLE agent_memory_ref (id BIGINT AUTO_INCREMENT PRIMARY KEY, tenant_id BIGINT, agent_version_id BIGINT, memory_id BIGINT)",
            "CREATE TABLE memory (id BIGINT PRIMARY KEY, tenant_id BIGINT, status VARCHAR(16), content_md CLOB, is_deleted TINYINT DEFAULT 0)",
            "CREATE TABLE memory_change (id BIGINT AUTO_INCREMENT PRIMARY KEY, tenant_id BIGINT, actor_type VARCHAR(32), idempotency_key VARCHAR(256))",
            "CREATE TABLE skill (id BIGINT PRIMARY KEY, tenant_id BIGINT, type VARCHAR(16), name VARCHAR(128), description CLOB, version INT, package_md5 VARCHAR(64), is_deleted TINYINT DEFAULT 0)",
            "CREATE TABLE agent_repo_perm (id BIGINT AUTO_INCREMENT PRIMARY KEY, tenant_id BIGINT NOT NULL, agent_version_id BIGINT NOT NULL, repo_id BIGINT NOT NULL, perm_level VARCHAR(16), allowed_branch_patterns VARCHAR(1000))",
            "CREATE TABLE executor (id BIGINT PRIMARY KEY, tenant_id BIGINT NOT NULL, agent_id BIGINT, management_mode VARCHAR(16), runtime_instance_id BIGINT, client_kind VARCHAR(32), config_version INT, launch_config CLOB, is_deleted TINYINT NOT NULL DEFAULT 0)",
            "CREATE TABLE squad_member (id BIGINT AUTO_INCREMENT PRIMARY KEY, tenant_id BIGINT NOT NULL, squad_id BIGINT NOT NULL, agent_id BIGINT NOT NULL)",
            "CREATE TABLE sdlc (id BIGINT PRIMARY KEY, tenant_id BIGINT NOT NULL, name VARCHAR(128), description VARCHAR(512), work_type VARCHAR(16), entry_step_id BIGINT, version INT, is_deleted TINYINT NOT NULL DEFAULT 0)",
            "CREATE TABLE sdlc_step (id BIGINT PRIMARY KEY, tenant_id BIGINT NOT NULL, sdlc_id BIGINT NOT NULL, retry_budget INT, step_order INT, name VARCHAR(128), kind VARCHAR(32), instruction_md CLOB, checklist_json CLOB, gate_policy_json CLOB, required TINYINT, timeout_seconds INT, code VARCHAR(64), handler_type VARCHAR(16), handler_role_ref VARCHAR(64), status_on_enter_code VARCHAR(64), on_success CLOB, on_fail CLOB, is_deleted TINYINT NOT NULL DEFAULT 0)",
            "CREATE TABLE dispatch (id BIGINT PRIMARY KEY, tenant_id BIGINT NOT NULL, workitem_id BIGINT, agent_id BIGINT, agent_version_id BIGINT, sdlc_step_id BIGINT, executor_id BIGINT, status VARCHAR(32), idempotency_key VARCHAR(128), resume_from_dispatch_id BIGINT, resume_mode VARCHAR(32), is_deleted TINYINT NOT NULL DEFAULT 0)",
            "CREATE TABLE dispatch_workflow_snapshot (tenant_id BIGINT, dispatch_id BIGINT PRIMARY KEY, workitem_id BIGINT, agent_version_id BIGINT, sdlc_id BIGINT, snapshot_json CLOB, snapshot_sha256 VARCHAR(64), fenced_by_restart_key VARCHAR(128))",
            "CREATE TABLE org_member (id BIGINT AUTO_INCREMENT PRIMARY KEY, tenant_id BIGINT NOT NULL, user_id BIGINT NOT NULL, role_id BIGINT, forbidden_domains CLOB, status INT NOT NULL DEFAULT 0, is_deleted TINYINT NOT NULL DEFAULT 0)",
            "CREATE TABLE workspace_role (id BIGINT PRIMARY KEY, tenant_id BIGINT NOT NULL, access_level VARCHAR(16), read_only_domains CLOB, is_deleted TINYINT NOT NULL DEFAULT 0)",
            "CREATE TABLE status_node (id BIGINT PRIMARY KEY, tenant_id BIGINT NOT NULL, code VARCHAR(64), name VARCHAR(128), category VARCHAR(16))",
            "CREATE TABLE clarification (id BIGINT AUTO_INCREMENT PRIMARY KEY, tenant_id BIGINT NOT NULL, workitem_id BIGINT NOT NULL, content_md CLOB, version INT DEFAULT 0)",
            "CREATE TABLE workitem_comment (id BIGINT AUTO_INCREMENT PRIMARY KEY, tenant_id BIGINT NOT NULL, workitem_id BIGINT NOT NULL, author_type VARCHAR(16), author_ref BIGINT, content_md CLOB, gmt_create TIMESTAMP DEFAULT CURRENT_TIMESTAMP)",
            "CREATE TABLE workitem_event (id BIGINT AUTO_INCREMENT PRIMARY KEY, tenant_id BIGINT NOT NULL, workitem_id BIGINT NOT NULL, event_type VARCHAR(32), actor_type VARCHAR(16), actor_ref BIGINT, detail_json CLOB)",
            "CREATE TABLE artifact (id BIGINT AUTO_INCREMENT PRIMARY KEY, tenant_id BIGINT NOT NULL, workitem_id BIGINT, name VARCHAR(255), type VARCHAR(64), oss_ref VARCHAR(512), size BIGINT, meta_json CLOB, source_type VARCHAR(32) DEFAULT 'WORKITEM')",
    };

    @BeforeAll
    static void setUp() {
        JdbcDataSource dataSource = new JdbcDataSource();
        dataSource.setURL("jdbc:h2:mem:approval-sql;MODE=MySQL;DB_CLOSE_DELAY=-1");
        dataSource.setUser("sa");
        jdbc = new JdbcTemplate(dataSource);
        for (String ddl : DDL) {
            jdbc.execute(ddl);
        }
        approvals = new ApprovalDao(jdbc);
        discussions = new DiscussionDao(jdbc);
    }

    @BeforeEach
    void clean() {
        for (String table : List.of("workitem_approval_policy", "workitem_approval_module", "workitem_approval_group",
                "workitem_approval_group_member", "workitem_module_classification", "workitem_execution_spec",
                "workitem_approval_round", "workitem_approval_vote", "workitem_approval_grant",
                "dispatch_approval_binding", "workitem_discussion", "workitem_discussion_participant",
                "workitem_discussion_message", "workitem", "status_node", "clarification", "workitem_comment",
                "artifact", "agent", "agent_repo_perm", "executor", "squad_member", "sdlc", "sdlc_step",
                "dispatch", "dispatch_workflow_snapshot", "org_member", "workspace_role", "workitem_event", "agent_version", "repo", "agent_skill", "skill",
                "agent_memory_ref", "memory", "memory_change")) {
            jdbc.update("DELETE FROM " + table);
        }
    }

    @Test
    void formalHandoffRouteAndAuditAreScopedToTheirWorkspaceAndWorkitem() {
        jdbc.update("INSERT INTO dispatch (id,tenant_id,workitem_id,agent_id,status,idempotency_key) VALUES (901,1,100,4,'FAILED','handoff:900')");
        jdbc.update("INSERT INTO dispatch_workflow_snapshot (tenant_id,dispatch_id,workitem_id,agent_version_id,sdlc_id,snapshot_json,snapshot_sha256) VALUES (1,901,100,40,4,'{}','snapshot')");
        var route = approvals.findLatestExecutionRoute(1, 100);
        assertEquals(901, route.dispatchId());
        assertEquals(40, route.agentVersionId());
        assertEquals("handoff:900", route.idempotencyKey());
        assertNull(approvals.findExecutionRoute(2, 100, 901));
        assertNull(approvals.findExecutionRoute(1, 101, 901));
        jdbc.update("UPDATE dispatch_workflow_snapshot SET workitem_id=101 WHERE dispatch_id=901");
        assertNull(approvals.findExecutionRoute(1, 100, 901));
        jdbc.update("UPDATE dispatch_workflow_snapshot SET workitem_id=100 WHERE dispatch_id=901");
        jdbc.update("UPDATE dispatch SET is_deleted=1 WHERE id=901");
        assertNull(approvals.findExecutionRoute(1, 100, 901));
        approvals.insertHandoffApprovalContext(1, 100, "{}");
        assertEquals(List.of("{}"), approvals.handoffApprovalContexts(1, 100));
        assertTrue(approvals.handoffApprovalContexts(2, 100).isEmpty());
        assertTrue(approvals.handoffApprovalContexts(1, 101).isEmpty());
        assertEquals("SYSTEM", jdbc.queryForObject("SELECT actor_type FROM workitem_event", String.class));
    }

    @Test
    void policyLifecycleIsPersistedAndReadBack() {
        assertEquals(0, approvals.maxVersion(1L));
        long policyId = approvals.insertPolicy(1L, 1, "PUBLISHED", "init", 5L);
        long moduleId = approvals.insertModule(policyId, "auth", "账号", "范围", "包含", "排除");
        long groupId = approvals.insertGroup(policyId, "MODULE:auth", "N_OF_M", 2, 7L, false, true);
        approvals.insertGroupMember(groupId, 7L);
        approvals.insertGroupMember(groupId, 8L);

        assertNotNull(approvals.findPublished(1L));
        assertNotNull(approvals.findPolicy(policyId));
        assertNotNull(approvals.findPolicyByVersion(1L, 1));
        assertNull(approvals.findPolicyByVersion(1L, 9));
        assertTrue(moduleId > 0);
        assertEquals("auth", approvals.listModules(policyId).get(0).moduleKey());
        assertEquals(1, approvals.listGroups(policyId).size());
        assertEquals(List.of(7L, 8L), approvals.memberIds(groupId));
        assertEquals(1, approvals.maxVersion(1L));
    }

    @Test
    void admittedSpecRequiresAnActualSameWorkspaceAndWorkitemDispatchBinding() {
        long specId = approvals.insertSpec(1, 100, 1, "frozen", "{\"commentsJson\":\"[]\"}", 7);
        long roundId = approvals.insertRound(1, 100, specId, 1, 1, "APPROVED", 7, "[]");
        long grantId = approvals.insertGrant(1, 100, roundId, specId, 1, "frozen",
                new Timestamp(System.currentTimeMillis() + 60_000));
        assertNull(approvals.findLatestAdmittedSpec(1, 100));
        approvals.bindDispatch(1, 900, grantId, "frozen");
        assertNull(approvals.findLatestAdmittedSpec(1, 100));
        jdbc.update("INSERT INTO dispatch (id,tenant_id,workitem_id) VALUES (900,1,100)");
        assertEquals(specId, approvals.findLatestAdmittedSpec(1, 100).id());
        assertNull(approvals.findLatestAdmittedSpec(2, 100));
        assertNull(approvals.findLatestAdmittedSpec(1, 101));
        jdbc.update("UPDATE dispatch_approval_binding SET spec_digest='different' WHERE dispatch_id=900");
        assertNull(approvals.findLatestAdmittedSpec(1, 100));
        jdbc.update("UPDATE dispatch_approval_binding SET spec_digest='frozen' WHERE dispatch_id=900");
        approvals.revokeGrant(1, grantId, "revoked");
        // History remains available for classifying conversation; it never revives the grant.
        assertEquals(specId, approvals.findLatestAdmittedSpec(1, 100).id());
        assertNull(approvals.findActiveGrant(1, 100));
        jdbc.update("UPDATE dispatch SET workitem_id=101 WHERE id=900");
        assertNull(approvals.findLatestAdmittedSpec(1, 101));
    }

    @Test
    void admittedSpecLookupSerializesConcurrentGrantMutation() throws Exception {
        long specId = approvals.insertSpec(1, 100, 1, "frozen", "{\"commentsJson\":\"[]\"}", 7);
        long roundId = approvals.insertRound(1, 100, specId, 1, 1, "APPROVED", 7, "[]");
        long grantId = approvals.insertGrant(1, 100, roundId, specId, 1, "frozen",
                new Timestamp(System.currentTimeMillis() + 60_000));
        jdbc.update("INSERT INTO dispatch (id,tenant_id,workitem_id) VALUES (900,1,100)");
        approvals.bindDispatch(1, 900, grantId, "frozen");
        var tx = new org.springframework.transaction.support.TransactionTemplate(
                new org.springframework.jdbc.datasource.DataSourceTransactionManager(jdbc.getDataSource()));
        tx.execute(status -> {
            assertEquals(specId, approvals.findLatestAdmittedSpec(1, 100).id());
            var mutation = java.util.concurrent.CompletableFuture.supplyAsync(() -> {
                try (var connection = jdbc.getDataSource().getConnection(); var statement = connection.createStatement()) {
                    statement.execute("SET LOCK_TIMEOUT 100");
                    statement.executeUpdate("UPDATE workitem_approval_grant SET status='REVOKED' WHERE id=" + grantId);
                    return (java.sql.SQLException) null;
                } catch (java.sql.SQLException blocked) {
                    return blocked;
                }
            });
            try {
                assertInstanceOf(java.sql.SQLTimeoutException.class, mutation.get(5, java.util.concurrent.TimeUnit.SECONDS),
                        "a concurrent grant mutation must wait until admission input validation releases its locks");
            } catch (Exception unexpected) {
                throw new AssertionError(unexpected);
            }
            return null;
        });
        assertEquals(1, approvals.revokeGrant(1, grantId, "after validation"));
    }

    @Test
    void reviewerEligibilityTracksRoleDowngradeAndMemberRemoval() {
        jdbc.update("INSERT INTO workspace_role (id,tenant_id,access_level) VALUES (1,1,'READ_WRITE')");
        jdbc.update("INSERT INTO org_member (tenant_id,user_id,role_id) VALUES (1,7,1)");
        assertEquals(java.util.Set.of(7L), approvals.eligibleReviewerIds(1L, List.of(7L)));
        jdbc.update("UPDATE workspace_role SET read_only_domains='[\"APPROVAL\"]' WHERE id=1");
        assertTrue(approvals.eligibleReviewerIds(1L, List.of(7L)).isEmpty());
        jdbc.update("UPDATE workspace_role SET read_only_domains=NULL,access_level='READ_ONLY' WHERE id=1");
        assertTrue(approvals.eligibleReviewerIds(1L, List.of(7L)).isEmpty());
        jdbc.update("UPDATE workspace_role SET access_level='ADMIN' WHERE id=1");
        assertEquals(java.util.Set.of(7L), approvals.eligibleReviewerIds(1L, List.of(7L)));
        jdbc.update("UPDATE org_member SET is_deleted=1 WHERE user_id=7");
        assertTrue(approvals.eligibleReviewerIds(1L, List.of(7L)).isEmpty());
    }

    @Test
    void classificationSourceAndSelectedGroupsArePersistedWithoutGuessingLegacyValues() {
        long id = approvals.insertClassification(1L, 100L, 1, "digest", 3L, "capability", "SUCCESS",
                "{\"modules\":[],\"unknown\":false}", "{}", 0L, 30L);
        assertEquals(30L, approvals.findClassification(id).chiefAgentVersionId());
        long round = approvals.insertRound(1L, 100L, 1L, 1, 1, "PENDING", 5L, "[\"MODULE:auth\"]");
        assertEquals("[\"MODULE:auth\"]", approvals.lockRound(round).selectedGroupKeysJson());
        long legacy = approvals.insertRound(1L, 101L, 2L, 1, 1, "PENDING", 5L);
        assertNull(approvals.findRound(legacy).selectedGroupKeysJson());
        long failed = approvals.insertClassification(1, 100, 1, "new-input", 3, "v2", "FAILED",
                "{\"inputComplete\":false,\"modules\":[],\"unknown\":true}", "{}", 0, 30L);
        assertEquals(failed, approvals.findLatestClassification(1, 100, 1).id());
        assertEquals("FAILED", approvals.findLatestClassification(1, 100, 1).status());
        assertEquals(id, approvals.findSuccessfulClassification(1, 100, 1).id());
    }

    @Test
    void aHistoricalDenialFollowsTheSameContentAcrossLaterRoundsAndSpecRows() {
        long first = approvals.insertSpec(1, 100, 1, "same-content", "{}", 7);
        approvals.insertRound(1, 100, first, 1, 1, "REJECTED", 7, "[]");
        long changed = approvals.insertSpec(1, 100, 2, "changed-content", "{}", 7);
        approvals.insertRound(1, 100, changed, 1, 2, "PENDING", 7, "[]");
        approvals.insertSpec(1, 100, 3, "same-content", "{}", 8);
        assertTrue(approvals.hasDeniedSpec(1, 100, 1, "same-content"));
        assertFalse(approvals.hasDeniedSpec(1, 100, 1, "changed-content"));
        assertFalse(approvals.hasDeniedSpec(1, 100, 2, "same-content"));
        assertFalse(approvals.hasDeniedSpec(1, 101, 1, "same-content"));
        approvals.insertRound(1, 100, changed, 1, 3, "CHANGES_REQUESTED", 7, "[]");
        assertTrue(approvals.hasDeniedSpec(1, 100, 1, "changed-content"));
    }

    @Test
    void denialUsesMaterialInputDigestDespiteDifferentStatusOperatorOrDisplayDigest() {
        long rejected = approvals.insertSpec(1, 100, 1, "old-display-digest",
                "{\"inputDigest\":\"same-material\",\"statusCode\":\"doing\",\"assignOperatorId\":7}", 7);
        approvals.insertRound(1, 100, rejected, 1, 1, "REJECTED", 7, "[]");
        assertTrue(approvals.hasDeniedSpec(1, 100, 1, "new-display-digest", "same-material"));
        assertFalse(approvals.hasDeniedSpec(1, 100, 1, "new-display-digest", "revised-material"));
        assertFalse(approvals.hasDeniedSpec(1, 100, 2, "new-display-digest", "same-material"));
        long legacy = approvals.insertSpec(1, 101, 1, "legacy-digest", "{}", 7);
        approvals.insertRound(1, 101, legacy, 1, 1, "CHANGES_REQUESTED", 7, "[]");
        assertTrue(approvals.hasDeniedSpec(1, 101, 1, "legacy-digest", "new-material"));
    }

    @Test
    void concurrentDifferentModelResponsesPersistOnlyTheFirstEffectiveJudgement() throws Exception {
        concurrentClassificationFirstWins("SUCCESS", "{\"inputComplete\":true,\"modules\":[\"auth\"],\"unknown\":false}",
                "UNKNOWN", "{\"inputComplete\":true,\"modules\":[],\"unknown\":true}");
    }

    @Test
    void aConcurrentSuccessCannotReplaceTheFirstIncompleteBusinessJudgement() throws Exception {
        concurrentClassificationFirstWins("FAILED", "{\"inputComplete\":false,\"modules\":[],\"unknown\":true}",
                "SUCCESS", "{\"inputComplete\":true,\"modules\":[\"auth\"],\"unknown\":false}");
    }

    @Test
    void aConcurrentIncompleteResponseCannotReplaceTheFirstSuccessfulJudgement() throws Exception {
        concurrentClassificationFirstWins("SUCCESS", "{\"inputComplete\":true,\"modules\":[\"auth\"],\"unknown\":false}",
                "FAILED", "{\"inputComplete\":false,\"modules\":[],\"unknown\":true}");
    }

    private void concurrentClassificationFirstWins(String firstStatus, String firstResult,
            String secondStatus, String secondResult) throws Exception {
        jdbc.update("INSERT INTO workitem (id,tenant_id,title,content_md) VALUES (100,1,'target','complete scope')");
        long policy = approvals.insertPolicy(1, 1, "PUBLISHED", "initial", 7);
        approvals.insertModule(policy, "auth", "Auth", "Auth scope", null, null);
        ApprovalDao concurrentDao = org.mockito.Mockito.spy(new ApprovalDao(jdbc));
        DiscussionService discussionService = org.mockito.Mockito.mock(DiscussionService.class);
        org.mockito.Mockito.when(discussionService.workitemStateForUpdate(1, 100)).thenReturn(
                new DiscussionDao.WorkitemState(100, "target", "complete scope", "IN_PROGRESS", "doing", "Doing", null, null, null));
        ChiefReadinessService chief = org.mockito.Mockito.mock(ChiefReadinessService.class);
        var ready = new ChiefReadinessService.Readiness(true, 3L, 4L, null, 30L);
        org.mockito.Mockito.when(chief.requireReady(1)).thenReturn(ready);
        org.mockito.Mockito.when(chief.inspect(1)).thenReturn(ready);
        ApprovalService service = new ApprovalService(concurrentDao, discussionService, chief, new com.fasterxml.jackson.databind.ObjectMapper());
        String input = service.buildExecutionInput(1, 100, 1).inputDigest();
        var first = new ApprovalService.ClassificationCommand(firstStatus, firstResult, "{}", input,
                ChiefClassificationService.CAPABILITY_VERSION, 1, 3L, 30L);
        var second = new ApprovalService.ClassificationCommand(secondStatus, secondResult, "{}", input,
                ChiefClassificationService.CAPABILITY_VERSION, 1, 3L, 30L);
        var firstLocked = new java.util.concurrent.CountDownLatch(1);
        var secondAttempting = new java.util.concurrent.CountDownLatch(1);
        var attempts = new java.util.concurrent.atomic.AtomicInteger();
        org.mockito.Mockito.doAnswer(invocation -> {
            int attempt = attempts.incrementAndGet();
            if (attempt == 2) secondAttempting.countDown();
            invocation.callRealMethod();
            if (attempt == 1) {
                firstLocked.countDown();
                assertTrue(secondAttempting.await(5, java.util.concurrent.TimeUnit.SECONDS));
            }
            return null;
        }).when(concurrentDao).lockWorkitem(1, 100);
        var transaction = new org.springframework.transaction.support.TransactionTemplate(
                new org.springframework.jdbc.datasource.DataSourceTransactionManager(jdbc.getDataSource()));
        var workers = java.util.concurrent.Executors.newFixedThreadPool(2);
        try {
            var winner = workers.submit(() -> transaction.execute(status -> service.recordClassification(1, 100, 7, first)));
            assertTrue(firstLocked.await(5, java.util.concurrent.TimeUnit.SECONDS));
            var follower = workers.submit(() -> transaction.execute(status -> service.recordClassification(1, 100, 8, second)));
            var firstView = winner.get(10, java.util.concurrent.TimeUnit.SECONDS);
            var secondView = follower.get(10, java.util.concurrent.TimeUnit.SECONDS);
            assertEquals(firstView.id(), secondView.id());
            assertEquals(firstStatus, secondView.status());
            assertEquals(firstResult, secondView.resultJson());
            assertEquals(1, approvals.listClassifications(1, 100, 10).size());
            assertEquals(2, attempts.get());
        } finally {
            workers.shutdownNow();
            assertTrue(workers.awaitTermination(5, java.util.concurrent.TimeUnit.SECONDS));
        }
    }

    @Test
    void sourceBoundReuseSkipsTechnicalFailuresAndNeverChoosesAnotherChiefVersion() {
        String capability = ChiefClassificationService.CAPABILITY_VERSION;
        approvals.insertClassification(1, 100, 1, "same", 3, capability, "SUCCESS", "{}", "{}", 0, 31L);
        approvals.insertClassification(1, 100, 1, "same", 3, capability, "FAILED", "{}", "{}", 0, 30L);
        long firstEffective = approvals.insertClassification(1, 100, 1, "same", 3, capability, "FAILED",
                "{\"inputComplete\":false}", "{}", 0, 30L);
        approvals.insertClassification(1, 100, 1, "same", 3, capability, "SUCCESS", "{}", "{}", 0, 30L);
        assertEquals(firstEffective, approvals.findReusableClassification(1, 100, 1, "same", capability, 3, 30).id());
        assertNull(approvals.findReusableClassification(1, 100, 1, "same", capability, 3, 32));
    }

    @Test
    void returningToInputAFreezesItsFirstJudgementAndRejectsSpecsUsingHistoricalDuplicates() throws Exception {
        executionConfigurationQueriesRoundTrip();
        jdbc.update("INSERT INTO status_node (id,tenant_id,code,name,category) VALUES (1,1,'doing','Doing','IN_PROGRESS')");
        jdbc.update("UPDATE workitem SET title='task A',content_md='scope A',status_node_id=1 WHERE id=100");
        long policy = approvals.insertPolicy(1, 1, "PUBLISHED", "initial", 99);
        approvals.insertModule(policy, "auth", "Auth", "Auth scope", null, null);
        long group = approvals.insertGroup(policy, "MODULE:auth", "ANY", 1, null, false, false);
        approvals.insertGroupMember(group, 9);
        long fallback = approvals.insertGroup(policy, "FALLBACK", "ANY", 1, null, true, false);
        approvals.insertGroupMember(fallback, 9);
        ChiefReadinessService chief = org.mockito.Mockito.mock(ChiefReadinessService.class);
        var ready = new ChiefReadinessService.Readiness(true, 3L, 4L, null, 30L);
        org.mockito.Mockito.when(chief.requireReady(1)).thenReturn(ready);
        org.mockito.Mockito.when(chief.inspect(1)).thenReturn(ready);
        DiscussionService discussionService = new DiscussionService(discussions,
                org.mockito.Mockito.mock(org.springframework.context.ApplicationEventPublisher.class), chief);
        var mapper = new com.fasterxml.jackson.databind.ObjectMapper();
        ApprovalService service = new ApprovalService(approvals, discussionService, chief, mapper);
        String capability = ChiefClassificationService.CAPABILITY_VERSION;
        var firstA = service.recordClassification(1, 100, 0, new ApprovalService.ClassificationCommand("SUCCESS",
                "{\"inputComplete\":true,\"modules\":[\"auth\"],\"unknown\":false}", "{}", null, capability, 1, 3L, 30L));
        long duplicateA = approvals.insertClassification(1, 100, 1, firstA.inputDigest(), 3, capability, "UNKNOWN",
                "{\"inputComplete\":true,\"modules\":[],\"unknown\":true}", "{}", 0, 30L);
        jdbc.update("UPDATE workitem SET title='task B',content_md='scope B' WHERE id=100");
        var judgedB = service.recordClassification(1, 100, 0, new ApprovalService.ClassificationCommand("UNKNOWN",
                "{\"inputComplete\":true,\"modules\":[],\"unknown\":true}", "{}", null, capability, 1, 3L, 30L));
        jdbc.update("UPDATE workitem SET title='task A',content_md='scope A' WHERE id=100");
        assertEquals(judgedB.id(), approvals.findSuccessfulClassification(1, 100, 1).id());
        assertEquals(firstA.id(), service.findReusableClassification(1, 100, 1, firstA.inputDigest(), capability).id());
        var frozenA = service.freezeExecutionSpec(1, 100, 99);
        assertEquals(firstA.id(), mapper.readTree(frozenA.payloadJson()).path("classificationId").asLong());
        assertNotNull(service.openRound(1, 100, 99).get("id"));

        var forgedPayload = (com.fasterxml.jackson.databind.node.ObjectNode) mapper.readTree(frozenA.payloadJson());
        forgedPayload.put("classificationId", duplicateA);
        forgedPayload.put("classificationStatus", "UNKNOWN");
        long laterSpec = approvals.insertSpec(1, 100, 2, "later-duplicate-spec", forgedPayload.toString(), 99);
        long oldApproved = approvals.insertRound(1, 100, laterSpec, 1, 2, "APPROVED", 99, "[\"MODULE:auth\"]");
        approvals.insertGrant(1, 100, oldApproved, laterSpec, 1, "later-duplicate-spec", new Timestamp(System.currentTimeMillis() + 60_000));
        assertThrows(com.aliyun.autowonder.common.error.BizException.class, () -> service.openRound(1, 100, 99));
        assertEquals("APPROVAL_STALE", service.authorizeDelivery(1, 100L).reason());

        jdbc.update("UPDATE workitem SET title='incomplete C',content_md='scope C' WHERE id=100");
        String inputC = service.buildExecutionInput(1, 100, 1).inputDigest();
        long incomplete = approvals.insertClassification(1, 100, 1, inputC, 3, capability, "FAILED",
                "{\"inputComplete\":false,\"modules\":[],\"unknown\":true}", "{}", 0, 30L);
        approvals.insertClassification(1, 100, 1, inputC, 3, capability, "SUCCESS",
                "{\"inputComplete\":true,\"modules\":[\"auth\"],\"unknown\":false}", "{}", 0, 30L);
        assertEquals(incomplete, service.findReusableClassification(1, 100, 1, inputC, capability).id());
        assertThrows(com.aliyun.autowonder.common.error.BizException.class, () -> service.freezeExecutionSpec(1, 100, 99));
        assertThrows(com.aliyun.autowonder.common.error.BizException.class, () -> service.openRound(1, 100, 99));
    }

    @Test
    void materialAuthorsIncludeEveryHumanInputSourceAndNotOnlyTheLastEditor() {
        jdbc.update("INSERT INTO workitem_event (tenant_id,workitem_id,event_type,actor_type,actor_ref) VALUES (1,100,'CREATE','HUMAN',7),(1,100,'EDIT','HUMAN',8),(1,100,'EDIT','AGENT',99)");
        jdbc.update("INSERT INTO workitem_comment (tenant_id,workitem_id,author_type,author_ref,content_md) VALUES (1,100,'HUMAN',9,'scope'),(1,100,'AGENT',98,'generated')");
        long discussion = discussions.insertDiscussion(1L, 100L, "authors", 7L);
        discussions.insertMessageIfOpen(1L, discussion, "HUMAN", 10L, "TEXT", "attachment", null, "[1]", "author-attachment", 1L);
        jdbc.update("INSERT INTO artifact (tenant_id,workitem_id,name,type,meta_json) VALUES (1,100,'scope.md','REQUIREMENT_DOC','{\"uploaderId\":11}')");
        assertEquals(java.util.Set.of(7L, 8L, 9L, 10L, 11L), approvals.materialAuthorIds(1L, 100L));
    }

    @Test
    void clarificationProofMustMatchTheExactCurrentContent() {
        assertFalse(approvals.hasClarificationAuthor(1L, 100L, "digest-A"));
        jdbc.update("INSERT INTO workitem_event (tenant_id,workitem_id,event_type,actor_type,actor_ref,detail_json) VALUES (1,100,'EDIT','HUMAN',7,'{\"inputSource\":\"CLARIFICATION\",\"contentDigest\":\"digest-A\"}')");
        assertTrue(approvals.hasClarificationAuthor(1L, 100L, "digest-A"));
        assertFalse(approvals.hasClarificationAuthor(1L, 100L, "digest-B"));
    }

    @Test
    void discussionPreviewSenderTypeFollowsTheLastUnrevokedMessage() {
        long discussion = discussions.insertDiscussion(1L, 100L, "preview-sender", 7L);
        discussions.addParticipant(discussion, 7L, "CREATOR");
        discussions.insertMessage(1L, discussion, "SYSTEM", 0L, "SYSTEM", "discussion.created", null, null, "system-preview", 1L);
        assertEquals("SYSTEM", discussions.listMine(1L, 7L, 10).getFirst().lastSenderType());
        DiscussionDao.MessageRow human = discussions.insertMessage(1L, discussion, "HUMAN", 7L, "TEXT", "discussion.created", null, null, "human-preview", 1L);
        assertEquals("HUMAN", discussions.listMine(1L, 7L, 10).getFirst().lastSenderType());
        assertEquals(1, discussions.revokeMessage(discussion, human.id(), 7L));
        assertEquals("SYSTEM", discussions.listMine(1L, 7L, 10).getFirst().lastSenderType());
    }

    @Test
    void classificationSpecRoundVoteGrantAndBindingRoundTrip() {
        long classificationId = approvals.insertClassification(1L, 100L, 1, "digest", 3L, "v1", "SUCCESS",
                "{\"modules\":[\"auth\"]}", "{}", 5L);
        assertTrue(classificationId > 0);
        assertEquals(classificationId, approvals.findSuccessfulClassification(1L, 100L, 1).id());
        assertEquals(1, approvals.listClassifications(1L, 100L, 10).size());
        assertEquals(classificationId,
                approvals.findReusableClassification(1L, 100L, 1, "digest", "v1").id());
        assertNull(approvals.findReusableClassification(1L, 100L, 1, "other", "v1"));
        assertNull(approvals.findReusableClassification(1L, 100L, 1, "digest", "v2"));

        assertEquals(1, approvals.nextSpecNo(1L, 100L));
        long specId = approvals.insertSpec(1L, 100L, 1, "digest", "{\"title\":\"t\"}", 5L);
        assertEquals(specId, approvals.findSpec(specId).id());
        assertEquals(specId, approvals.findLatestSpec(1L, 100L).id());

        assertEquals(1, approvals.nextRoundNo(1L, 100L));
        long roundId = approvals.insertRound(1L, 100L, specId, 1, 1, "PENDING", 5L);
        assertEquals(roundId, approvals.findRound(roundId).id());
        assertEquals(roundId, approvals.findLatestRound(1L, 100L).id());
        approvals.updateRoundStatus(roundId, "APPROVED");
        assertEquals("APPROVED", approvals.findRound(roundId).status());

        approvals.insertVote(roundId, "MODULE:auth", 7L, "APPROVE", null, 1L);
        assertEquals(1, approvals.listVotes(roundId).size());
        assertThrows(DuplicateKeyException.class,
                () -> approvals.insertVote(roundId, "MODULE:auth", 7L, "REJECT", null, 1L));

        long grantId = approvals.insertGrant(1L, 100L, roundId, specId, 1, "digest",
                new Timestamp(System.currentTimeMillis() + 60_000));
        assertEquals(grantId, approvals.findActiveGrant(1L, 100L).id());
        jdbc.update("UPDATE workitem_approval_grant SET expires_at=? WHERE id=?",
                new Timestamp(System.currentTimeMillis() - 60_000), grantId);
        assertNull(approvals.findActiveGrant(1, 100));
        jdbc.update("UPDATE workitem_approval_grant SET expires_at=? WHERE id=?",
                new Timestamp(System.currentTimeMillis() + 60_000), grantId);
        assertEquals(grantId, approvals.findGrant(grantId).id());
        approvals.bindDispatch(1L, 900L, grantId, "digest");
        assertEquals(grantId, approvals.findBoundGrantId(900L));
        assertNull(approvals.findBoundGrantId(901L));
        assertEquals(1, approvals.revokeGrant(1L, grantId, "manual"));
        assertNull(approvals.findActiveGrant(1L, 100L));
    }

    @Test
    void grantInvalidationAndRoundCancellationAreScoped() {
        long roundId = approvals.insertRound(1L, 100L, 5L, 1, 1, "PENDING", 5L);
        long otherRoundId = approvals.insertRound(1L, 101L, 6L, 1, 1, "PENDING", 5L);
        approvals.insertGrant(1L, 100L, roundId, 5L, 1, "d", new Timestamp(System.currentTimeMillis() + 60_000));
        approvals.insertGrant(1L, 101L, otherRoundId, 6L, 1, "d", new Timestamp(System.currentTimeMillis() + 60_000));

        assertEquals(1, approvals.invalidateGrants(1L, 100L, "WORKITEM_TERMINAL"));
        assertNull(approvals.findActiveGrant(1L, 100L));
        assertNotNull(approvals.findActiveGrant(1L, 101L));

        assertEquals(1, approvals.cancelPendingRounds(1L, 100L, "CANCELED"));
        assertEquals("CANCELED", approvals.findRound(roundId).status());

        long thirdRoundId = approvals.insertRound(1L, 102L, 7L, 1, 1, "PENDING", 5L);
        approvals.insertGrant(1L, 102L, thirdRoundId, 7L, 1, "d", new Timestamp(System.currentTimeMillis() + 60_000));
        assertEquals(2, approvals.invalidateAllActiveGrants(1L, "POLICY_CHANGED"));
        approvals.insertRound(1L, 103L, 5L, 1, 1, "PENDING", 5L);
        assertEquals(3, approvals.cancelAllPendingRounds(1L));
    }

    @Test
    void executionConfigurationQueriesRoundTrip() {
        jdbc.update("INSERT INTO workitem (id,tenant_id,title,content_md,sdlc_id,assignee_type,assignee_ref,assign_operator_id,current_step_id,is_deleted) VALUES (100,1,'t','c',3,'AGENT',3,7,300,0)");
        jdbc.update("INSERT INTO agent (id,tenant_id,online_version_id,is_deleted) VALUES (3,1,30,0)");
        jdbc.update("INSERT INTO agent_repo_perm (tenant_id,agent_version_id,repo_id,perm_level) VALUES (1,30,10,'WRITE')");
        jdbc.update("INSERT INTO executor (id,tenant_id,agent_id,management_mode,runtime_instance_id,client_kind,config_version,is_deleted) VALUES (4,1,3,'managed',9,'qoder',1,0)");
        jdbc.update("INSERT INTO squad_member (tenant_id,squad_id,agent_id) VALUES (1,40,3)");
        jdbc.update("INSERT INTO sdlc (id,tenant_id,version,is_deleted) VALUES (3,1,5,0)");
        jdbc.update("INSERT INTO sdlc_step (id,tenant_id,sdlc_id,retry_budget,is_deleted) VALUES (300,1,3,2,0)");
        jdbc.update("INSERT INTO dispatch (id,tenant_id,agent_id,agent_version_id,sdlc_step_id,executor_id,is_deleted) VALUES (900,1,3,30,300,4,0)");
        jdbc.update("INSERT INTO org_member (tenant_id,user_id,status,is_deleted) VALUES (1,7,0,0)");
        jdbc.update("INSERT INTO org_member (tenant_id,user_id,status,is_deleted) VALUES (1,8,1,0)");

        ApprovalDao.WorkitemAssignment assignment = approvals.workitemAssignment(1L, 100L);
        assertEquals("AGENT", assignment.assigneeType());
        assertEquals(300L, assignment.currentStepId());
        assertEquals(30L, approvals.agentRef(1L, 3L).onlineVersionId());
        assertEquals(1, approvals.agentRepoPermissions(1L, 30L).size());
        assertEquals("managed", approvals.agentExecutors(1L, 3L).get(0).managementMode());
        assertEquals(List.of(3L), approvals.squadMemberAgentIds(1L, 40L));
        assertEquals(2, approvals.sdlcStepBudgets(1L, 3L).get(0).retryBudget());
        assertEquals(5, approvals.sdlcRef(1L, 3L).version());
        assertEquals(4L, approvals.dispatchExecutionConfig(1L, 900L).executorId());
        assertEquals("qoder", approvals.executorRef(1L, 4L).clientKind());
        assertEquals(java.util.Set.of(7L), approvals.validMemberIds(1L, List.of(7L, 8L)));
    }

    @Test
    void actualStepRepoAndExecutorChangesInvalidateBothClassificationAndExecutionConfiguration() throws Exception {
        executionConfigurationQueriesRoundTrip();
        jdbc.update("INSERT INTO agent_version (id,tenant_id,role_name,responsibilities) VALUES (30,1,'developer','billing')");
        jdbc.update("INSERT INTO repo (id,tenant_id,name,url,default_branch,design_base_branch,version) VALUES (10,1,'billing','https://user:secret@example.com/billing.git?token=hidden','main','design',1)");
        jdbc.update("UPDATE sdlc SET name='delivery',entry_step_id=300 WHERE id=3");
        jdbc.update("UPDATE sdlc_step SET name='implement',step_order=1,instruction_md='Implement billing',required=1 WHERE id=300");
        jdbc.update("UPDATE executor SET launch_config='{\"model\":\"m1\",\"token\":\"do-not-copy\"}' WHERE id=4");
        jdbc.update("INSERT INTO agent_memory_ref (tenant_id,agent_version_id,memory_id) VALUES (1,30,201),(1,30,201),(1,30,202),(1,30,203)");
        jdbc.update("INSERT INTO memory (id,tenant_id,status,content_md) VALUES (201,1,'ADOPTED','Only change billing'),(202,1,'ADOPTED','migrated body'),(203,1,'DRAFT','unapproved body')");
        jdbc.update("INSERT INTO memory_change (tenant_id,actor_type,idempotency_key) VALUES (1,'LEGACY_MIGRATION','legacy-adopted:202:topic')");
        DiscussionService discussionService = org.mockito.Mockito.mock(DiscussionService.class);
        org.mockito.Mockito.when(discussionService.workitemStateForUpdate(1, 100)).thenReturn(
                new DiscussionDao.WorkitemState(100, "billing", "billing", "IN_PROGRESS", "doing", "doing", 3L, 3L, 7L));
        ApprovalService service = new ApprovalService(approvals, discussionService,
                org.mockito.Mockito.mock(ChiefReadinessService.class), new com.fasterxml.jackson.databind.ObjectMapper());
        var initial = service.buildExecutionInput(1, 100, 1);
        var config = service.buildExecutionConfig(1, 100);
        assertTrue(initial.canonical().contains("Implement billing"));
        assertTrue(config.configJson().contains("https://example.com/billing.git"));
        assertFalse(config.configJson().contains("secret"));
        assertFalse(config.configJson().contains("hidden"));
        assertFalse(initial.canonical().contains("do-not-copy"));
        assertTrue(initial.canonical().contains("Only change billing"));
        assertEquals(java.util.Map.of("mem_id_201", "Only change billing"), approvals.agentMemorySnapshot(1, 30));
        assertTrue(new com.fasterxml.jackson.databind.ObjectMapper().readTree(config.configJson()).path("repos").size() > 0);
        jdbc.update("UPDATE sdlc_step SET instruction_md='Change permissions' WHERE id=300");
        assertEquals(5, approvals.sdlcRef(1, 3).version()); // parent version is unchanged in the real mutation path
        assertNotEquals(initial.inputDigest(), service.buildExecutionInput(1, 100, 1).inputDigest());
        assertNotEquals(config.digest(), service.buildExecutionConfig(1, 100).digest());
        var stepInput = service.buildExecutionInput(1, 100, 1);
        jdbc.update("UPDATE repo SET design_base_branch='protected-production' WHERE id=10");
        assertNotEquals(stepInput.inputDigest(), service.buildExecutionInput(1, 100, 1).inputDigest());
        var repoInput = service.buildExecutionInput(1, 100, 1);
        jdbc.update("UPDATE executor SET launch_config='{\"model\":\"m2\"}' WHERE id=4");
        assertNotEquals(repoInput.inputDigest(), service.buildExecutionInput(1, 100, 1).inputDigest());
        var beforeMemory = service.buildExecutionInput(1, 100, 1);
        var beforeMemoryConfig = service.buildExecutionConfig(1, 100);
        jdbc.update("UPDATE memory SET content_md='Change permissions instead' WHERE id=201");
        assertEquals(30L, approvals.agentRef(1, 3).onlineVersionId());
        assertNotEquals(beforeMemory.inputDigest(), service.buildExecutionInput(1, 100, 1).inputDigest());
        assertNotEquals(beforeMemoryConfig.digest(), service.buildExecutionConfig(1, 100).digest());
    }

    @Test
    void actualPackageWorkflowIdentityAndRepositoriesMustMatchTheFrozenConfiguration() throws Exception {
        executionConfigurationQueriesRoundTrip();
        jdbc.update("INSERT INTO agent_version (id,tenant_id,role_name,role_code,business_background,responsibilities) VALUES (30,1,'developer','dev','billing context','billing duty')");
        jdbc.update("INSERT INTO repo (id,tenant_id,name,url,default_branch,version) VALUES (10,1,'billing','https://example.com/billing.git','main',1)");
        jdbc.update("UPDATE sdlc SET name='delivery' WHERE id=3");
        jdbc.update("UPDATE sdlc_step SET name='implement',kind='implementation',step_order=1,instruction_md='Implement billing',required=1 WHERE id=300");
        jdbc.update("INSERT INTO agent_memory_ref (tenant_id,agent_version_id,memory_id) VALUES (1,30,201)");
        jdbc.update("INSERT INTO memory (id,tenant_id,status,content_md) VALUES (201,1,'ADOPTED','Only change billing')");
        ApprovalService service = new ApprovalService(approvals, org.mockito.Mockito.mock(DiscussionService.class),
                org.mockito.Mockito.mock(ChiefReadinessService.class), new com.fasterxml.jackson.databind.ObjectMapper());
        var config = service.buildExecutionConfig(1, 100);
        long specId = approvals.insertSpec(1, 100, 1, "projection", new com.fasterxml.jackson.databind.ObjectMapper()
                .writeValueAsString(java.util.Map.of("executionConfig", config.configJson())), 7);
        long roundId = approvals.insertRound(1, 100, specId, 1, 1, "APPROVED", 7, "[]");
        approvals.insertGrant(1, 100, roundId, specId, 1, "projection", new Timestamp(System.currentTimeMillis() + 60_000));
        var context = new com.aliyun.autowonder.taskpackage.PackageContext();
        context.setTenantId(1L); context.setWorkitemId(100L); context.setAgentId(3L); context.setAgentVersionId(30L);
        context.setApprovalSpecDigest("projection"); context.setSdlcStepId(300L);
        context.setMemory(java.util.Map.of("mem_id_201", "Only change billing"));
        context.setIdentity(new java.util.LinkedHashMap<>(java.util.Map.of("name", "developer", "roleCode", "dev",
                "businessBackground", "billing context", "responsibilities", "billing duty")));
        var repo = new java.util.LinkedHashMap<String, Object>(java.util.Map.of("repoId", 10L, "name", "billing",
                "url", "https://example.com/billing.git", "ref", "main", "allowCommit", true, "allowPush", true));
        context.setRepos(List.of(repo));
        var step = new java.util.LinkedHashMap<String, Object>(java.util.Map.of("id", "300", "name", "implement",
                "kind", "implementation", "instruction", "Implement billing", "required", true,
                "retryBudget", 2, "checklist", List.of(), "gatePolicy", java.util.Map.of()));
        context.setSdlc(java.util.Map.of("sdlcId", "3", "currentStepId", "300", "steps", List.of(step)));
        assertDoesNotThrow(() -> service.requireApprovedPackageProjection(context));
        step.put("instruction", "Change permissions");
        assertThrows(ApprovalPackagingDeniedException.class, () -> service.requireApprovedPackageProjection(context));
        step.put("instruction", "Implement billing");
        repo.put("url", "https://example.com/permissions.git");
        assertThrows(ApprovalPackagingDeniedException.class, () -> service.requireApprovedPackageProjection(context));
        repo.put("url", "https://example.com/billing.git");
        context.getIdentity().put("responsibilities", "permissions duty");
        assertThrows(ApprovalPackagingDeniedException.class, () -> service.requireApprovedPackageProjection(context));
        context.getIdentity().put("responsibilities", "billing duty");
        context.setMemory(java.util.Map.of("mem_id_201", "Change permissions instead"));
        assertThrows(ApprovalPackagingDeniedException.class, () -> service.requireApprovedPackageProjection(context));
    }

    @Test
    void discussionMessagesSearchAndReadStateWork() {
        jdbc.update("INSERT INTO workitem (id,tenant_id,title,content_md,status_node_id,sdlc_id,assignee_ref,assign_operator_id,is_deleted) VALUES (100,1,'标题','正文',1,3,7,7,0)");
        jdbc.update("INSERT INTO status_node (id,tenant_id,code,name,category) VALUES (1,1,'doing','进行中','IN_PROGRESS')");

        long discussionId = discussions.insertDiscussion(1L, 100L, "key-a", 7L);
        assertNotNull(discussions.findByWorkitem(1L, 100L));
        assertNotNull(discussions.findByKey(1L, "key-a"));
        assertNotNull(discussions.findById(discussionId));
        assertNotNull(discussions.lockByWorkitem(1L, 100L));

        discussions.addParticipant(discussionId, 7L, "CREATOR");
        discussions.addParticipant(discussionId, 7L, "CREATOR");
        assertTrue(discussions.isParticipant(discussionId, 7L));
        assertFalse(discussions.isParticipant(discussionId, 8L));
        assertEquals(1, discussions.listParticipants(discussionId).size());

        DiscussionDao.MessageRow message = discussions.insertMessage(1L, discussionId, "HUMAN", 7L, "TEXT",
                "hello world", null, "{\"files\":[]}", "c1", 1L);
        assertTrue(message.id() > 0);
        assertNotNull(discussions.findMessage(message.id()));
        assertNotNull(discussions.findMessageByClientId(discussionId, "c1"));
        assertThrows(DuplicateKeyException.class, () -> discussions.insertMessage(1L, discussionId, "HUMAN", 7L,
                "TEXT", "duplicate", null, null, "c1", 1L));
        assertEquals(1, discussions.listMessages(discussionId, null, 10).size());
        assertEquals(1, discussions.listMessages(discussionId, message.id() + 1, 10).size());
        assertEquals(1, discussions.searchMessages(discussionId, "hello", null, null, null, 10).size());
        assertEquals(1, discussions.searchMessages(discussionId, "hello", 7L, new Timestamp(0L),
                new Timestamp(System.currentTimeMillis() + 60_000), 10).size());
        assertEquals(0, discussions.searchMessages(discussionId, "missing", null, null, null, 10).size());

        assertEquals(1, discussions.insertMessageIfOpen(1L, discussionId, "HUMAN", 7L, "TEXT",
                "rate 100% done", null, null, "c2", 1L));
        assertEquals(0, discussions.insertMessageIfOpen(1L, discussionId, "HUMAN", 7L, "TEXT",
                "stale version", null, null, "c3", 99L));
        assertEquals(1, discussions.searchMessages(discussionId, "100%", null, null, null, 10).size());
        assertEquals(0, discussions.searchMessages(discussionId, "1_0", null, null, null, 10).size());

        jdbc.update("INSERT INTO clarification (tenant_id,workitem_id,content_md) VALUES (1,100,'澄清')");
        jdbc.update("INSERT INTO workitem_comment (tenant_id,workitem_id,author_type,author_ref,content_md) VALUES (1,100,'HUMAN',7,'评论')");
        jdbc.update("INSERT INTO artifact (tenant_id,workitem_id,name,type,oss_ref,size) VALUES (1,100,'prd.md','REQUIREMENT_DOC','oss://prd',12)");
        assertEquals("澄清", approvals.findClarificationMd(1L, 100L));
        assertNull(approvals.findClarificationMd(1L, 999L));
        assertEquals(1, approvals.listWorkitemComments(1L, 100L).size());
        assertEquals("prd.md", approvals.listRequirementDocuments(1L, 100L).get(0).name());

        assertTrue(discussions.touchRead(discussionId, 7L, message.id()));
        assertEquals(message.id(), discussions.lastReadMessageId(discussionId, 7L));
        assertNull(discussions.lastReadMessageId(discussionId, 8L));
        assertEquals(1, discussions.listMine(1L, 7L, 10).size());
        assertEquals("标题", discussions.listMine(1L, 7L, 10).get(0).workitemTitle());
        assertNotNull(discussions.workitemState(1L, 100L));

        jdbc.update("INSERT INTO org_member (tenant_id,user_id,status,is_deleted) VALUES (1,7,0,0)");
        assertTrue(discussions.isWorkspaceMember(1L, 7L));
        assertFalse(discussions.isWorkspaceMember(1L, 99L));
        assertEquals("CREATOR", discussions.participantRole(discussionId, 7L));
        assertNull(discussions.participantRole(discussionId, 8L));
        assertNotNull(discussions.findMessageInDiscussion(discussionId, message.id()));
        assertEquals(2, discussions.listMessagesByKind(discussionId, "TEXT", 10).size());
        assertEquals(1, discussions.searchAcrossDiscussions(1L, 7L, "hello", null, null, null, 10).size());
        assertEquals(0, discussions.searchAcrossDiscussions(1L, 8L, "hello", null, null, null, 10).size());
        assertEquals(1, discussions.searchAcrossDiscussions(1L, 7L, "hello", 7L, new Timestamp(0L),
                new Timestamp(System.currentTimeMillis() + 60_000), 10).size());

        assertEquals(1, discussions.revokeMessage(discussionId, message.id(), 7L));
        assertEquals(0, discussions.revokeMessage(discussionId, message.id(), 7L));
        assertEquals(0, discussions.searchMessages(discussionId, "hello", null, null, null, 10).size());

        DiscussionDao.DiscussionRow closed = discussions.updateLifecycle(discussionId, "READ_ONLY", "WORKITEM_DELIVERED");
        assertEquals("READ_ONLY", closed.lifecycle());
        assertEquals(2L, closed.lifecycleVersion());
        assertEquals(0, discussions.insertMessageIfOpen(1L, discussionId, "HUMAN", 7L, "TEXT",
                "after close", null, null, "c4", 2L));
        assertEquals("OPEN", discussions.updateLifecycle(discussionId, "OPEN", null).lifecycle());
    }
}
