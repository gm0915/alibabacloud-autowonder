package com.aliyun.autowonder.workitem.decision;

import com.aliyun.autowonder.agent.AgentDO;
import com.aliyun.autowonder.agent.AgentDao;
import com.aliyun.autowonder.agent.AgentVersionDO;
import com.aliyun.autowonder.agent.AgentVersionDao;
import com.aliyun.autowonder.agent.PlatformAgentSeeder;
import com.aliyun.autowonder.artifact.ArtifactDO;
import com.aliyun.autowonder.artifact.ArtifactDao;
import com.aliyun.autowonder.artifact.ArtifactService;
import com.aliyun.autowonder.clarification.ClarificationDO;
import com.aliyun.autowonder.clarification.ClarificationDao;
import com.aliyun.autowonder.dispatch.AgentSdlcResolver;
import com.aliyun.autowonder.dispatch.DispatchDO;
import com.aliyun.autowonder.dispatch.DispatchRuntimeEventDO;
import com.aliyun.autowonder.dispatch.DispatchRuntimeEventDao;
import com.aliyun.autowonder.dispatch.DispatchService;
import com.aliyun.autowonder.dispatch.DispatchStatus;
import com.aliyun.autowonder.json.JSON;
import com.aliyun.autowonder.json.JSONObject;
import com.aliyun.autowonder.sdlc.SdlcDO;
import com.aliyun.autowonder.sdlc.SdlcDao;
import com.aliyun.autowonder.sdlc.SdlcStepDO;
import com.aliyun.autowonder.sdlc.SdlcStepDao;
import com.aliyun.autowonder.squad.SquadMemberDO;
import com.aliyun.autowonder.squad.SquadMemberDao;
import com.aliyun.autowonder.squad.workflow.SquadWorkflowDO;
import com.aliyun.autowonder.squad.workflow.SquadWorkflowDao;
import com.aliyun.autowonder.statemachine.StatusNodeDO;
import com.aliyun.autowonder.statemachine.StatusNodeDao;
import com.aliyun.autowonder.user.UserDO;
import com.aliyun.autowonder.user.UserDao;
import com.aliyun.autowonder.workitem.DispatchStepTimings;
import com.aliyun.autowonder.workitem.WorkitemCommentDO;
import com.aliyun.autowonder.workitem.WorkitemCommentDao;
import com.aliyun.autowonder.workitem.WorkitemDO;
import com.aliyun.autowonder.workitem.dto.StepTimingVO;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Date;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Assembles bounded, workflow-aware workitem context (latest status, authored comments,
 * execution history with real step progress, deliverable reports, SDLC steps & instructions,
 * and squad teammates) for quick decision and quick advance suggestions.
 */
@Component
public class DecisionContextAssembler {
    private static final Logger log = LoggerFactory.getLogger(DecisionContextAssembler.class);

    private static final int MAX_DESCRIPTION_CHARS = 3200;
    private static final int MAX_CLARIFICATION_CHARS = 1500;
    private static final int MAX_COMMENTS = 10;
    private static final int MAX_NEWEST_COMMENT_CHARS = 2200;
    private static final int MAX_OLDER_COMMENT_CHARS = 1100;
    private static final int MAX_TOTAL_COMMENTS_CHARS = 14000;
    private static final int MAX_EXECUTIONS = 8;
    private static final int MAX_DELIVERABLES = 3;
    private static final int MAX_DELIVERABLE_CHARS = 2200;
    private static final int MAX_TOTAL_DELIVERABLE_CHARS = 6000;
    private static final long MAX_DELIVERABLE_BYTES = 256L * 1024L;
    private static final int MAX_CURRENT_STEP_INSTRUCTION_CHARS = 2200;
    private static final int MAX_OTHER_STEP_INSTRUCTION_CHARS = 900;
    private static final int MAX_TOTAL_SDLC_INSTRUCTION_CHARS = 7500;
    private static final int MAX_SQUAD_GRAPH_CHARS = 2400;
    private static final int MAX_TEAMMATES = 8;

    private static final Pattern RUNTIME_NARRATION_PREFIX = Pattern.compile(
            "^(?i)(i['’]ll start by reading|i will start by reading|now let me read|let me read|"
                    + "let me check|let me inspect|first,? let me|i have the full picture|"
                    + "i['’]m going to read|let['’]s start by reading|starting by reading)");

    private final WorkitemCommentDao comments;
    private final ClarificationDao clarifications;
    private final StatusNodeDao nodes;
    private final SdlcDao sdlcs;
    private final SdlcStepDao steps;
    private final AgentDao agents;
    private final AgentVersionDao agentVersions;
    private final AgentSdlcResolver flows;
    private final UserDao users;
    private final SquadMemberDao squadMembers;
    private final SquadWorkflowDao squadWorkflows;
    private final ArtifactDao artifacts;
    private final ArtifactService artifactService;
    private final DispatchRuntimeEventDao runtimeEvents;

    @Autowired
    public DecisionContextAssembler(WorkitemCommentDao comments,
                                    ClarificationDao clarifications,
                                    StatusNodeDao nodes,
                                    SdlcDao sdlcs,
                                    SdlcStepDao steps,
                                    AgentDao agents,
                                    AgentVersionDao agentVersions,
                                    AgentSdlcResolver flows,
                                    UserDao users,
                                    SquadMemberDao squadMembers,
                                    SquadWorkflowDao squadWorkflows,
                                    ArtifactDao artifacts,
                                    ArtifactService artifactService,
                                    DispatchRuntimeEventDao runtimeEvents) {
        this.comments = comments;
        this.clarifications = clarifications;
        this.nodes = nodes;
        this.sdlcs = sdlcs;
        this.steps = steps;
        this.agents = agents;
        this.agentVersions = agentVersions;
        this.flows = flows;
        this.users = users;
        this.squadMembers = squadMembers;
        this.squadWorkflows = squadWorkflows;
        this.artifacts = artifacts;
        this.artifactService = artifactService;
        this.runtimeEvents = runtimeEvents;
    }

