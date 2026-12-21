package com.aliyun.autowonder.approval;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Repository;

import java.sql.Statement;
import java.sql.Timestamp;
import java.util.*;

@Repository
public class ApprovalDao {

    public record PolicyRow(long id, long tenantId, int versionNo, String status, String reason,
            Long createdBy, Timestamp publishedAt) {}

    public record ModuleRow(long id, String moduleKey, String name, String scopeText,
            String includeExamples, String excludeExamples) {}

    public record GroupRow(long id, String groupKey, String ruleType, int threshold,
            Long requiredUserId, boolean fallbackGroup, boolean protectedGroup) {}

    public record ClassificationRow(long id, long tenantId, long workitemId, int policyVersion,
            String inputDigest, Long chiefAgentId, String capabilityVersion, String status,
            String resultJson, String evidenceJson, Timestamp createdAt, Long chiefAgentVersionId) {
        public ClassificationRow(long id, long tenantId, long workitemId, int policyVersion,
                String inputDigest, Long chiefAgentId, String capabilityVersion, String status,
                String resultJson, String evidenceJson, Timestamp createdAt) {
            this(id, tenantId, workitemId, policyVersion, inputDigest, chiefAgentId, capabilityVersion,
                    status, resultJson, evidenceJson, createdAt, null);
        }
    }

    public record SpecRow(long id, long tenantId, long workitemId, int specNo, String contentDigest,
            String payloadJson, String status, Long createdBy, Timestamp createdAt) {}

    public record RoundRow(long id, long tenantId, long workitemId, long specId, int policyVersion,
            int roundNo, String status, Long createdBy, String selectedGroupKeysJson) {
        public RoundRow(long id, long tenantId, long workitemId, long specId, int policyVersion,
                int roundNo, String status, Long createdBy) {
            this(id, tenantId, workitemId, specId, policyVersion, roundNo, status, createdBy, null);
        }
    }

    public record VoteRow(long id, long roundId, String groupKey, long voterId, String decision,
            String reason, Timestamp createdAt) {}

    public record GrantRow(long id, long tenantId, long workitemId, long roundId, long specId,
            int policyVersion, String specDigest, Timestamp expiresAt, String status, String revokedReason) {}

    public record CommentRow(long id, String authorType, Long authorRef, String contentMd) {}

    public record DocumentRow(long id, String name, String ossRef, Long size) {}

    public record AttachmentRow(long messageId, String attachmentRefs) {}

    public record WorkitemAssignment(long workitemId, String assigneeType, Long assigneeRef, Long assignOperatorId,
            Long sdlcId, Long currentStepId) {}

    public record AgentRef(long agentId, Long onlineVersionId) {}

    public record RepoPermission(long repoId, String permLevel, String allowedBranchPatterns) {
        public RepoPermission(long repoId, String permLevel) { this(repoId, permLevel, null); }
    }

    public record ExecutorRef(long executorId, String managementMode, Long runtimeInstanceId, String clientKind,
            Integer configVersion, String launchConfig) {
        public ExecutorRef(long executorId, String managementMode, Long runtimeInstanceId, String clientKind,
                Integer configVersion) {
            this(executorId, managementMode, runtimeInstanceId, clientKind, configVersion, null);
        }
    }

    public record StepBudget(long stepId, Long sdlcId, Integer retryBudget) {}

    public record SdlcRef(long sdlcId, Integer version) {}

    public record DispatchExecutionConfig(long dispatchId, Long agentId, Long agentVersionId, Long sdlcStepId,
            Long executorId) {}

    public record DispatchBinding(long grantId, String specDigest) {}

    public record ExecutionRoute(long dispatchId, long tenantId, long workitemId, Long agentId,
            Long agentVersionId, Long sdlcId, String status, String idempotencyKey, Long resumeFromDispatchId,
            String resumeMode, String workflowJson, String snapshotDigest, String fencedBy) {}

    private static final RowMapper<PolicyRow> POLICY = (rs, i) -> new PolicyRow(
            rs.getLong("id"), rs.getLong("tenant_id"), rs.getInt("version_no"), rs.getString("status"),
            rs.getString("reason"), nullableLong(rs, "created_by"), rs.getTimestamp("published_at"));

    private static final RowMapper<ModuleRow> MODULE = (rs, i) -> new ModuleRow(
            rs.getLong("id"), rs.getString("module_key"), rs.getString("name"), rs.getString("scope_text"),
            rs.getString("include_examples"), rs.getString("exclude_examples"));

    private static final RowMapper<GroupRow> GROUP = (rs, i) -> new GroupRow(
            rs.getLong("id"), rs.getString("group_key"), rs.getString("rule_type"), rs.getInt("threshold"),
            nullableLong(rs, "required_user_id"), rs.getBoolean("fallback_group"),
            rs.getBoolean("protected_group"));

    private static final RowMapper<ClassificationRow> CLASSIFICATION = (rs, i) -> new ClassificationRow(
            rs.getLong("id"), rs.getLong("tenant_id"), rs.getLong("workitem_id"), rs.getInt("policy_version"),
            rs.getString("input_digest"), nullableLong(rs, "chief_agent_id"), rs.getString("capability_version"),
            rs.getString("status"), rs.getString("result_json"), rs.getString("evidence_json"),
            rs.getTimestamp("gmt_create"), nullableLong(rs, "chief_agent_version_id"));

    private static final RowMapper<SpecRow> SPEC = (rs, i) -> new SpecRow(
            rs.getLong("id"), rs.getLong("tenant_id"), rs.getLong("workitem_id"), rs.getInt("spec_no"),
            rs.getString("content_digest"), rs.getString("payload_json"), rs.getString("status"),
            nullableLong(rs, "created_by"), rs.getTimestamp("gmt_create"));

