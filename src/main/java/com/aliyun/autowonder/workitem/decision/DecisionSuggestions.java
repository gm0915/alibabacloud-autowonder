package com.aliyun.autowonder.workitem.decision;

import com.aliyun.autowonder.agent.PlatformIntelligenceService;
import com.aliyun.autowonder.common.error.BizException;
import com.aliyun.autowonder.common.error.ErrorCode;
import com.aliyun.autowonder.dispatch.DispatchRequestService;
import com.aliyun.autowonder.dispatch.ExecutorProtocolCompatibilityException;
import com.aliyun.autowonder.json.JSON;
import com.aliyun.autowonder.json.JSONArray;
import com.aliyun.autowonder.json.JSONObject;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Durable decision drafts. A worker may regenerate advice, but cannot reply to a workflow. */
@Service
@RequiredArgsConstructor
public class DecisionSuggestions implements ApplicationRunner {
    private static final Logger log = LoggerFactory.getLogger(DecisionSuggestions.class);
    private static final int MAX_RESPONSE_LENGTH = 32000;
    private static final int MAX_QUESTION_LENGTH = 420;
    private static final int MAX_LABEL_LENGTH = 56;
    private static final int MAX_INSTRUCTION_LENGTH = 2400;
    private static final int MAX_TRADEOFF_LENGTH = 260;
    static final int MAX_AUTO_BLOCK_REASON_LENGTH = 160;
    static final String OWNER_AUTO_AGENT = "AUTO_AGENT";
    static final String OWNER_HUMAN_DECISION = "HUMAN_DECISION";
    static final String OWNER_HUMAN_ACTION = "HUMAN_ACTION";
    private static final Pattern FENCED_JSON = Pattern.compile("```(?:json)?\\s*([\\s\\S]*?)```", Pattern.CASE_INSENSITIVE);

    private final JdbcTemplate jdbc;
    private final PlatformIntelligenceService intelligence;
    private volatile boolean ready;
    private static final String ACTIVE = "('QUEUED','GENERATING','WAIT_CAPACITY')";
    private static final String RECOVERABLE = "('NO_CAPACITY','START_FAILED','STORAGE_FAILED')";

    record Draft(long id, long tenant, long item, String subject, int revision, UUID generation,
                 Long agentId, String prompt, String question, List<Option> options, String state,
                 String nextOwner, boolean autoExecutable, Integer recommendedOptionIndex, String autoBlockReason) {
        Draft(long id, long tenant, long item, String subject, int revision, UUID generation,
              Long agentId, String prompt, String question, List<Option> options, String state) {
            this(id, tenant, item, subject, revision, generation, agentId, prompt, question, options, state,
                    null, false, null, null);
        }
    }

    public record Option(String label, String instruction, String tradeoff, JSONObject answer,
                         Long targetAgentId, String targetAgentName, String actor) {
        public Option(String label, String instruction, String tradeoff, JSONObject answer) {
            this(label, instruction, tradeoff, answer, null, null, null);
        }

        public Option(String label, String instruction, String tradeoff, JSONObject answer,
                      Long targetAgentId, String targetAgentName) {
            this(label, instruction, tradeoff, answer, targetAgentId, targetAgentName, null);
        }

        public boolean isHumanAction() {
            return "HUMAN".equalsIgnoreCase(actor);
        }
    }

    record Proposal(String question, List<Option> options, String nextOwner, Boolean autoExecutable,
                    Integer recommendedOptionIndex, String autoBlockReason) {
        Proposal(String question, List<Option> options) {
            this(question, options, null, Boolean.FALSE, null, null);
        }
    }

    record AutoDispatchPolicy(String nextOwner, boolean autoExecutable,
                              Integer recommendedOptionIndex, String autoBlockReason) {}

    private record StoredPayload(List<Option> options, String nextOwner, boolean autoExecutable,
                                 Integer recommendedOptionIndex, String autoBlockReason) {}