    /** Constructor without runtimeEvents for focused unit tests. */
    public DecisionContextAssembler(WorkitemCommentDao comments,
                                    ClarificationDao clarifications,
                                    StatusNodeDao nodes,
                                    SdlcDao sdlcs,
                                    SdlcStepDao steps,
                                    AgentDao agents,
                                    AgentVersionDao agentVersions,
                                    AgentSdlcResolver flows,
                                    UserDao users,
                                    SquadMemberDao squadMembers,
                                    SquadWorkflowDao squadWorkflows,
                                    ArtifactDao artifacts,
                                    ArtifactService artifactService) {
        this(comments, clarifications, nodes, sdlcs, steps, agents, agentVersions, flows,
                users, squadMembers, squadWorkflows, artifacts, artifactService, null);
    }

    /** Minimal constructor for unit tests that only wire core DAOs. */
    public DecisionContextAssembler(WorkitemCommentDao comments,
                                    StatusNodeDao nodes,
                                    SdlcStepDao steps,
                                    AgentDao agents,
                                    AgentSdlcResolver flows) {
        this(comments, null, nodes, null, steps, agents, null, flows, null, null, null, null, null, null);
    }

    Long latestCommentId(long tenantId, long workitemId) {
        if (comments == null) return null;
        Long id = comments.latestCommentId(tenantId, workitemId);
        if (id != null && id > 0) return id;
        List<WorkitemCommentDO> rows = comments.listByWorkitem(tenantId, workitemId);
        if (rows == null || rows.isEmpty() || rows.get(0) == null) return null;
        Long rowId = rows.get(0).getId();
        return rowId != null && rowId > 0 ? rowId : null;
    }

    JSONObject buildContext(QuickDecisionService.Subject s,
                            StatusNodeDO statusNode,
                            List<DispatchDO> history,
                            DecisionSuggestions.Draft previous,
                            String followup,
                            List<DecisionSuggestions.Option> previousFallbackOptions) {
        WorkitemDO w = s.item();
        long tenantId = w.getTenantId();
        Map<Long, AgentDO> agentCache = new HashMap<>();
        Map<Long, AgentVersionDO> versionCache = new HashMap<>();
        Map<Long, UserDO> userCache = new HashMap<>();

        JSONObject context = new JSONObject(true);
        context.put("kind", s.kind());
        context.put("title", w.getTitle());
        context.put("description", clipHeadTail(w.getContentMd(), MAX_DESCRIPTION_CHARS));

        JSONObject workitem = new JSONObject(true);
        workitem.put("workType", w.getWorkType());
        if (w.getTags() != null && !w.getTags().isBlank()) workitem.put("tags", w.getTags());
        if (w.getPriority() != null) workitem.put("priority", w.getPriority());
        if (statusNode != null) {
            JSONObject status = new JSONObject(true);
            status.put("name", statusNode.getName());
            status.put("code", statusNode.getCode());
            status.put("category", statusNode.getCategory());
            workitem.put("status", status);
        }
        workitem.put("assignee", describeAssignee(tenantId, w, agentCache, versionCache, userCache));
        if (clarifications != null) {
            ClarificationDO clarification = clarifications.findByWorkitem(w.getId());
            if (clarification != null && Objects.equals(tenantId, clarification.getTenantId())
                    && clarification.getContentMd() != null && !clarification.getContentMd().isBlank()) {
                workitem.put("clarification", clipHeadTail(clarification.getContentMd(), MAX_CLARIFICATION_CHARS));
            }
        }
        context.put("workitem", workitem);

        if (s.source() != null) {
            String cleanedLast = cleanResultSummary(s.source().getResultSummary(), 1200);
            if (cleanedLast != null) context.put("lastResult", cleanedLast);
            if (s.source().getError() != null && !s.source().getError().isBlank()) {
                context.put("lastError", clipHeadTail(s.source().getError(), 800));
            }
            context.put("lastFormalDispatchStatus", s.source().getStatus());
        }
        if (s.progress()) {
            context.put("hasQueuedOrActiveExecution", s.existingExecution());
        }

        List<JSONObject> commentEntries = buildComments(tenantId, w.getId(), agentCache, versionCache, userCache);
        context.put("commentsNewestFirst", commentEntries);

        List<JSONObject> executionHistory = buildExecutionHistory(tenantId, history, agentCache, versionCache);
        if (!executionHistory.isEmpty()) {
            context.put("executionHistoryNewestFirst", executionHistory);
        }

        List<JSONObject> deliverables = buildDeliverables(tenantId, w.getId());
        if (!deliverables.isEmpty()) {
            context.put("deliverablesNewestFirst", deliverables);
        }

        List<Long> allowedTargetAgentIds = new ArrayList<>();
        SdlcStepDO entryStep = resolveEntryStep(tenantId, s);
        JSONObject workflow = buildWorkflowContext(tenantId, s, entryStep, agentCache, versionCache, allowedTargetAgentIds);
        if (!workflow.isEmpty()) {
            context.put("workflow", workflow);
        }
        if (!allowedTargetAgentIds.isEmpty()) {
            context.put("allowedTargetAgentIds", allowedTargetAgentIds);
        }

        if (s.request() != null) {
            context.put("request", s.request().body().getString("message"));
            context.put("schema", s.request().body().getJSONObject("schema"));
            context.put("evidence", clipHeadTail(s.request().body().getString("context"), 2400));
        }
        if (previous != null) {
            context.put("previousQuestion", previous.question());
            context.put("previousOptions", s.progress() && previous.options().isEmpty()
                    ? previousFallbackOptions : previous.options());
            context.put("humanQuestion", followup);
        }
        return context;
    }