    private static final RowMapper<RoundRow> ROUND = (rs, i) -> new RoundRow(
            rs.getLong("id"), rs.getLong("tenant_id"), rs.getLong("workitem_id"), rs.getLong("spec_id"),
            rs.getInt("policy_version"), rs.getInt("round_no"), rs.getString("status"),
            nullableLong(rs, "created_by"), rs.getString("selected_group_keys_json"));

    private static final RowMapper<VoteRow> VOTE = (rs, i) -> new VoteRow(
            rs.getLong("id"), rs.getLong("round_id"), rs.getString("group_key"), rs.getLong("voter_id"),
            rs.getString("decision"), rs.getString("reason"), rs.getTimestamp("gmt_create"));

    private static final RowMapper<GrantRow> GRANT = (rs, i) -> new GrantRow(
            rs.getLong("id"), rs.getLong("tenant_id"), rs.getLong("workitem_id"), rs.getLong("round_id"),
            rs.getLong("spec_id"), rs.getInt("policy_version"), rs.getString("spec_digest"),
            rs.getTimestamp("expires_at"), rs.getString("status"), rs.getString("revoked_reason"));

    private final JdbcTemplate jdbc;

    public ApprovalDao(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public Integer maxVersion(long tenantId) {
        return jdbc.queryForObject(
                "SELECT COALESCE(MAX(version_no), 0) FROM workitem_approval_policy WHERE tenant_id=?",
                Integer.class, tenantId);
    }

    public long insertPolicy(long tenantId, int versionNo, String status, String reason, long createdBy) {
        return insert("INSERT INTO workitem_approval_policy (tenant_id,version_no,status,reason,created_by) VALUES (?,?,?,?,?)",
                tenantId, versionNo, status, reason, createdBy);
    }

    public long insertModule(long policyId, String moduleKey, String name, String scopeText,
            String includeExamples, String excludeExamples) {
        return insert("INSERT INTO workitem_approval_module (policy_id,module_key,name,scope_text,include_examples,exclude_examples) VALUES (?,?,?,?,?,?)",
                policyId, moduleKey, name, scopeText, includeExamples, excludeExamples);
    }

    public long insertGroup(long policyId, String groupKey, String ruleType, int threshold,
            Long requiredUserId, boolean fallbackGroup, boolean protectedGroup) {
        return insert("INSERT INTO workitem_approval_group (policy_id,group_key,rule_type,threshold,required_user_id,fallback_group,protected_group) VALUES (?,?,?,?,?,?,?)",
                policyId, groupKey, ruleType, threshold, requiredUserId, fallbackGroup ? 1 : 0, protectedGroup ? 1 : 0);
    }

    public void insertGroupMember(long groupId, long userId) {
        jdbc.update("INSERT IGNORE INTO workitem_approval_group_member (group_id,user_id) VALUES (?,?)",
                groupId, userId);
    }

    public PolicyRow findPublished(long tenantId) {
        return jdbc.query("SELECT * FROM workitem_approval_policy WHERE tenant_id=? AND status='PUBLISHED' ORDER BY version_no DESC LIMIT 1",
                POLICY, tenantId).stream().findFirst().orElse(null);
    }

    /** Policy publication, round changes and admission share this serialization point. */
    public PolicyRow lockPublished(long tenantId) {
        return jdbc.query("SELECT * FROM workitem_approval_policy WHERE tenant_id=? AND status='PUBLISHED' ORDER BY version_no DESC LIMIT 1 FOR UPDATE",
                POLICY, tenantId).stream().findFirst().orElse(null);
    }

    public void lockWorkitem(long tenantId, long workitemId) {
        jdbc.queryForList("SELECT id FROM workitem WHERE tenant_id=? AND id=? AND is_deleted=0 FOR UPDATE",
                Long.class, tenantId, workitemId);
    }

    public PolicyRow findPolicy(long policyId) {
        return jdbc.query("SELECT * FROM workitem_approval_policy WHERE id=?", POLICY, policyId)
                .stream().findFirst().orElse(null);
    }

    public PolicyRow findPolicyByVersion(long tenantId, int versionNo) {
        return jdbc.query("SELECT * FROM workitem_approval_policy WHERE tenant_id=? AND version_no=?",
                POLICY, tenantId, versionNo).stream().findFirst().orElse(null);
    }

    public List<ModuleRow> listModules(long policyId) {
        return jdbc.query("SELECT * FROM workitem_approval_module WHERE policy_id=? ORDER BY id", MODULE, policyId);
    }

    public List<GroupRow> listGroups(long policyId) {
        return jdbc.query("SELECT * FROM workitem_approval_group WHERE policy_id=? ORDER BY id", GROUP, policyId);
    }

    public List<Long> memberIds(long groupId) {
        return jdbc.queryForList("SELECT user_id FROM workitem_approval_group_member WHERE group_id=? ORDER BY user_id",
                Long.class, groupId);
    }

    public long insertClassification(long tenantId, long workitemId, int policyVersion, String inputDigest,
            long chiefAgentId, String capabilityVersion, String status, String resultJson, String evidenceJson,
            long createdBy) {
        return insertClassification(tenantId, workitemId, policyVersion, inputDigest, chiefAgentId, capabilityVersion,
                status, resultJson, evidenceJson, createdBy, null);
    }

    public long insertClassification(long tenantId, long workitemId, int policyVersion, String inputDigest,
            long chiefAgentId, String capabilityVersion, String status, String resultJson, String evidenceJson,
            long createdBy, Long chiefAgentVersionId) {
        return insert("INSERT INTO workitem_module_classification (tenant_id,workitem_id,policy_version,input_digest,chief_agent_id,capability_version,status,result_json,evidence_json,created_by,chief_agent_version_id) VALUES (?,?,?,?,?,?,?,?,?,?,?)",
                tenantId, workitemId, policyVersion, inputDigest, chiefAgentId, capabilityVersion, status,
                resultJson, evidenceJson, createdBy, chiefAgentVersionId);
    }

    public ClassificationRow findSuccessfulClassification(long tenantId, long workitemId, int policyVersion) {
        return jdbc.query("SELECT * FROM workitem_module_classification WHERE tenant_id=? AND workitem_id=? AND policy_version=? AND status IN ('SUCCESS','UNKNOWN') ORDER BY id DESC LIMIT 1 FOR UPDATE",
                CLASSIFICATION, tenantId, workitemId, policyVersion).stream().findFirst().orElse(null);
    }

    public ClassificationRow findLatestClassification(long tenantId, long workitemId, int policyVersion) {
        return jdbc.query("SELECT * FROM workitem_module_classification WHERE tenant_id=? AND workitem_id=? AND policy_version=? ORDER BY id DESC LIMIT 1 FOR UPDATE",
                CLASSIFICATION, tenantId, workitemId, policyVersion).stream().findFirst().orElse(null);
    }

    public ClassificationRow findClassification(long id) {
        return jdbc.query("SELECT * FROM workitem_module_classification WHERE id=?", CLASSIFICATION, id)
                .stream().findFirst().orElse(null);
    }

    public ClassificationRow findReusableClassification(long tenantId, long workitemId, int policyVersion,
            String inputDigest, String capabilityVersion) {
        return jdbc.query("""
                SELECT * FROM workitem_module_classification
                WHERE tenant_id=? AND workitem_id=? AND policy_version=? AND input_digest=? AND capability_version=?
                  AND status IN ('SUCCESS','UNKNOWN','FAILED')
                ORDER BY id DESC LIMIT 1 FOR UPDATE
                """, CLASSIFICATION, tenantId, workitemId, policyVersion, inputDigest, capabilityVersion)
                .stream().findFirst().orElse(null);
    }

    /** The first effective judgement for one immutable input/source wins, including incomplete input. */
    public ClassificationRow findReusableClassification(long tenantId, long workitemId, int policyVersion,
            String inputDigest, String capabilityVersion, long chiefAgentId, long chiefAgentVersionId) {
        List<ClassificationRow> candidates = jdbc.query("""
                SELECT * FROM workitem_module_classification
                WHERE tenant_id=? AND workitem_id=? AND policy_version=? AND input_digest=? AND capability_version=?
                  AND chief_agent_id=? AND chief_agent_version_id=? AND status IN ('SUCCESS','UNKNOWN','FAILED')
                ORDER BY id FOR UPDATE
                """, CLASSIFICATION, tenantId, workitemId, policyVersion, inputDigest, capabilityVersion,
                chiefAgentId, chiefAgentVersionId);
        for (ClassificationRow row : candidates) {
            if (!"FAILED".equals(row.status())) return row;
            try {
                if (Boolean.FALSE.equals(com.aliyun.autowonder.json.JSON.parseObject(row.resultJson()).get("inputComplete"))) {
                    return row;
                }
            } catch (RuntimeException technicalFailure) { /* A transport/schema failure may be retried. */ }
        }
        return null;
    }

    public List<ClassificationRow> listClassifications(long tenantId, long workitemId, int limit) {
        return jdbc.query("SELECT * FROM workitem_module_classification WHERE tenant_id=? AND workitem_id=? ORDER BY id DESC LIMIT ?",
                CLASSIFICATION, tenantId, workitemId, limit);
    }

    public long insertSpec(long tenantId, long workitemId, int specNo, String contentDigest,
            String payloadJson, long createdBy) {
        return insert("INSERT INTO workitem_execution_spec (tenant_id,workitem_id,spec_no,content_digest,payload_json,created_by) VALUES (?,?,?,?,?,?)",
                tenantId, workitemId, specNo, contentDigest, payloadJson, createdBy);
    }

    public SpecRow findSpec(long specId) {
        return jdbc.query("SELECT * FROM workitem_execution_spec WHERE id=?", SPEC, specId)
                .stream().findFirst().orElse(null);
    }

    public SpecRow findLatestSpec(long tenantId, long workitemId) {
        return jdbc.query("SELECT * FROM workitem_execution_spec WHERE tenant_id=? AND workitem_id=? ORDER BY id DESC LIMIT 1 FOR UPDATE",
                SPEC, tenantId, workitemId).stream().findFirst().orElse(null);
    }

    public long insertRound(long tenantId, long workitemId, long specId, int policyVersion, int roundNo,
            String status, long createdBy) {
        return insertRound(tenantId, workitemId, specId, policyVersion, roundNo, status, createdBy, null);
    }

    public long insertRound(long tenantId, long workitemId, long specId, int policyVersion, int roundNo,
            String status, long createdBy, String selectedGroupKeysJson) {
        return insert("INSERT INTO workitem_approval_round (tenant_id,workitem_id,spec_id,policy_version,round_no,status,created_by,selected_group_keys_json) VALUES (?,?,?,?,?,?,?,?)",
                tenantId, workitemId, specId, policyVersion, roundNo, status, createdBy, selectedGroupKeysJson);
    }

    public RoundRow findRound(long roundId) {
        return jdbc.query("SELECT * FROM workitem_approval_round WHERE id=?", ROUND, roundId)
                .stream().findFirst().orElse(null);
    }

    public RoundRow lockRound(long roundId) {
        return jdbc.query("SELECT * FROM workitem_approval_round WHERE id=? FOR UPDATE", ROUND, roundId)
                .stream().findFirst().orElse(null);
    }

    public RoundRow findLatestRound(long tenantId, long workitemId) {
        return jdbc.query("SELECT * FROM workitem_approval_round WHERE tenant_id=? AND workitem_id=? ORDER BY id DESC LIMIT 1 FOR UPDATE",
                ROUND, tenantId, workitemId).stream().findFirst().orElse(null);
    }

    /** A denial survives later rounds and candidate spec rows with the same immutable content. */
    public boolean hasDeniedSpec(long tenantId, long workitemId, int policyVersion, String contentDigest) {
        return hasDeniedSpec(tenantId, workitemId, policyVersion, contentDigest, null);
    }

    public boolean hasDeniedSpec(long tenantId, long workitemId, int policyVersion, String contentDigest,
            String inputDigest) {
        List<SpecRow> denied = jdbc.query("""
                SELECT s.* FROM workitem_approval_round r
                JOIN workitem_execution_spec s ON s.id=r.spec_id AND s.tenant_id=r.tenant_id AND s.workitem_id=r.workitem_id
                WHERE r.tenant_id=? AND r.workitem_id=? AND r.policy_version=?
                  AND r.status IN ('REJECTED','CHANGES_REQUESTED')
                ORDER BY r.id FOR UPDATE
                """, SPEC, tenantId, workitemId, policyVersion);
        for (SpecRow spec : denied) {
            String historicalInput = null;
            try {
                Object value = com.aliyun.autowonder.json.JSON.parseObject(spec.payloadJson()).get("inputDigest");
                if (value instanceof String text && !text.isBlank()) historicalInput = text;
            } catch (RuntimeException legacyPayload) { /* Old rows fall back to their immutable content digest. */ }
            if (historicalInput != null && inputDigest != null) {
                if (historicalInput.equals(inputDigest)) return true;
            } else if (Objects.equals(spec.contentDigest(), contentDigest)) return true;
        }
        return false;
    }

    public int nextRoundNo(long tenantId, long workitemId) {
        Integer max = jdbc.queryForObject(
                "SELECT COALESCE(MAX(round_no), 0) FROM workitem_approval_round WHERE tenant_id=? AND workitem_id=?",
                Integer.class, tenantId, workitemId);
        return (max == null ? 0 : max) + 1;
    }

    public void updateRoundStatus(long roundId, String status) {
        jdbc.update("UPDATE workitem_approval_round SET status=? WHERE id=?", status, roundId);
    }

    /** Conditional close: only the first writer may leave PENDING. */
    public int updateRoundStatusIfPending(long roundId, String status) {
        return jdbc.update("UPDATE workitem_approval_round SET status=? WHERE id=? AND status='PENDING'",
                status, roundId);
    }

    public void insertVote(long roundId, String groupKey, long voterId, String decision, String reason,
            long lifecycleVersion) {
        jdbc.update("INSERT INTO workitem_approval_vote (round_id,group_key,voter_id,decision,reason,lifecycle_version) VALUES (?,?,?,?,?,?)",
                roundId, groupKey, voterId, decision, reason, lifecycleVersion);
    }

    public List<VoteRow> listVotes(long roundId) {
        return jdbc.query("SELECT * FROM workitem_approval_vote WHERE round_id=? ORDER BY id FOR UPDATE", VOTE, roundId);
    }

    public long insertGrant(long tenantId, long workitemId, long roundId, long specId, int policyVersion,
            String specDigest, Timestamp expiresAt) {
        return insert("INSERT INTO workitem_approval_grant (tenant_id,workitem_id,round_id,spec_id,policy_version,spec_digest,expires_at,status) VALUES (?,?,?,?,?,?,?,'ACTIVE')",
                tenantId, workitemId, roundId, specId, policyVersion, specDigest, expiresAt);
    }

    public GrantRow findActiveGrant(long tenantId, long workitemId) {
        return jdbc.query("SELECT * FROM workitem_approval_grant WHERE tenant_id=? AND workitem_id=? AND status='ACTIVE' AND expires_at>CURRENT_TIMESTAMP(3) ORDER BY id DESC LIMIT 1 FOR UPDATE",
                GRANT, tenantId, workitemId).stream().findFirst().orElse(null);
    }

    public GrantRow findGrant(long grantId) {
        return jdbc.query("SELECT * FROM workitem_approval_grant WHERE id=?", GRANT, grantId)
                .stream().findFirst().orElse(null);
    }

    public int revokeGrant(long tenantId, long grantId, String reason) {
        return jdbc.update("UPDATE workitem_approval_grant SET status='REVOKED',revoked_reason=? WHERE tenant_id=? AND id=? AND status='ACTIVE'",
                reason, tenantId, grantId);
    }

    public int invalidateAllActiveGrants(long tenantId, String reason) {
        return jdbc.update("UPDATE workitem_approval_grant SET status='STALE',revoked_reason=? WHERE tenant_id=? AND status='ACTIVE'",
                reason, tenantId);
    }

    public int invalidateGrants(long tenantId, long workitemId, String reason) {
        return jdbc.update("UPDATE workitem_approval_grant SET status='STALE',revoked_reason=? WHERE tenant_id=? AND workitem_id=? AND status='ACTIVE'",
                reason, tenantId, workitemId);
    }

    public int cancelPendingRounds(long tenantId, long workitemId, String status) {
        return jdbc.update("UPDATE workitem_approval_round SET status=? WHERE tenant_id=? AND workitem_id=? AND status='PENDING'",
                status, tenantId, workitemId);
    }

    public int cancelAllPendingRounds(long tenantId) {
        return jdbc.update("UPDATE workitem_approval_round SET status='CANCELED' WHERE tenant_id=? AND status='PENDING'",
                tenantId);
    }

    public int nextSpecNo(long tenantId, long workitemId) {
        Integer max = jdbc.queryForObject(
                "SELECT COALESCE(MAX(spec_no), 0) FROM workitem_execution_spec WHERE tenant_id=? AND workitem_id=?",
                Integer.class, tenantId, workitemId);
        return (max == null ? 0 : max) + 1;
    }

    public void bindDispatch(long tenantId, long dispatchId, long grantId, String specDigest) {
        jdbc.update("INSERT IGNORE INTO dispatch_approval_binding (tenant_id,dispatch_id,grant_id,spec_digest) VALUES (?,?,?,?)",
                tenantId, dispatchId, grantId, specDigest);
    }

    public Long findBoundGrantId(long dispatchId) {
        return jdbc.query("SELECT grant_id FROM dispatch_approval_binding WHERE dispatch_id=?",
                rs -> rs.next() ? rs.getLong(1) : null, dispatchId);
    }

    public DispatchBinding findDispatchBinding(long tenantId, long dispatchId) {
        return jdbc.query("SELECT grant_id,spec_digest FROM dispatch_approval_binding WHERE tenant_id=? AND dispatch_id=? FOR UPDATE",
                (rs, i) -> new DispatchBinding(rs.getLong("grant_id"), rs.getString("spec_digest")),
                tenantId, dispatchId).stream().findFirst().orElse(null);
    }

    /** Locking read preserves input validation's current-read boundary before any RR snapshot. */
    public SpecRow findLatestAdmittedSpec(long tenantId, long workitemId) {
        return jdbc.query("""
                SELECT s.* FROM dispatch d
                JOIN dispatch_approval_binding b ON b.dispatch_id=d.id AND b.tenant_id=d.tenant_id
                JOIN workitem_approval_grant g ON g.id=b.grant_id AND g.tenant_id=d.tenant_id
                    AND g.workitem_id=d.workitem_id AND g.spec_digest=b.spec_digest
                JOIN workitem_execution_spec s ON s.id=g.spec_id AND s.tenant_id=d.tenant_id
                    AND s.workitem_id=d.workitem_id AND s.content_digest=b.spec_digest
                WHERE d.tenant_id=? AND d.workitem_id=?
                ORDER BY b.id DESC LIMIT 1 FOR UPDATE
                """, SPEC, tenantId, workitemId).stream().findFirst().orElse(null);
    }

    public ExecutionRoute findExecutionRoute(long tenantId, long workitemId, long dispatchId) {
        return jdbc.query("""
                SELECT d.id,d.tenant_id,d.workitem_id,d.agent_id,s.agent_version_id,s.sdlc_id,
                       d.status,d.idempotency_key,d.resume_from_dispatch_id,d.resume_mode,
                       s.snapshot_json,s.snapshot_sha256,s.fenced_by_restart_key
                FROM dispatch d JOIN dispatch_workflow_snapshot s
                  ON s.tenant_id=d.tenant_id AND s.dispatch_id=d.id AND s.workitem_id=d.workitem_id
                WHERE d.tenant_id=? AND d.workitem_id=? AND d.id=? AND d.is_deleted=0 FOR UPDATE
                """, (rs, i) -> new ExecutionRoute(rs.getLong(1), rs.getLong(2), rs.getLong(3),
                        nullableLong(rs, "agent_id"), nullableLong(rs, "agent_version_id"), nullableLong(rs, "sdlc_id"),
                        rs.getString(7), rs.getString(8), nullableLong(rs, "resume_from_dispatch_id"), rs.getString(10),
                        rs.getString(11), rs.getString(12), rs.getString(13)), tenantId, workitemId, dispatchId)
                .stream().findFirst().orElse(null);
    }

    public ExecutionRoute findLatestExecutionRoute(long tenantId, long workitemId) {
        List<Long> ids = jdbc.query("""
                SELECT id FROM dispatch WHERE tenant_id=? AND workitem_id=? AND is_deleted=0
                  AND (resume_mode IS NULL OR resume_mode NOT IN
                    ('COMMENT_INTERACTION','SIDE_INTERACTION','CANONICAL_INTERACTION'))
                ORDER BY id DESC LIMIT 1 FOR UPDATE
                """, (rs, i) -> rs.getLong(1), tenantId, workitemId);
        return ids.isEmpty() ? null : findExecutionRoute(tenantId, workitemId, ids.get(0));
    }

    public List<String> handoffApprovalContexts(long tenantId, long workitemId) {
        return jdbc.query("""
                SELECT detail_json FROM workitem_event WHERE tenant_id=? AND workitem_id=?
                  AND event_type='APPROVAL_HANDOFF' ORDER BY id FOR UPDATE
                """, (rs, i) -> rs.getString(1), tenantId, workitemId);
    }

    public void insertHandoffApprovalContext(long tenantId, long workitemId, String contextJson) {
        jdbc.update("""
                INSERT INTO workitem_event (tenant_id,workitem_id,event_type,actor_type,actor_ref,detail_json)
                VALUES (?,?,'APPROVAL_HANDOFF','SYSTEM',0,?)
                """, tenantId, workitemId, contextJson);
    }

    public GrantRow lockGrant(long grantId) {
        return jdbc.query("SELECT * FROM workitem_approval_grant WHERE id=? FOR UPDATE", GRANT, grantId)
                .stream().findFirst().orElse(null);
    }

    public Timestamp firstPolicyPublishedAt(long tenantId) {
        return jdbc.query("SELECT published_at FROM workitem_approval_policy WHERE tenant_id=? ORDER BY version_no LIMIT 1",
                rs -> rs.next() ? rs.getTimestamp(1) : null, tenantId);
    }

    public String findClarificationMd(long tenantId, long workitemId) {
        return jdbc.query("SELECT content_md FROM clarification WHERE tenant_id=? AND workitem_id=? LIMIT 1 FOR UPDATE",
                rs -> rs.next() ? rs.getString(1) : null, tenantId, workitemId);
    }

    public List<CommentRow> listWorkitemComments(long tenantId, long workitemId) {
        return jdbc.query("SELECT id,author_type,author_ref,content_md FROM workitem_comment WHERE tenant_id=? AND workitem_id=? ORDER BY id FOR UPDATE",
                (rs, i) -> new CommentRow(rs.getLong("id"), rs.getString("author_type"),
                        nullableLong(rs, "author_ref"), rs.getString("content_md")),
                tenantId, workitemId);
    }

    public List<DocumentRow> listRequirementDocuments(long tenantId, long workitemId) {
        return jdbc.query("SELECT id,name,oss_ref,size FROM artifact WHERE tenant_id=? AND workitem_id=? AND type='REQUIREMENT_DOC' ORDER BY id FOR UPDATE",
                (rs, i) -> new DocumentRow(rs.getLong("id"), rs.getString("name"), rs.getString("oss_ref"),
                        nullableLong(rs, "size")),
                tenantId, workitemId);
    }

    public WorkitemAssignment workitemAssignment(long tenantId, long workitemId) {
        return jdbc.query("""
                SELECT id,assignee_type,assignee_ref,assign_operator_id,sdlc_id,current_step_id
                FROM workitem WHERE tenant_id=? AND id=? AND is_deleted=0 FOR UPDATE
                """, (rs, i) -> new WorkitemAssignment(rs.getLong("id"), rs.getString("assignee_type"),
                nullableLong(rs, "assignee_ref"), nullableLong(rs, "assign_operator_id"),
                nullableLong(rs, "sdlc_id"), nullableLong(rs, "current_step_id")),
                tenantId, workitemId).stream().findFirst().orElse(null);
    }

    public AgentRef agentRef(long tenantId, long agentId) {
        return jdbc.query("SELECT id,online_version_id FROM agent WHERE tenant_id=? AND id=? AND is_deleted=0 FOR UPDATE",
                (rs, i) -> new AgentRef(rs.getLong("id"), nullableLong(rs, "online_version_id")),
                tenantId, agentId).stream().findFirst().orElse(null);
    }

    public List<RepoPermission> agentRepoPermissions(long tenantId, long agentVersionId) {
        return jdbc.query("SELECT repo_id,perm_level,allowed_branch_patterns FROM agent_repo_perm WHERE tenant_id=? AND agent_version_id=? ORDER BY repo_id FOR UPDATE",
                (rs, i) -> new RepoPermission(rs.getLong("repo_id"), rs.getString("perm_level"), rs.getString("allowed_branch_patterns")),
                tenantId, agentVersionId);
    }

    /** Explicit semantic columns only: never select repository credentials or environment values. */
    public Map<String, Object> repoSemantics(long tenantId, long repoId) {
        return jdbc.query("SELECT id,name,url,default_branch,design_base_branch,description,version FROM repo WHERE tenant_id=? AND id=? AND is_deleted=0 FOR UPDATE",
                (rs, i) -> semanticMap(rs, "id", "name", "url", "default_branch", "design_base_branch", "description", "version"),
                tenantId, repoId).stream().findFirst().orElse(null);
    }

    public Map<String, Object> agentSemantics(long tenantId, long versionId) {
        return jdbc.query("SELECT role_name,role_code,business_background,responsibilities,identity_json FROM agent_version WHERE tenant_id=? AND id=? AND is_deleted=0 FOR UPDATE",
                (rs, i) -> semanticMap(rs, "role_name", "role_code", "business_background", "responsibilities", "identity_json"),
                tenantId, versionId).stream().findFirst().orElse(null);
    }

    public List<Map<String, Object>> agentSkillSemantics(long tenantId, long versionId) {
        return jdbc.query("""
                SELECT s.id,s.type,s.name,s.description,s.version,s.package_md5
                FROM agent_skill a JOIN skill s ON s.id=a.skill_id AND s.tenant_id=a.tenant_id
                WHERE a.tenant_id=? AND a.agent_version_id=? AND s.is_deleted=0 ORDER BY s.id FOR UPDATE
                """, (rs, i) -> semanticMap(rs, "id", "type", "name", "description", "version", "package_md5"), tenantId, versionId);
    }

    /** Exactly the adopted legacy memory files emitted by PackageContextAssembler.buildMemoryMap. */
    public Map<String, String> agentMemorySnapshot(long tenantId, long versionId) {
        Map<String, String> memory = new LinkedHashMap<>();
        List<Long> refs = jdbc.query("SELECT memory_id FROM agent_memory_ref WHERE tenant_id=? AND agent_version_id=? ORDER BY memory_id FOR UPDATE",
                (rs, i) -> rs.getLong("memory_id"), tenantId, versionId);
        for (Long id : new LinkedHashSet<>(refs)) {
            if (memory.size() >= 50) break;
            if (id == null || id <= 0) continue;
            Map<String, Object> row = jdbc.query("SELECT status,content_md FROM memory WHERE tenant_id=? AND id=? AND is_deleted=0 FOR UPDATE",
                    (rs, i) -> semanticMap(rs, "status", "content_md"), tenantId, id).stream().findFirst().orElse(null);
            if (row == null || !"ADOPTED".equals(row.get("status")) || row.get("content_md") == null
                    || row.get("content_md").toString().isBlank()) continue;
            List<Long> migrated = jdbc.query("SELECT id FROM memory_change WHERE tenant_id=? AND actor_type='LEGACY_MIGRATION' AND idempotency_key=? FOR UPDATE",
                    (rs, i) -> rs.getLong("id"), tenantId, "legacy-adopted:" + id + ":topic");
            if (migrated.isEmpty()) memory.put("mem_id_" + id, row.get("content_md").toString());
        }
        return memory;
    }

    public Map<String, Object> workflowSemantics(long tenantId, long sdlcId) {
        return jdbc.query("SELECT id,name,description,work_type,version,entry_step_id FROM sdlc WHERE tenant_id=? AND id=? AND is_deleted=0 FOR UPDATE",
                (rs, i) -> semanticMap(rs, "id", "name", "description", "work_type", "version", "entry_step_id"),
                tenantId, sdlcId).stream().findFirst().orElse(null);
    }

    public List<Map<String, Object>> workflowStepSemantics(long tenantId, long sdlcId) {
        return jdbc.query("""
                SELECT id,name,kind,instruction_md,checklist_json,gate_policy_json,required,timeout_seconds,
                    retry_budget,step_order,code,handler_type,handler_role_ref,status_on_enter_code,on_success,on_fail
                FROM sdlc_step WHERE tenant_id=? AND sdlc_id=? AND is_deleted=0 ORDER BY step_order,id FOR UPDATE
                """, (rs, i) -> semanticMap(rs, "id", "name", "kind", "instruction_md", "checklist_json", "gate_policy_json",
                "required", "timeout_seconds", "retry_budget", "step_order", "code", "handler_type", "handler_role_ref",
                "status_on_enter_code", "on_success", "on_fail"), tenantId, sdlcId);
    }

    private static Map<String, Object> semanticMap(java.sql.ResultSet rs, String... columns) throws java.sql.SQLException {
        Map<String, Object> values = new LinkedHashMap<>();
        for (String column : columns) {
            Object value = rs.getObject(column);
            if (value instanceof java.sql.Clob clob) value = clob.getSubString(1, Math.toIntExact(clob.length()));
            if (value instanceof Number number) value = number.longValue();
            values.put(column, value);
        }
        return values;
    }

    public List<ExecutorRef> agentExecutors(long tenantId, long agentId) {
        return jdbc.query("""
                SELECT id,management_mode,runtime_instance_id,client_kind,config_version,launch_config
                FROM executor WHERE tenant_id=? AND agent_id=? AND is_deleted=0 ORDER BY id FOR UPDATE
                """, (rs, i) -> new ExecutorRef(rs.getLong("id"), rs.getString("management_mode"),
                nullableLong(rs, "runtime_instance_id"), rs.getString("client_kind"),
                nullableInteger(rs, "config_version"), rs.getString("launch_config")), tenantId, agentId);
    }

    public List<Long> squadMemberAgentIds(long tenantId, long squadId) {
        return jdbc.query("SELECT agent_id FROM squad_member WHERE tenant_id=? AND squad_id=? ORDER BY agent_id FOR UPDATE",
                (rs, i) -> rs.getLong("agent_id"), tenantId, squadId).stream().distinct().toList();
    }

    public List<StepBudget> sdlcStepBudgets(long tenantId, long sdlcId) {
        return jdbc.query("SELECT id,sdlc_id,retry_budget FROM sdlc_step WHERE tenant_id=? AND sdlc_id=? AND is_deleted=0 ORDER BY id FOR UPDATE",
                (rs, i) -> new StepBudget(rs.getLong("id"), nullableLong(rs, "sdlc_id"),
                        nullableInteger(rs, "retry_budget")), tenantId, sdlcId);
    }

    public StepBudget stepBudget(long tenantId, long stepId) {
        return jdbc.query("SELECT id,sdlc_id,retry_budget FROM sdlc_step WHERE tenant_id=? AND id=? AND is_deleted=0",
                (rs, i) -> new StepBudget(rs.getLong("id"), nullableLong(rs, "sdlc_id"),
                        nullableInteger(rs, "retry_budget")), tenantId, stepId)
                .stream().findFirst().orElse(null);
    }

    public SdlcRef sdlcRef(long tenantId, long sdlcId) {
        return jdbc.query("SELECT id,version FROM sdlc WHERE tenant_id=? AND id=? AND is_deleted=0 FOR UPDATE",
                (rs, i) -> new SdlcRef(rs.getLong("id"), nullableInteger(rs, "version")),
                tenantId, sdlcId).stream().findFirst().orElse(null);
    }

    public DispatchExecutionConfig dispatchExecutionConfig(long tenantId, long dispatchId) {
        return jdbc.query("""
                SELECT id,agent_id,agent_version_id,sdlc_step_id,executor_id
                FROM dispatch WHERE tenant_id=? AND id=? AND is_deleted=0 FOR UPDATE
                """, (rs, i) -> new DispatchExecutionConfig(rs.getLong("id"), nullableLong(rs, "agent_id"),
                nullableLong(rs, "agent_version_id"), nullableLong(rs, "sdlc_step_id"),
                nullableLong(rs, "executor_id")), tenantId, dispatchId).stream().findFirst().orElse(null);
    }

    public ExecutorRef executorRef(long tenantId, long executorId) {
        return jdbc.query("""
                SELECT id,management_mode,runtime_instance_id,client_kind,config_version,launch_config
                FROM executor WHERE tenant_id=? AND id=? AND is_deleted=0 FOR UPDATE
                """, (rs, i) -> new ExecutorRef(rs.getLong("id"), rs.getString("management_mode"),
                nullableLong(rs, "runtime_instance_id"), rs.getString("client_kind"),
                nullableInteger(rs, "config_version"), rs.getString("launch_config")), tenantId, executorId)
                .stream().findFirst().orElse(null);
    }

    public Set<Long> validMemberIds(long tenantId, List<Long> userIds) {
        if (userIds == null || userIds.isEmpty()) {
            return Set.of();
        }
        String placeholders = String.join(",", java.util.Collections.nCopies(userIds.size(), "?"));
        List<Object> args = new ArrayList<>();
        args.add(tenantId);
        args.addAll(userIds);
        return new HashSet<>(jdbc.queryForList(
                "SELECT user_id FROM org_member WHERE tenant_id=? AND status=0 AND is_deleted=0 AND user_id IN ("
                        + placeholders + ")", Long.class, args.toArray()));
    }

    public Set<Long> materialAuthorIds(long tenantId, long workitemId) {
        Set<Long> ids = new HashSet<>(jdbc.queryForList("""
                SELECT actor_ref FROM workitem_event
                WHERE tenant_id=? AND workitem_id=? AND actor_type='HUMAN'
                  AND event_type IN ('CREATE','EDIT') AND actor_ref IS NOT NULL FOR UPDATE
                """, Long.class, tenantId, workitemId));
        ids.addAll(jdbc.queryForList("""
                SELECT author_ref FROM workitem_comment
                WHERE tenant_id=? AND workitem_id=? AND author_type='HUMAN' AND author_ref IS NOT NULL FOR UPDATE
                """, Long.class, tenantId, workitemId));
        ids.addAll(jdbc.queryForList("""
                SELECT m.sender_id FROM workitem_discussion_message m
                JOIN workitem_discussion d ON d.id=m.discussion_id AND d.tenant_id=m.tenant_id
                WHERE m.tenant_id=? AND d.workitem_id=? AND m.sender_type='HUMAN' AND m.revoked_at IS NULL
                  AND m.attachment_refs IS NOT NULL AND m.attachment_refs<>'' FOR UPDATE
                """, Long.class, tenantId, workitemId));
        for (String meta : jdbc.queryForList("""
                SELECT meta_json FROM artifact WHERE tenant_id=? AND source_type='WORKITEM' AND workitem_id=?
                  AND type='REQUIREMENT_DOC' AND meta_json IS NOT NULL FOR UPDATE
                """, String.class, tenantId, workitemId)) {
            try {
                Long author = com.aliyun.autowonder.json.JSON.parseObject(meta).getLong("uploaderId");
                if (author != null && author > 0) ids.add(author);
            } catch (RuntimeException malformedLegacyMetadata) { /* Do not invent an author from old metadata. */ }
        }
        ids.removeIf(id -> id == null || id <= 0);
        return ids;
    }

    public boolean hasClarificationAuthor(long tenantId, long workitemId, String contentDigest) {
        for (String detail : jdbc.queryForList("""
                SELECT detail_json FROM workitem_event WHERE tenant_id=? AND workitem_id=? AND event_type='EDIT'
                  AND actor_type='HUMAN' AND actor_ref>0 AND detail_json IS NOT NULL ORDER BY id FOR UPDATE
                """, String.class, tenantId, workitemId)) {
            try {
                var source = com.aliyun.autowonder.json.JSON.parseObject(detail);
                if ("CLARIFICATION".equals(source.getString("inputSource"))
                        && contentDigest.equals(source.getString("contentDigest"))) return true;
            } catch (RuntimeException malformedLegacyMetadata) { /* No verified source. */ }
        }
        return false;
    }

    /** Mirrors live role/domain eligibility; a downgrade must also remove the old vote's authority. */
    public Set<Long> eligibleReviewerIds(long tenantId, Collection<Long> userIds) {
        if (userIds == null || userIds.isEmpty()) {
            return Set.of();
        }
        List<Object> args = new ArrayList<>();
        args.add(tenantId);
        args.addAll(userIds);
        String placeholders = String.join(",", Collections.nCopies(userIds.size(), "?"));
        List<Long> ids = jdbc.query("""
                SELECT m.user_id,r.access_level,r.read_only_domains,m.forbidden_domains
                FROM org_member m JOIN workspace_role r
                  ON r.id=m.role_id AND r.tenant_id=m.tenant_id AND r.is_deleted=0
                WHERE m.tenant_id=? AND m.status=0 AND m.is_deleted=0 AND m.user_id IN (
                """ + placeholders + ") FOR UPDATE", (rs, i) -> {
            String level = rs.getString("access_level");
            if (!Set.of("READ_WRITE", "ADMIN").contains(level == null ? "" : level)) {
                return null;
            }
            try {
                var domain = com.aliyun.autowonder.access.WorkspaceDomain.APPROVAL;
                if (com.aliyun.autowonder.access.WorkspaceDomain.fromJson(rs.getString("forbidden_domains")).contains(domain)
                        || (!"ADMIN".equals(level) && com.aliyun.autowonder.access.WorkspaceDomain
                                .fromJson(rs.getString("read_only_domains")).contains(domain))) {
                    return null;
                }
            } catch (RuntimeException invalidRole) {
                return null;
            }
            return rs.getLong("user_id");
        }, args.toArray());
        Set<Long> result = new HashSet<>(ids);
        result.remove(null);
        return result;
    }

    public List<AttachmentRow> listDiscussionAttachments(long tenantId, long workitemId) {
        return jdbc.query("""
                SELECT m.id AS message_id, m.attachment_refs
                FROM workitem_discussion_message m
                JOIN workitem_discussion d ON d.id=m.discussion_id AND d.tenant_id=m.tenant_id
                WHERE m.tenant_id=? AND d.workitem_id=? AND m.revoked_at IS NULL
                  AND m.attachment_refs IS NOT NULL AND m.attachment_refs<>''
                ORDER BY m.id FOR UPDATE
                """, (rs, i) -> new AttachmentRow(rs.getLong("message_id"), rs.getString("attachment_refs")),
                tenantId, workitemId);
    }

    private static Long nullableLong(java.sql.ResultSet rs, String column) throws java.sql.SQLException {
        Number value = (Number) rs.getObject(column);
        return value == null ? null : value.longValue();
    }

    private static Integer nullableInteger(java.sql.ResultSet rs, String column) throws java.sql.SQLException {
        Number value = (Number) rs.getObject(column);
        return value == null ? null : value.intValue();
    }

    private long insert(String sql, Object... args) {
        var keys = new GeneratedKeyHolder();
        jdbc.update(connection -> {
            var ps = connection.prepareStatement(sql, new String[]{"id"});
            for (int i = 0; i < args.length; i++) {
                ps.setObject(i + 1, args[i]);
            }
            return ps;
        }, keys);
        Number key = keys.getKey();
        return key == null ? 0L : key.longValue();
    }
}