    private static final RowMapper<Draft> ROW = (r, i) -> {
        StoredPayload payload = parseStoredPayload(r.getString("options_json"));
        return new Draft(r.getLong("id"), r.getLong("tenant_id"),
                r.getLong("workitem_id"), r.getString("subject_key"), r.getInt("revision"),
                UUID.fromString(r.getString("generation_id")), (Long) r.getObject("agent_id"), r.getString("prompt"),
                r.getString("question"), payload.options(), r.getString("state"),
                payload.nextOwner(), payload.autoExecutable(), payload.recommendedOptionIndex(), payload.autoBlockReason());
    };

    @Override public void run(ApplicationArguments args) {
        try {
            try {
                jdbc.queryForList("SELECT id FROM workitem_quick_decision LIMIT 0");
            } catch (org.springframework.jdbc.BadSqlGrammarException missing) {
                try (var sql = new ClassPathResource("db/workitem-quick-decision.sql").getInputStream()) {
                    jdbc.execute(new String(sql.readAllBytes(), StandardCharsets.UTF_8));
                }
            }
            jdbc.update("UPDATE workitem_quick_decision SET state='QUEUED',next_poll=NOW(3) WHERE state='UNAVAILABLE'");
            ready = true;
        } catch (java.io.IOException | org.springframework.dao.DataAccessException unavailable) {
            log.warn("Quick decision schema unavailable. Apply V148__workitem_quick_decision.sql.", unavailable);
        }
    }

    @Scheduled(fixedDelayString="${autowonder.quick-decision.schema-check-ms:60000}")
    public void checkSchema() {
        if (!ready) run(null);
    }

    Draft find(long tenant, long item, String subject, boolean lock) {
        return jdbc.query("SELECT * FROM workitem_quick_decision WHERE tenant_id=? AND workitem_id=? AND subject_key=?"
                + (lock ? " FOR UPDATE" : ""), ROW, tenant, item, subject).stream().findFirst().orElse(null);
    }

    /** Batch read-only lookup keyed by {@code workitemId + ":" + subjectKey} for fast workspace snapshots. */
    java.util.Map<String, Draft> findByWorkitemIds(long tenant, List<Long> workitemIds) {
        if (workitemIds == null || workitemIds.isEmpty()) return java.util.Map.of();
        java.util.Map<String, Draft> out = new java.util.HashMap<>();
        for (int from = 0; from < workitemIds.size(); from += 200) {
            List<Long> chunk = workitemIds.subList(from, Math.min(from + 200, workitemIds.size()));
            String placeholders = String.join(",", java.util.Collections.nCopies(chunk.size(), "?"));
            Object[] params = new Object[chunk.size() + 1];
            params[0] = tenant;
            for (int i = 0; i < chunk.size(); i++) params[i + 1] = chunk.get(i);
            for (Draft d : jdbc.query(
                    "SELECT * FROM workitem_quick_decision WHERE tenant_id=? AND workitem_id IN (" + placeholders + ")",
                    ROW, params)) {
                out.put(d.item() + ":" + d.subject(), d);
            }
        }
        return out;
    }