    /** Builds a clean, factual fallback summary while AI suggestions are queued/generating/unavailable. */
    String buildFallbackSummary(QuickDecisionService.Subject s, StatusNodeDO statusNode) {
        if (s.request() != null) {
            return clip(s.request().body().getString("message"), 400);
        }
        long tenantId = s.item().getTenantId();
        List<String> lines = new ArrayList<>();
        StringBuilder head = new StringBuilder();
        if (statusNode != null && statusNode.getName() != null && !statusNode.getName().isBlank()) {
            head.append("当前状态：").append(statusNode.getName().strip());
        }
        if (s.source() != null && s.source().getStatus() != null) {
            if (!head.isEmpty()) head.append(" · ");
            String stepHint = describeSourceStageForFallback(tenantId, s);
            head.append("最近执行：").append(stepHint);
        } else {
            SdlcStepDO entryStep = resolveEntryStep(tenantId, s);
            if (entryStep != null && entryStep.getName() != null && !entryStep.getName().isBlank()) {
                if (!head.isEmpty()) head.append(" · ");
                head.append("待启动步骤：").append(entryStep.getName().strip());
            }
        }
        if (!head.isEmpty()) lines.add(head.toString());

        if (s.source() != null && s.source().getError() != null && !s.source().getError().isBlank()) {
            lines.add("异常信息：" + singleLine(clip(s.source().getError(), 180)));
        } else if (s.source() != null) {
            String cleanSummary = cleanResultSummary(s.source().getResultSummary(), 200);
            if (cleanSummary != null) {
                lines.add("最近交付摘要：" + singleLine(cleanSummary));
            }
        }

        WorkitemCommentDO latestComment = findLatestSubstantiveComment(tenantId, s.item().getId());
        if (latestComment != null) {
            Map<Long, AgentDO> agentCache = new HashMap<>();
            Map<Long, AgentVersionDO> versionCache = new HashMap<>();
            Map<Long, UserDO> userCache = new HashMap<>();
            String author = resolveAuthorName(tenantId, latestComment.getAuthorType(), latestComment.getAuthorRef(),
                    agentCache, versionCache, userCache);
            String excerpt = singleLine(clip(latestComment.getContentMd(), 220));
            if (excerpt != null && !excerpt.isBlank()) {
                lines.add("最新评论（" + author + "）：" + excerpt);
            }
        }
        return lines.isEmpty() ? null : String.join("\n", lines);
    }

    private String describeSourceStageForFallback(long tenantId, QuickDecisionService.Subject s) {
        DispatchDO source = s.source();
        if (source == null) return "未开始";
        String status = source.getStatus();
        if (DispatchStatus.SUCCEEDED.equals(status)) {
            return "本轮步骤已全部完成";
        }
        SdlcStepDO entryStep = resolveEntryStep(tenantId, s);
        Long sdlcId = entryStep != null ? entryStep.getSdlcId() : s.item().getSdlcId();
        List<SdlcStepDO> ordered = sdlcId == null ? List.of() : loadOrderedSteps(tenantId, sdlcId);
        List<StepTimingVO> timings = resolveStepTimings(tenantId, s.item().getId(), source, ordered);
        String stoppedStep = findStoppedStepName(timings);
        String base = formatDispatchStatus(status);
        return stoppedStep == null ? base : base + "（停在「" + stoppedStep + "」）";
    }

    private WorkitemCommentDO findLatestSubstantiveComment(long tenantId, long workitemId) {
        if (comments == null) return null;
        List<WorkitemCommentDO> rows = comments.listByWorkitem(tenantId, workitemId);
        if (rows == null) return null;
        for (WorkitemCommentDO row : rows) {
            if (row == null || !Objects.equals(tenantId, row.getTenantId())) continue;
            if (row.getContentMd() == null || row.getContentMd().isBlank()) continue;
            if (isRuntimeNarrationNoise(row.getContentMd())) continue;
            return row;
        }
        return null;
    }

    private List<JSONObject> buildComments(long tenantId, long workitemId,
                                           Map<Long, AgentDO> agentCache,
                                           Map<Long, AgentVersionDO> versionCache,
                                           Map<Long, UserDO> userCache) {
        if (comments == null) return List.of();
        List<WorkitemCommentDO> rows = comments.listByWorkitem(tenantId, workitemId);
        if (rows != null && !rows.isEmpty()) {
            List<JSONObject> result = new ArrayList<>();
            int usedChars = 0;
            for (WorkitemCommentDO row : rows) {
                if (result.size() >= MAX_COMMENTS || usedChars >= MAX_TOTAL_COMMENTS_CHARS) break;
                if (row == null || !Objects.equals(tenantId, row.getTenantId())) continue;
                String raw = row.getContentMd();
                if (raw == null || raw.isBlank()) continue;
                int limit = result.size() < 3 ? MAX_NEWEST_COMMENT_CHARS : MAX_OLDER_COMMENT_CHARS;
                int remaining = MAX_TOTAL_COMMENTS_CHARS - usedChars;
                String clipped = clipHeadTail(raw, Math.min(limit, remaining));
                if (clipped == null || clipped.isBlank()) continue;
                JSONObject item = new JSONObject(true);
                if (row.getGmtCreate() != null) item.put("createdAt", formatTime(row.getGmtCreate()));
                item.put("authorType", row.getAuthorType());
                item.put("authorName", resolveAuthorName(tenantId, row.getAuthorType(), row.getAuthorRef(),
                        agentCache, versionCache, userCache));
                item.put("content", clipped);
                result.add(item);
                usedChars += clipped.length();
            }
            return result;
        }
        // Fallback for unit tests mocking only latestDecisionContext.
        List<String> legacy = comments.latestDecisionContext(tenantId, workitemId);
        if (legacy == null || legacy.isEmpty()) return List.of();
        List<JSONObject> result = new ArrayList<>();
        for (String text : legacy) {
            if (text == null || text.isBlank()) continue;
            JSONObject item = new JSONObject(true);
            item.put("content", clipHeadTail(text, MAX_OLDER_COMMENT_CHARS));
            result.add(item);
        }
        return result;
    }

    private List<JSONObject> buildExecutionHistory(long tenantId, List<DispatchDO> history,
                                                   Map<Long, AgentDO> agentCache,
                                                   Map<Long, AgentVersionDO> versionCache) {
        if (history == null || history.isEmpty()) return List.of();
        List<DispatchDO> formal = history.stream()
                .filter(d -> d != null && !DispatchService.isInteractionDispatchValue(d))
                .sorted(Comparator.comparingLong((DispatchDO d) -> d.getId() == null ? 0L : d.getId()).reversed())
                .limit(MAX_EXECUTIONS)
                .toList();
        List<JSONObject> result = new ArrayList<>();
        for (DispatchDO d : formal) {
            JSONObject row = new JSONObject(true);
            row.put("status", d.getStatus());
            if (d.getAttempt() != null) row.put("attempt", d.getAttempt());
            if (d.getResumeMode() != null) row.put("resumeMode", d.getResumeMode());
            if (d.getGmtCreate() != null) row.put("startedAt", formatTime(d.getGmtCreate()));
            if (d.getGmtModified() != null) row.put("endedAt", formatTime(d.getGmtModified()));
            if (d.getAgentId() != null) {
                AgentDO agent = loadAgent(tenantId, d.getAgentId(), agentCache);
                if (agent != null) row.put("agentName", agent.getName());
                AgentVersionDO version = loadVersion(tenantId,
                        d.getAgentVersionId() != null ? d.getAgentVersionId()
                                : agent == null ? null : agent.getOnlineVersionId(),
                        versionCache);
                if (version != null) {
                    if (version.getRoleCode() != null) row.put("roleCode", version.getRoleCode());
                    if (version.getRoleName() != null) row.put("roleName", version.getRoleName());
                }
            }
            if (d.getSdlcStepId() != null && steps != null) {
                SdlcStepDO step = steps.findById(d.getSdlcStepId());
                if (step != null && Objects.equals(tenantId, step.getTenantId())) {
                    row.put("entryStepName", step.getName());
                }
            }
            if (d.getError() != null && !d.getError().isBlank()) {
                row.put("error", clipHeadTail(d.getError(), 800));
            }
            String cleanSummary = cleanResultSummary(d.getResultSummary(), 1000);
            if (cleanSummary != null) {
                row.put("resultSummary", cleanSummary);
            }
            result.add(row);
        }
        return result;
    }

    private List<JSONObject> buildDeliverables(long tenantId, long workitemId) {
        if (artifacts == null || artifactService == null) return List.of();
        List<ArtifactDO> rows;
        try {
            rows = artifacts.listByWorkitem(tenantId, workitemId);
        } catch (RuntimeException e) {
            log.debug("Quick decision artifact lookup skipped workitemId={}", workitemId, e);
            return List.of();
        }
        if (rows == null || rows.isEmpty()) return List.of();

        List<ArtifactDO> candidates = rows.stream()
                .filter(a -> a != null && Objects.equals(tenantId, a.getTenantId()) && isDeliverableReport(a))
                .sorted(Comparator
                        .comparingInt((ArtifactDO a) -> deliverablePriority(a.getName()))
                        .thenComparing(Comparator.comparingLong((ArtifactDO a) -> a.getId() == null ? 0L : a.getId()).reversed()))
                .toList();

        List<JSONObject> result = new ArrayList<>();
        Set<String> seenNames = new LinkedHashSet<>();
        int usedChars = 0;
        for (ArtifactDO a : candidates) {
            if (result.size() >= MAX_DELIVERABLES || usedChars >= MAX_TOTAL_DELIVERABLE_CHARS) break;
            String logical = normalizeArtifactName(a.getName());
            if (!seenNames.add(logical)) continue;
            try {
                ArtifactService.PreviewContent preview = artifactService.getPreviewContent(a.getId(), tenantId);
                if (preview == null || preview.getBytes() == null || preview.getBytes().length == 0) continue;
                String text = new String(preview.getBytes(), StandardCharsets.UTF_8);
                if (text.isBlank()) continue;
                int budget = Math.min(MAX_DELIVERABLE_CHARS, MAX_TOTAL_DELIVERABLE_CHARS - usedChars);
                String excerpt = clipHeadTail(text, budget);
                if (excerpt == null || excerpt.isBlank()) continue;
                JSONObject item = new JSONObject(true);
                item.put("name", logical);
                item.put("type", a.getType());
                if (a.getGmtCreate() != null) item.put("createdAt", formatTime(a.getGmtCreate()));
                item.put("excerpt", excerpt);
                result.add(item);
                usedChars += excerpt.length();
            } catch (RuntimeException ignored) {
                log.debug("Quick decision deliverable preview unavailable artifactId={}", a.getId());
            }
        }
        return result;
    }