    /**
     * Batch read-only lookup of the latest comment ID per workitem.
     *
     * <p>Must match {@code WorkitemCommentDao.latestCommentId} ({@code ORDER BY gmt_create DESC, id DESC})
     * so {@link QuickDecisionService#peekCards} computes the same {@code subject_key} as
     * {@link QuickDecisionService#card} when synced external comments have a larger {@code id}
     * with an earlier {@code gmt_create}.
     */
    java.util.Map<Long, Long> latestCommentIds(long tenant, List<Long> workitemIds) {
        if (workitemIds == null || workitemIds.isEmpty()) return java.util.Map.of();
        java.util.Map<Long, Long> out = new java.util.HashMap<>();
        for (int from = 0; from < workitemIds.size(); from += 200) {
            List<Long> chunk = workitemIds.subList(from, Math.min(from + 200, workitemIds.size()));
            String placeholders = String.join(",", java.util.Collections.nCopies(chunk.size(), "?"));
            Object[] params = new Object[chunk.size() + 1];
            params[0] = tenant;
            for (int i = 0; i < chunk.size(); i++) params[i + 1] = chunk.get(i);
            String sql = "SELECT workitem_id, id AS latest_id FROM ("
                    + "SELECT workitem_id, id, "
                    + "ROW_NUMBER() OVER (PARTITION BY workitem_id ORDER BY gmt_create DESC, id DESC) AS rn "
                    + "FROM workitem_comment "
                    + "WHERE tenant_id=? AND source_type='WORKITEM' AND workitem_id IN (" + placeholders + ")"
                    + ") ranked WHERE rn = 1";
            try {
                jdbc.query(sql, rs -> {
                    long latestId = rs.getLong("latest_id");
                    if (latestId > 0) {
                        out.put(rs.getLong("workitem_id"), latestId);
                    }
                }, params);
            } catch (org.springframework.jdbc.BadSqlGrammarException legacy) {
                String fallback = "SELECT workitem_id, id AS latest_id FROM ("
                        + "SELECT workitem_id, id, "
                        + "ROW_NUMBER() OVER (PARTITION BY workitem_id ORDER BY gmt_create DESC, id DESC) AS rn "
                        + "FROM workitem_comment "
                        + "WHERE tenant_id=? AND workitem_id IN (" + placeholders + ")"
                        + ") ranked WHERE rn = 1";
                jdbc.query(fallback, rs -> {
                    long latestId = rs.getLong("latest_id");
                    if (latestId > 0) {
                        out.put(rs.getLong("workitem_id"), latestId);
                    }
                }, params);
            }
        }
        return out;
    }

    /** Batch read-only lookup of workitem IDs whose execution control is closed. */
    Set<Long> closedWorkitemIds(long tenant, List<Long> workitemIds) {
        if (workitemIds == null || workitemIds.isEmpty()) return Set.of();
        Set<Long> out = new HashSet<>();
        for (int from = 0; from < workitemIds.size(); from += 200) {
            List<Long> chunk = workitemIds.subList(from, Math.min(from + 200, workitemIds.size()));
            String placeholders = String.join(",", java.util.Collections.nCopies(chunk.size(), "?"));
            Object[] params = new Object[chunk.size() + 1];
            params[0] = tenant;
            for (int i = 0; i < chunk.size(); i++) params[i + 1] = chunk.get(i);
            try {
                jdbc.query("SELECT workitem_id FROM workitem_execution_control "
                        + "WHERE tenant_id=? AND closed=1 AND workitem_id IN (" + placeholders + ")",
                        rs -> { out.add(rs.getLong("workitem_id")); }, params);
            } catch (org.springframework.jdbc.BadSqlGrammarException ignored) {
                // Table may not exist in older schemas.
            }
        }
        return out;
    }

    /** Batch read-only lookup of PENDING human requests grouped by workitemId. */
    java.util.Map<Long, List<DispatchRequestService.Request>> pendingRequestsByWorkitem(long tenant, List<Long> workitemIds) {
        if (workitemIds == null || workitemIds.isEmpty()) return java.util.Map.of();
        java.util.Map<Long, List<DispatchRequestService.Request>> out = new java.util.HashMap<>();
        for (int from = 0; from < workitemIds.size(); from += 200) {
            List<Long> chunk = workitemIds.subList(from, Math.min(from + 200, workitemIds.size()));
            String placeholders = String.join(",", java.util.Collections.nCopies(chunk.size(), "?"));
            Object[] params = new Object[chunk.size() + 1];
            params[0] = tenant;
            for (int i = 0; i < chunk.size(); i++) params[i + 1] = chunk.get(i);
            String sql = "SELECT d.workitem_id, r.id, r.dispatch_id, r.kind, r.request_key, r.body_json, "
                    + "r.status, r.answer_json, r.actor_id, r.expires_at, r.suspend_requested, "
                    + "r.resume_dispatch_id, r.gmt_modified "
                    + "FROM dispatch_request r JOIN dispatch d ON d.id=r.dispatch_id AND d.tenant_id=r.tenant_id "
                    + "WHERE r.tenant_id=? AND r.status='PENDING' AND d.workitem_id IN (" + placeholders + ") "
                    + "ORDER BY r.id DESC";
            try {
                jdbc.query(sql, rs -> {
                    long wid = rs.getLong("workitem_id");
                    String answerRaw = rs.getString("answer_json");
                    var req = new DispatchRequestService.Request(
                            rs.getLong("id"),
                            rs.getLong("dispatch_id"),
                            rs.getString("kind"),
                            rs.getString("request_key"),
                            JSON.parseObject(rs.getString("body_json")),
                            rs.getString("status"),
                            answerRaw == null ? null : JSON.parseObject(answerRaw),
                            (Long) rs.getObject("actor_id"),
                            rs.getTimestamp("expires_at"),
                            rs.getBoolean("suspend_requested"),
                            (Long) rs.getObject("resume_dispatch_id"),
                            null
                    );
                    out.computeIfAbsent(wid, k -> new ArrayList<>()).add(req);
                }, params);
            } catch (org.springframework.jdbc.BadSqlGrammarException ignored) {
                // Table may not exist in older schemas.
            }
        }
        return out;
    }

    Draft prepare(long tenant, long item, String subject, Long agentId, String prompt) {
        jdbc.update("INSERT INTO workitem_quick_decision(tenant_id,workitem_id,subject_key,agent_id,prompt,generation_id,state,next_poll)"
                + " VALUES(?,?,?,?,?,?,'QUEUED',NOW(3)) ON DUPLICATE KEY UPDATE subject_key=VALUES(subject_key)",
                tenant, item, subject, agentId, prompt, UUID.randomUUID().toString());
        return find(tenant, item, subject, true);
    }

    void revise(Draft d, String prompt) {
        jdbc.update("UPDATE workitem_quick_decision SET prompt=?, generation_id=?, revision=revision+1, "
                + "state='QUEUED',next_poll=NOW(3),question=NULL,options_json=NULL WHERE id=?",
                prompt, UUID.randomUUID().toString(), d.id());
    }

    void applied(Draft d, long userId, String action, Integer choice, String instruction) {
        jdbc.update("UPDATE workitem_quick_decision SET state='APPLIED', actor_id=?, chosen_action=?, chosen_option=?, "
                + "instruction=?, applied_at=NOW(3) WHERE id=?", userId, action, choice, instruction, d.id());
    }

    int promoteToAutoAdvance(Draft d, Proposal p) {
        int nextRevision = d.revision() + 1;
        int updated = jdbc.update(
                "UPDATE workitem_quick_decision SET revision=?, question=?, options_json=?, state='READY' "
                        + "WHERE id=? AND revision=? AND state='READY'",
                nextRevision,
                p.question(),
                serializeProposalPayload(p),
                d.id(),
                d.revision()
        );
        if (updated != 1) {
            throw BizException.keyed(ErrorCode.CONFLICT, "workitem.quick_decision.changed", null,
                    "Decision context has changed.");
        }
        return nextRevision;
    }

    @Scheduled(fixedDelayString="${autowonder.quick-decision.poll-ms:1500}")
    public void poll() {
        if (!ready) return;
        // Leasing before the remote operation bounds work across nodes and accommodates worker restarts.
        for (Draft d : jdbc.query("SELECT * FROM workitem_quick_decision WHERE state IN " + ACTIVE + " "
                + "AND next_poll<=NOW(3) ORDER BY next_poll,id LIMIT 6", ROW)) {
            int claimed = jdbc.update("UPDATE workitem_quick_decision SET next_poll=TIMESTAMPADD(SECOND,30,NOW(3)) "
                    + "WHERE id=? AND revision=? AND state=? AND next_poll<=NOW(3)", d.id(), d.revision(), d.state());
            if (claimed == 0) continue;
            try {
                var result = intelligence.getResult(d.tenant(), d.generation());
                if (result == null) result = intelligence.invoke(d.tenant(), d.generation(), d.prompt());
                if (result == null || !result.isTerminal()) {
                    finish(d, "GENERATING", null);
                } else if ("SUCCESS".equals(result.status())) {
                    acceptResponse(d, result.content());
                } else {
                    finish(d, "AGENT_FAILED", null);
                }
            } catch (ExecutorProtocolCompatibilityException unsupported) {
                finish(d, "PROTOCOL", null);
            } catch (PlatformIntelligenceService.UnavailableException | com.aliyun.autowonder.conversation.AgentConversationService.NoAvailableExecutor unavailable) {
                deferForCapacity(d);
            } catch (org.springframework.dao.DataAccessException storageFailure) {
                log.warn("Decision storage call failed id={} revision={}", d.id(), d.revision(), storageFailure);
                finish(d, "STORAGE_FAILED", null);
            } catch (Exception error) {
                log.warn("Decision invocation failed id={} revision={}", d.id(), d.revision(), error);
                finish(d, "START_FAILED", null);
            }
        }
    }