    private JSONObject buildWorkflowContext(long tenantId,
                                            QuickDecisionService.Subject s,
                                            SdlcStepDO entryStep,
                                            Map<Long, AgentDO> agentCache,
                                            Map<Long, AgentVersionDO> versionCache,
                                            List<Long> allowedTargetAgentIds) {
        JSONObject workflow = new JSONObject(true);
        Long workerId = s.workerId();
        AgentDO worker = workerId == null ? null : loadAgent(tenantId, workerId, agentCache);
        AgentVersionDO workerVersion = worker == null ? null : loadVersion(tenantId, worker.getOnlineVersionId(), versionCache);

        if (worker != null) {
            JSONObject cw = new JSONObject(true);
            cw.put("name", worker.getName());
            if (workerVersion != null) {
                if (workerVersion.getRoleCode() != null) cw.put("roleCode", workerVersion.getRoleCode());
                if (workerVersion.getRoleName() != null) cw.put("roleName", workerVersion.getRoleName());
                if (workerVersion.getBusinessBackground() != null && !workerVersion.getBusinessBackground().isBlank()) {
                    cw.put("businessBackground", clip(workerVersion.getBusinessBackground(), 500));
                }
                if (workerVersion.getResponsibilities() != null && !workerVersion.getResponsibilities().isBlank()) {
                    cw.put("responsibilities", clip(workerVersion.getResponsibilities(), 800));
                }
            }
            workflow.put("currentWorker", cw);
        }

        Long sdlcId = entryStep != null ? entryStep.getSdlcId() : s.item().getSdlcId();
        if (sdlcId == null && workerVersion != null) sdlcId = workerVersion.getSdlcId();
        if (sdlcId == null && workerId != null && flows != null) sdlcId = flows.resolveSdlcId(tenantId, workerId);

        List<SdlcStepDO> orderedSteps = sdlcId == null ? List.of() : loadOrderedSteps(tenantId, sdlcId);
        List<StepTimingVO> latestTimings = resolveStepTimings(tenantId, s.item().getId(), s.source(), orderedSteps);
        JSONObject latestProgress = buildLatestExecutionProgress(s.source(), worker, orderedSteps, latestTimings);
        if (!latestProgress.isEmpty()) {
            workflow.put("latestExecutionProgress", latestProgress);
        }

        if (sdlcId != null) {
            JSONObject sdlcJson = buildSdlcSummary(tenantId, sdlcId, orderedSteps, s.source(), latestTimings);
            if (!sdlcJson.isEmpty()) {
                workflow.put("currentSdlc", sdlcJson);
            }
        }

        // Squad workflow graph + digital teammates so the advisor knows cross-role handoffs (e.g. PD -> RD -> QA).
        List<AgentDO> teammates = new ArrayList<>();
        Set<Long> seenAgentIds = new LinkedHashSet<>();
        if (worker != null && isOnlineWorker(tenantId, worker) && seenAgentIds.add(worker.getId())) {
            teammates.add(worker);
        }
        String squadGraph = null;
        if (workerId != null && squadMembers != null) {
            List<SquadMemberDO> memberships = squadMembers.listByAgent(workerId);
            if (memberships != null) {
                for (SquadMemberDO membership : memberships) {
                    if (membership == null || !Objects.equals(tenantId, membership.getTenantId())
                            || membership.getSquadId() == null) continue;
                    if (squadGraph == null && squadWorkflows != null) {
                        SquadWorkflowDO sw = squadWorkflows.findLatest(tenantId, membership.getSquadId());
                        if (sw != null && sw.getGraphJson() != null && !sw.getGraphJson().isBlank()) {
                            squadGraph = clipHeadTail(sw.getGraphJson(), MAX_SQUAD_GRAPH_CHARS);
                        }
                    }
                    List<SquadMemberDO> members = squadMembers.listBySquad(membership.getSquadId());
                    if (members == null) continue;
                    for (SquadMemberDO m : members) {
                        if (m == null || !Objects.equals(tenantId, m.getTenantId()) || m.getAgentId() == null) continue;
                        if (!seenAgentIds.add(m.getAgentId())) continue;
                        AgentDO mate = loadAgent(tenantId, m.getAgentId(), agentCache);
                        if (isOnlineWorker(tenantId, mate)) teammates.add(mate);
                    }
                }
            }
        }
        if (teammates.size() <= 1 && agents != null) {
            List<AgentDO> workspaceAgents = agents.listByTenant(tenantId);
            if (workspaceAgents != null) {
                for (AgentDO a : workspaceAgents) {
                    if (teammates.size() >= MAX_TEAMMATES) break;
                    if (isOnlineWorker(tenantId, a) && seenAgentIds.add(a.getId())) {
                        teammates.add(a);
                    }
                }
            }
        }
        if (squadGraph != null) {
            workflow.put("squadWorkflowGraph", squadGraph);
        }
        if (!teammates.isEmpty()) {
            List<JSONObject> mateJson = new ArrayList<>();
            for (AgentDO mate : teammates.stream().limit(MAX_TEAMMATES).toList()) {
                allowedTargetAgentIds.add(mate.getId());
                JSONObject item = new JSONObject(true);
                item.put("agentId", mate.getId());
                item.put("name", mate.getName());
                item.put("current", Objects.equals(workerId, mate.getId()));
                AgentVersionDO mv = loadVersion(tenantId, mate.getOnlineVersionId(), versionCache);
                if (mv != null) {
                    if (mv.getRoleCode() != null) item.put("roleCode", mv.getRoleCode());
                    if (mv.getRoleName() != null) item.put("roleName", mv.getRoleName());
                    if (mv.getResponsibilities() != null && !mv.getResponsibilities().isBlank()) {
                        item.put("responsibilities", clip(mv.getResponsibilities(), 300));
                    }
                    if (mv.getSdlcId() != null) {
                        if (sdlcs != null) {
                            SdlcDO mateSdlc = sdlcs.findById(mv.getSdlcId());
                            if (mateSdlc != null && Objects.equals(tenantId, mateSdlc.getTenantId())) {
                                item.put("sdlcName", mateSdlc.getName());
                            }
                        }
                        List<String> stepNames = loadStepNames(tenantId, mv.getSdlcId());
                        if (!stepNames.isEmpty()) item.put("steps", stepNames);
                    }
                }
                mateJson.add(item);
            }
            workflow.put("digitalTeammates", mateJson);
        }
        return workflow;
    }