    @Scheduled(fixedDelayString="${autowonder.quick-decision.revive-ms:300000}")
    public void reviveRecoverable() {
        if (!ready) return;
        for (Draft d : jdbc.query("SELECT * FROM workitem_quick_decision WHERE state IN " + RECOVERABLE + " "
                + "AND created_at>=TIMESTAMPADD(HOUR,-6,NOW(3)) AND next_poll<=TIMESTAMPADD(MINUTE,-5,NOW(3)) "
                + "ORDER BY next_poll,id LIMIT 4", ROW)) {
            String refreshedPrompt = resetCapacityRetries(d.prompt());
            jdbc.update("UPDATE workitem_quick_decision SET state='QUEUED',prompt=?,generation_id=?,next_poll=NOW(3) "
                    + "WHERE id=? AND revision=? AND state IN " + RECOVERABLE,
                    refreshedPrompt, UUID.randomUUID().toString(), d.id(), d.revision());
        }
    }

    private static String resetCapacityRetries(String prompt) {
        if (prompt == null) return null;
        int boundary = promptContextBoundary(prompt);
        if (boundary < 0 || boundary + 1 >= prompt.length()) return prompt;
        try {
            JSONObject context = JSON.parseObject(prompt.substring(boundary + 1));
            if (context == null || !context.containsKey("capacityRetries")) return prompt;
            context.remove("capacityRetries");
            return prompt.substring(0, boundary + 1) + context.toJSONString();
        } catch (RuntimeException ignored) {
            return prompt;
        }
    }

    private void deferForCapacity(Draft d) {
        int boundary = promptContextBoundary(d.prompt());
        JSONObject context = JSON.parseObject(d.prompt().substring(boundary + 1));
        Integer retries = context.getInteger("capacityRetries");
        if (retries != null && retries >= 3) {
            finish(d, "NO_CAPACITY", null);
            return;
        }
        context.put("capacityRetries", retries == null ? 1 : retries + 1);
        jdbc.update("UPDATE workitem_quick_decision SET state='WAIT_CAPACITY',prompt=?,next_poll=TIMESTAMPADD(SECOND,60,NOW(3)) "
                + "WHERE id=? AND revision=? AND generation_id=? AND state IN " + ACTIVE,
                d.prompt().substring(0, boundary + 1) + context.toJSONString(), d.id(), d.revision(), d.generation().toString());
    }

    private void finish(Draft d, String state, Proposal p) {
        jdbc.update("UPDATE workitem_quick_decision SET state=?,question=?,options_json=?,next_poll=TIMESTAMPADD(SECOND,4,NOW(3)) "
                + "WHERE id=? AND revision=? AND generation_id=? AND state IN " + ACTIVE, state,
                p == null ? null : p.question(), serializeProposalPayload(p),
                d.id(), d.revision(), d.generation().toString());
    }

    private static String serializeProposalPayload(Proposal p) {
        if (p == null) return null;
        JSONObject envelope = new JSONObject();
        envelope.put("options", p.options());
        envelope.put("nextOwner", p.nextOwner());
        envelope.put("autoExecutable", Boolean.TRUE.equals(p.autoExecutable()));
        envelope.put("recommendedOptionIndex", p.recommendedOptionIndex());
        envelope.put("autoBlockReason", p.autoBlockReason());
        return envelope.toJSONString();
    }