    private JSONObject buildLatestExecutionProgress(DispatchDO source, AgentDO worker,
                                                    List<SdlcStepDO> orderedSteps,
                                                    List<StepTimingVO> timings) {
        JSONObject progress = new JSONObject(true);
        if (source == null) {
            progress.put("status", "NOT_STARTED");
            progress.put("allStepsCompleted", false);
            progress.put("summary", "尚未发起过正式执行，启动后将从工作流第 1 步开始。");
            return progress;
        }
        String status = source.getStatus();
        String workerName = worker == null ? "当前数字员工" : worker.getName();
        progress.put("workerName", workerName);
        progress.put("status", status);

        List<JSONObject> stepRows = new ArrayList<>();
        if (!timings.isEmpty()) {
            for (int i = 0; i < timings.size(); i++) {
                StepTimingVO tv = timings.get(i);
                JSONObject r = new JSONObject(true);
                r.put("order", i + 1);
                r.put("name", tv.getName());
                r.put("status", tv.getStatus());
                stepRows.add(r);
            }
            progress.put("stepStatuses", stepRows);
        }

        boolean succeeded = DispatchStatus.SUCCEEDED.equals(status);
        String stoppedStep = findStoppedStepName(timings);
        boolean allDone = succeeded && stoppedStep == null;
        progress.put("allStepsCompleted", allDone);
        if (stoppedStep != null) {
            progress.put("stoppedAtStepName", stoppedStep);
        }
        if (allDone) {
            int count = !timings.isEmpty() ? timings.size() : orderedSteps.size();
            String countText = count > 0 ? "全部 " + count + " 个步骤" : "本轮全部步骤";
            progress.put("summary", "最近一次执行（" + workerName + "）已完成" + countText
                    + "并结束，当前无运行中任务；注意不要误判为停在第 1 步。若再次派发，将开启新一轮处理。");
        } else if (stoppedStep != null) {
            progress.put("summary", "最近一次执行（" + workerName + "）在步骤「" + stoppedStep
                    + "」结束（状态：" + formatDispatchStatus(status) + "）。");
        } else {
            progress.put("summary", "最近一次执行（" + workerName + "）状态为：" + formatDispatchStatus(status) + "。");
        }
        return progress;
    }

    private List<StepTimingVO> resolveStepTimings(long tenantId, long workitemId, DispatchDO source,
                                                  List<SdlcStepDO> orderedSteps) {
        if (runtimeEvents == null || source == null || source.getId() == null || orderedSteps.isEmpty()) {
            return List.of();
        }
        try {
            List<DispatchRuntimeEventDO> events = new ArrayList<>();
            runtimeEvents.streamForProgress(tenantId, workitemId, List.of(source.getId()), ctx -> {
                DispatchRuntimeEventDO row = ctx.getResultObject();
                if (row != null) events.add(row);
            });
            if (events.isEmpty()) return List.of();
            return DispatchStepTimings.build(source, events, orderedSteps, new Date());
        } catch (RuntimeException e) {
            log.debug("Quick decision step timing lookup skipped dispatchId={}", source.getId(), e);
            return List.of();
        }
    }

    private static String findStoppedStepName(List<StepTimingVO> timings) {
        if (timings == null || timings.isEmpty()) return null;
        for (StepTimingVO t : timings) {
            if (t != null && Set.of("failed", "paused", "cancelled", "interrupted", "active")
                    .contains(t.getStatus())) {
                return t.getName();
            }
        }
        return null;
    }

    private List<SdlcStepDO> loadOrderedSteps(long tenantId, long sdlcId) {
        if (steps == null) return List.of();
        List<SdlcStepDO> ordered = steps.listForExecution(tenantId, sdlcId);
        if (ordered == null || ordered.isEmpty()) {
            ordered = steps.listBySdlc(sdlcId);
        }
        if (ordered == null || ordered.isEmpty()) return List.of();
        return ordered.stream()
                .filter(st -> st != null && Objects.equals(tenantId, st.getTenantId()))
                .sorted(Comparator.comparingInt(st -> st.getStepOrder() == null ? 0 : st.getStepOrder()))
                .toList();
    }

    private JSONObject buildSdlcSummary(long tenantId, long sdlcId, List<SdlcStepDO> validSteps,
                                        DispatchDO source, List<StepTimingVO> timings) {
        JSONObject sdlcJson = new JSONObject(true);
        if (sdlcs != null) {
            SdlcDO sdlc = sdlcs.findById(sdlcId);
            if (sdlc != null && Objects.equals(tenantId, sdlc.getTenantId())) {
                sdlcJson.put("name", sdlc.getName());
                if (sdlc.getDescription() != null && !sdlc.getDescription().isBlank()) {
                    sdlcJson.put("description", clip(sdlc.getDescription(), 400));
                }
            }
        }
        if (validSteps.isEmpty()) return sdlcJson;

        Map<Long, String> statusByStepId = new HashMap<>();
        for (StepTimingVO t : timings) {
            if (t != null && t.getStepId() != null && t.getStatus() != null) {
                statusByStepId.put(t.getStepId(), t.getStatus());
            }
        }
        boolean completedRound = source != null && DispatchStatus.SUCCEEDED.equals(source.getStatus())
                && findStoppedStepName(timings) == null;

        List<JSONObject> stepList = new ArrayList<>();
        int usedInstructionChars = 0;
        for (SdlcStepDO st : validSteps) {
            String runStatus = statusByStepId.get(st.getId());
            if (runStatus == null && completedRound) {
                runStatus = "done";
            }
            boolean focusStep = runStatus != null && Set.of("failed", "paused", "cancelled", "interrupted", "active").contains(runStatus);
            JSONObject row = new JSONObject(true);
            row.put("order", st.getStepOrder());
            row.put("name", st.getName());
            if (st.getKind() != null) row.put("kind", st.getKind());
            if (runStatus != null) row.put("lastRunStatus", runStatus);
            List<String> checklist = parseChecklist(st.getChecklistJson());
            if (!checklist.isEmpty()) row.put("checklist", checklist);
            if (st.getInstructionMd() != null && !st.getInstructionMd().isBlank()
                    && usedInstructionChars < MAX_TOTAL_SDLC_INSTRUCTION_CHARS) {
                int budget = Math.min(
                        focusStep ? MAX_CURRENT_STEP_INSTRUCTION_CHARS : MAX_OTHER_STEP_INSTRUCTION_CHARS,
                        MAX_TOTAL_SDLC_INSTRUCTION_CHARS - usedInstructionChars);
                String excerpt = clipHeadTail(st.getInstructionMd(), budget);
                if (excerpt != null && !excerpt.isBlank()) {
                    row.put("instruction", excerpt);
                    usedInstructionChars += excerpt.length();
                }
            }
            stepList.add(row);
        }
        sdlcJson.put("steps", stepList);
        return sdlcJson;
    }

    private List<String> loadStepNames(long tenantId, long sdlcId) {
        if (steps == null) return List.of();
        List<SdlcStepDO> list = steps.listBySdlc(sdlcId);
        if (list == null) return List.of();
        return list.stream()
                .filter(st -> st != null && Objects.equals(tenantId, st.getTenantId()) && st.getName() != null)
                .sorted(Comparator.comparingInt(st -> st.getStepOrder() == null ? 0 : st.getStepOrder()))
                .map(SdlcStepDO::getName)
                .toList();
    }

    private SdlcStepDO resolveEntryStep(long tenantId, QuickDecisionService.Subject s) {
        if (steps == null) return null;
        Long stepId = s.item().getCurrentStepId();
        if (stepId == null && s.source() != null) stepId = s.source().getSdlcStepId();
        if (stepId != null) {
            SdlcStepDO step = steps.findById(stepId);
            if (step != null && Objects.equals(tenantId, step.getTenantId())) return step;
        }
        if (s.workerId() != null && flows != null) {
            Long sdlcId = flows.resolveSdlcId(tenantId, s.workerId());
            if (sdlcId != null) return flows.firstStep(tenantId, sdlcId);
        }
        return null;
    }

    private JSONObject describeAssignee(long tenantId, WorkitemDO w,
                                        Map<Long, AgentDO> agentCache,
                                        Map<Long, AgentVersionDO> versionCache,
                                        Map<Long, UserDO> userCache) {
        JSONObject assignee = new JSONObject(true);
        assignee.put("type", w.getAssigneeType());
        if ("AGENT".equals(w.getAssigneeType()) && w.getAssigneeRef() != null) {
            AgentDO a = loadAgent(tenantId, w.getAssigneeRef(), agentCache);
            if (a != null) {
                assignee.put("name", a.getName());
                AgentVersionDO v = loadVersion(tenantId, a.getOnlineVersionId(), versionCache);
                if (v != null) {
                    if (v.getRoleCode() != null) assignee.put("roleCode", v.getRoleCode());
                    if (v.getRoleName() != null) assignee.put("roleName", v.getRoleName());
                }
            }
        } else if ("HUMAN".equals(w.getAssigneeType()) && w.getAssigneeRef() != null) {
            assignee.put("name", resolveUserName(w.getAssigneeRef(), userCache));
        }
        return assignee;
    }

    private String resolveAuthorName(long tenantId, String authorType, Long authorRef,
                                     Map<Long, AgentDO> agentCache,
                                     Map<Long, AgentVersionDO> versionCache,
                                     Map<Long, UserDO> userCache) {
        if ("AGENT".equalsIgnoreCase(authorType) && authorRef != null) {
            AgentDO a = loadAgent(tenantId, authorRef, agentCache);
            if (a != null && a.getName() != null && !a.getName().isBlank()) {
                return a.getName();
            }
            return "数字员工";
        }
        if ("HUMAN".equalsIgnoreCase(authorType) && authorRef != null) {
            return resolveUserName(authorRef, userCache);
        }
        if ("EXTERNAL".equalsIgnoreCase(authorType)) return "外部协作者";
        if ("SYSTEM".equalsIgnoreCase(authorType)) return "系统";
        return authorType == null || authorType.isBlank() ? "未知" : authorType;
    }

    private String resolveUserName(Long userId, Map<Long, UserDO> userCache) {
        if (userId == null) return "成员";
        if (users == null) return "团队成员";
        UserDO u = userCache.computeIfAbsent(userId, id -> {
            UserDO found = users.findByIdIncludingDeleted(id);
            return found != null ? found : users.findById(id);
        });
        if (u == null) return "团队成员";
        if (u.getNickname() != null && !u.getNickname().isBlank()) return u.getNickname();
        if (u.getUsername() != null && !u.getUsername().isBlank()) return u.getUsername();
        return "团队成员";
    }