    private static StoredPayload parseStoredPayload(String raw) {
        if (raw == null || raw.isBlank()) {
            return new StoredPayload(List.of(), null, false, null, null);
        }
        String trimmed = raw.strip();
        if (trimmed.startsWith("[")) {
            List<Option> legacy = JSON.parseArray(trimmed, Option.class);
            return new StoredPayload(legacy == null ? List.of() : legacy, null, false, null, null);
        }
        if (trimmed.startsWith("{")) {
            JSONObject obj = JSON.parseObject(trimmed);
            JSONArray arr = obj == null ? null : obj.getJSONArray("options");
            List<Option> options = arr == null ? List.of() : JSON.parseArray(arr.toJSONString(), Option.class);
            String nextOwner = obj == null ? null : obj.getString("nextOwner");
            boolean autoExecutable = obj != null && Boolean.TRUE.equals(obj.getBoolean("autoExecutable"));
            Integer recommendedOptionIndex = obj == null ? null : obj.getInteger("recommendedOptionIndex");
            String autoBlockReason = obj == null ? null : obj.getString("autoBlockReason");
            return new StoredPayload(options == null ? List.of() : options,
                    nextOwner, autoExecutable, recommendedOptionIndex, autoBlockReason);
        }
        return new StoredPayload(List.of(), null, false, null, null);
    }

    private void acceptResponse(Draft d, String content) {
        int boundary = promptContextBoundary(d.prompt());
        JSONObject context = JSON.parseObject(d.prompt().substring(boundary + 1));
        Proposal proposal;
        try {
            proposal = parse(content, context);
        } catch (RuntimeException invalidResponse) {
            log.warn("Quick decision reply rejected id={} revision={} reason={}",
                    d.id(), d.revision(), invalidResponse.getMessage());
            if (Boolean.TRUE.equals(context.getBoolean("formatRetry"))) {
                finish(d, "INVALID_REPLY", null);
                return;
            }
            context.put("formatRetry", true);
            String correctedPrompt = d.prompt().substring(0, boundary)
                    + "\nThe prior response could not be parsed or exceeded length limits. Output ONLY one valid JSON object "
                    + "with double-quoted keys: {\"question\":\"...\",\"nextOwner\":\"AUTO_AGENT|HUMAN_DECISION|HUMAN_ACTION\","
                    + "\"autoExecutable\":false,\"recommendedOptionIndex\":0,\"autoBlockReason\":\"...\","
                    + "\"options\":[{\"label\":\"...\",\"actor\":\"AGENT|HUMAN\","
                    + "\"instruction\":\"...\",\"tradeoff\":\"...\",\"targetAgentId\":null,\"answer\":null}]}. "
                    + "Strict limits: question <= " + MAX_QUESTION_LENGTH + " chars (3 concise lines), autoBlockReason <= "
                    + MAX_AUTO_BLOCK_REASON_LENGTH + " chars, label <= " + MAX_LABEL_LENGTH
                    + " chars, tradeoff <= " + MAX_TRADEOFF_LENGTH + " chars (2 concise lines), instruction <= " + MAX_INSTRUCTION_LENGTH + " chars.\n"
                    + context.toJSONString();
            jdbc.update("UPDATE workitem_quick_decision SET state='QUEUED',prompt=?,generation_id=?,next_poll=NOW(3) "
                    + "WHERE id=? AND revision=? AND generation_id=? AND state IN " + ACTIVE, correctedPrompt,
                    UUID.randomUUID().toString(), d.id(), d.revision(), d.generation().toString());
            return;
        }
        finish(d, "READY", proposal);
    }

    static int promptContextBoundary(String prompt) {
        int marker = prompt.lastIndexOf("\n{");
        return marker >= 0 ? marker : prompt.indexOf('\n');
    }