    private AgentDO loadAgent(long tenantId, Long agentId, Map<Long, AgentDO> cache) {
        if (agentId == null || agents == null) return null;
        AgentDO a = cache.computeIfAbsent(agentId, agents::findById);
        return a != null && Objects.equals(tenantId, a.getTenantId()) ? a : null;
    }

    private AgentVersionDO loadVersion(long tenantId, Long versionId, Map<Long, AgentVersionDO> cache) {
        if (versionId == null || agentVersions == null) return null;
        AgentVersionDO v = cache.computeIfAbsent(versionId, agentVersions::findById);
        return v != null && Objects.equals(tenantId, v.getTenantId()) ? v : null;
    }

    private boolean isOnlineWorker(long tenantId, AgentDO a) {
        return a != null && Objects.equals(tenantId, a.getTenantId())
                && !Integer.valueOf(1).equals(a.getIsDeleted())
                && "ONLINE".equals(a.getStatus())
                && a.getOnlineVersionId() != null
                && !PlatformAgentSeeder.PLATFORM_KIND.equals(a.getKind());
    }

    static boolean isDeliverableReport(ArtifactDO a) {
        if (a == null || a.getName() == null || a.getName().isBlank()) return false;
        if (a.getSize() != null && (a.getSize() <= 0 || a.getSize() > MAX_DELIVERABLE_BYTES)) return false;
        String path = normalizeArtifactName(a.getName());
        String lower = path.toLowerCase(Locale.ROOT);
        if (lower.startsWith("observability/") || lower.contains("/observability/")
                || lower.startsWith("artifacts/attempts/") || lower.startsWith("learning_delta/")
                || lower.startsWith("result/") || lower.endsWith("runtime-source-revision.json")) {
            return false;
        }
        if (lower.endsWith(".md") || lower.endsWith(".txt")) {
            return lower.contains("deliverables/") || lower.contains("handoff/")
                    || "REPORT".equalsIgnoreCase(a.getType()) || "CONCLUSION".equalsIgnoreCase(a.getType());
        }
        return false;
    }

    private static int deliverablePriority(String name) {
        String lower = normalizeArtifactName(name).toLowerCase(Locale.ROOT);
        if (lower.endsWith("handoff.md")) return 0;
        if (lower.endsWith("qa-report.md")) return 1;
        if (lower.endsWith("implementation-report.md")) return 2;
        if (lower.endsWith("triage-report.md")) return 3;
        if (lower.endsWith("closure-report.md")) return 4;
        return 5;
    }

    private static String normalizeArtifactName(String name) {
        String path = name == null ? "" : name.replace('\\', '/');
        while (path.startsWith("/")) path = path.substring(1);
        if (path.startsWith("artifacts/output/")) path = path.substring("artifacts/output/".length());
        else if (path.startsWith("output/")) path = path.substring("output/".length());
        return path;
    }

    private static List<String> parseChecklist(String checklistJson) {
        if (checklistJson == null || checklistJson.isBlank()) return List.of();
        try {
            List<String> out = new ArrayList<>();
            for (Object item : JSON.parseArray(checklistJson)) {
                if (item instanceof String s && !s.isBlank()) {
                    out.add(s.strip());
                } else if (item instanceof Map<?, ?> map) {
                    Object text = map.get("text");
                    if (text != null && !text.toString().isBlank()) out.add(text.toString().strip());
                }
            }
            return out;
        } catch (RuntimeException ignored) {
            return List.of();
        }
    }

    static boolean isRuntimeNarrationNoise(String text) {
        if (text == null || text.isBlank()) return false;
        String trimmed = text.strip();
        if (RUNTIME_NARRATION_PREFIX.matcher(trimmed).find()) return true;
        String lower = trimmed.toLowerCase(Locale.ROOT);
        int markers = 0;
        if (lower.contains("runtime contract")) markers++;
        if (lower.contains("input manifest")) markers++;
        if (lower.contains("repo-map")) markers++;
        if (lower.contains("task brief")) markers++;
        if (lower.contains("context files")) markers++;
        return markers >= 2;
    }

    static String cleanResultSummary(String text, int maxChars) {
        if (text == null || text.isBlank()) return null;
        String trimmed = text.strip();
        if (isRuntimeNarrationNoise(trimmed)) return null;
        return clipHeadTail(trimmed, maxChars);
    }

    static String clipHeadTail(String text, int maxChars) {
        if (text == null) return null;
        String trimmed = text.strip();
        if (trimmed.length() <= maxChars) return trimmed;
        if (maxChars <= 64) return trimmed.substring(0, maxChars);
        String marker = "\n...[已省略中间内容]...\n";
        int available = maxChars - marker.length();
        int head = (int) (available * 0.55);
        int tail = available - head;
        return trimmed.substring(0, head).stripTrailing() + marker
                + trimmed.substring(trimmed.length() - tail).stripLeading();
    }

    private static String clip(String s, int limit) {
        if (s == null) return null;
        String t = s.strip();
        return t.length() <= limit ? t : t.substring(0, limit);
    }

    private static String singleLine(String s) {
        if (s == null) return null;
        return s.replaceAll("(?m)^#{1,6}\\s+", "").replace("`", "").replaceAll("\\s+", " ").strip();
    }

    private static String formatTime(Date date) {
        return Instant.ofEpochMilli(date.getTime()).toString();
    }

    private static String formatDispatchStatus(String status) {
        return switch (status) {
            case "SUCCEEDED" -> "已完成";
            case "FAILED" -> "失败";
            case "TIMEOUT" -> "超时";
            case "PAUSED" -> "已暂停";
            case "CANCELED" -> "已取消";
            case "PENDING", "QUEUED" -> "排队中";
            default -> status;
        };
    }
}