    static Proposal parse(String response, JSONObject context) {
        String raw = response == null ? "" : response.strip();
        if (raw.isEmpty() || raw.length() > MAX_RESPONSE_LENGTH) throw invalid();
        Proposal parsed = parseCandidateProposal(raw);
        if (parsed == null || !text(parsed.question(), MAX_QUESTION_LENGTH) || parsed.options() == null
                || parsed.options().size() > 3) {
            throw invalid();
        }
        String kind = context == null ? null : context.getString("kind");
        if (parsed.options().isEmpty() && !"APPROVAL".equals(kind)) throw invalid();
        if ("PROGRESS".equals(kind) && parsed.options().size() < 2) throw invalid();

        Set<Long> allowedTargets = allowedTargetAgents(context);
        boolean allowHumanActor = "PROGRESS".equals(kind) || "HANDOFF".equals(kind);
        var labels = new HashSet<String>();
        List<Option> normalized = new ArrayList<>(parsed.options().size());
        for (Option option : parsed.options()) {
            if (option == null || !text(option.label(), MAX_LABEL_LENGTH)
                    || !labels.add(option.label().strip())
                    || !text(option.instruction(), MAX_INSTRUCTION_LENGTH)
                    || !text(option.tradeoff(), MAX_TRADEOFF_LENGTH)) {
                throw invalid();
            }
            if ("INPUT".equals(kind)) {
                if (option.answer() == null) throw invalid();
                DispatchRequestService.validateAnswer(context.getJSONObject("schema"), option.answer());
            }
            String actor = allowHumanActor && "HUMAN".equalsIgnoreCase(option.actor()) ? "HUMAN" : "AGENT";
            Long targetAgentId = "HUMAN".equals(actor) ? null : option.targetAgentId();
            if (targetAgentId != null && !allowedTargets.isEmpty() && !allowedTargets.contains(targetAgentId)) {
                targetAgentId = null;
            }
            normalized.add(new Option(option.label().strip(), option.instruction().strip(),
                    option.tradeoff().strip(), option.answer(), targetAgentId, null, actor));
        }
        AutoDispatchPolicy policy = normalizeAutoDispatch(kind, normalized,
                parsed.nextOwner(), parsed.autoExecutable(), parsed.recommendedOptionIndex(), parsed.autoBlockReason());
        return new Proposal(parsed.question().strip(), normalized,
                policy.nextOwner(), policy.autoExecutable(), policy.recommendedOptionIndex(), policy.autoBlockReason());
    }

    /**
     * Hard server-side safety gate for unattended auto-dispatch.
     * Never trusts LLM flags blindly: defaults conservatively so human gates and invalid indices never auto-fire.
     */
    static AutoDispatchPolicy normalizeAutoDispatch(String kind, List<Option> options,
                                                    String rawNextOwner, Boolean rawAutoExecutable,
                                                    Integer rawRecommendedIndex, String rawAutoBlockReason) {
        List<Option> safeOptions = options == null ? List.of() : options;
        if ("APPROVAL".equals(kind)) {
            return new AutoDispatchPolicy(OWNER_HUMAN_DECISION, false, null,
                    cleanBlockReason(rawAutoBlockReason, "当前存在待人工审批请求，需真人确认批准或驳回。"));
        }
        Integer validIndex = rawRecommendedIndex != null
                && rawRecommendedIndex >= 0
                && rawRecommendedIndex < safeOptions.size()
                ? rawRecommendedIndex : null;
        String owner = parseNextOwner(rawNextOwner);
        if (owner == null) {
            boolean humanFirst = validIndex != null
                    ? safeOptions.get(validIndex).isHumanAction()
                    : (!safeOptions.isEmpty() && safeOptions.stream().allMatch(Option::isHumanAction));
            owner = humanFirst ? OWNER_HUMAN_ACTION : OWNER_HUMAN_DECISION;
        }
        boolean autoExecutable = OWNER_AUTO_AGENT.equals(owner) && Boolean.TRUE.equals(rawAutoExecutable);
        if (validIndex == null) {
            autoExecutable = false;
            if (OWNER_AUTO_AGENT.equals(owner)) {
                owner = OWNER_HUMAN_DECISION;
            }
        } else if (safeOptions.get(validIndex).isHumanAction()) {
            autoExecutable = false;
            if (OWNER_AUTO_AGENT.equals(owner)) {
                owner = OWNER_HUMAN_ACTION;
            }
        } else if (!autoExecutable && OWNER_AUTO_AGENT.equals(owner)) {
            owner = OWNER_HUMAN_DECISION;
        }
        String blockReason = autoExecutable ? null : cleanBlockReason(rawAutoBlockReason,
                OWNER_HUMAN_ACTION.equals(owner)
                        ? "需先由人工在平台外完成前置操作后再继续推进。"
                        : "需真人确认前置条件或业务方案后方可继续推进。");
        return new AutoDispatchPolicy(owner, autoExecutable, validIndex, blockReason);
    }

    private static String parseNextOwner(String raw) {
        if (raw == null || raw.isBlank()) return null;
        String normalized = raw.strip().toUpperCase(java.util.Locale.ROOT);
        return switch (normalized) {
            case OWNER_AUTO_AGENT, OWNER_HUMAN_DECISION, OWNER_HUMAN_ACTION -> normalized;
            default -> null;
        };
    }

    private static String cleanBlockReason(String raw, String fallback) {
        if (raw == null || raw.isBlank()) return fallback;
        String cleaned = raw.replaceAll("[\\r\\n]+", " ").replaceAll("\\s{2,}", " ").strip();
        if (cleaned.isEmpty()) return fallback;
        return cleaned.length() <= MAX_AUTO_BLOCK_REASON_LENGTH
                ? cleaned
                : cleaned.substring(0, MAX_AUTO_BLOCK_REASON_LENGTH - 1) + "…";
    }

    private static Proposal parseCandidateProposal(String raw) {
        // 1. Prefer fenced ```json ... ``` blocks (last valid block wins if the model wrote notes first).
        List<String> fenced = new ArrayList<>();
        Matcher matcher = FENCED_JSON.matcher(raw);
        while (matcher.find()) {
            fenced.add(matcher.group(1).strip());
        }
        for (int i = fenced.size() - 1; i >= 0; i--) {
            Proposal p = tryParseProposal(fenced.get(i));
            if (p != null) return p;
        }
        // 2. Try balanced JSON object spans from last to first so stray braces in prose don't break parsing.
        List<String> spans = extractBalancedJsonObjects(raw);
        for (int i = spans.size() - 1; i >= 0; i--) {
            Proposal p = tryParseProposal(spans.get(i));
            if (p != null) return p;
        }
        // 3. Fallback to outermost braces.
        int start = raw.indexOf('{');
        int end = raw.lastIndexOf('}');
        if (start >= 0 && end > start) {
            return tryParseProposal(raw.substring(start, end + 1));
        }
        return null;
    }

    private static Proposal tryParseProposal(String candidate) {
        if (candidate == null || candidate.isBlank()) return null;
        try {
            Proposal p = JSON.parseObject(candidate, Proposal.class);
            return p != null && p.question() != null && p.options() != null ? p : null;
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    private static List<String> extractBalancedJsonObjects(String raw) {
        List<String> spans = new ArrayList<>();
        int depth = 0;
        int start = -1;
        boolean inString = false;
        boolean escaped = false;
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (inString) {
                if (escaped) {
                    escaped = false;
                } else if (c == '\\') {
                    escaped = true;
                } else if (c == '"') {
                    inString = false;
                }
                continue;
            }
            if (c == '"') {
                inString = true;
            } else if (c == '{') {
                if (depth == 0) start = i;
                depth++;
            } else if (c == '}' && depth > 0) {
                depth--;
                if (depth == 0 && start >= 0) {
                    spans.add(raw.substring(start, i + 1));
                    start = -1;
                }
            }
        }
        return spans;
    }

    private static Set<Long> allowedTargetAgents(JSONObject context) {
        Set<Long> allowed = new HashSet<>();
        if (context == null) return allowed;
        JSONArray ids = context.getJSONArray("allowedTargetAgentIds");
        if (ids == null) return allowed;
        for (int i = 0; i < ids.size(); i++) {
            Long id = ids.getLong(i);
            if (id != null && id > 0) allowed.add(id);
        }
        return allowed;
    }

    static boolean text(String value, int max) { return value != null && !value.isBlank() && value.length() <= max; }
    static BizException invalid() { return new BizException(ErrorCode.PARAM_INVALID); }
}
