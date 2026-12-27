package com.aliyun.autowonder.workitem.decision;

import com.aliyun.autowonder.access.WorkspaceAccessLevel;
import com.aliyun.autowonder.access.WorkspaceDomain;
import com.aliyun.autowonder.agent.AgentDO;
import com.aliyun.autowonder.agent.AgentDao;
import com.aliyun.autowonder.approval.ApprovalAdmissionGuard;
import com.aliyun.autowonder.common.error.BizException;
import com.aliyun.autowonder.common.error.ErrorCode;
import com.aliyun.autowonder.common.i18n.SystemMessages;
import com.aliyun.autowonder.dispatch.*;
import com.aliyun.autowonder.guidance.GuidanceService;
import com.aliyun.autowonder.im.notification.WorkitemHumanAssignedEvent;
import com.aliyun.autowonder.integration.event.WorkitemCommentCreatedEvent;
import com.aliyun.autowonder.integration.event.WorkitemContentUpdatedEvent;
import com.aliyun.autowonder.integration.event.WorkitemStatusChangedEvent;
import com.aliyun.autowonder.json.JSONObject;
import com.aliyun.autowonder.sdlc.SdlcStepDao;
import com.aliyun.autowonder.statemachine.StatusNodeDO;
import com.aliyun.autowonder.statemachine.StatusNodeDao;
import com.aliyun.autowonder.workitem.*;
import com.aliyun.autowonder.workspace.WorkspaceService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.TransientDataAccessException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.event.TransactionalEventListener;

import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Set;

@Service
public class QuickDecisionService {
    private static final Logger log = LoggerFactory.getLogger(QuickDecisionService.class);
    static final String SUBJECT_KEY_VERSION = "v3";
    private static final int MAX_SUBJECT_KEY_LENGTH = 100;
    private static final int BACKGROUND_PREPARE_ATTEMPTS = 3;
    private static final long BACKGROUND_PREPARE_BACKOFF_MS = 25L;
    private static final String DECISION_PROMPT_HEADER = """
            【只读决策分析任务（由 Chief of Staff 独立客观评估，非正式交付执行）】
            你是工作空间的 Chief of Staff（平台首席数字员工），以独立、客观的第三方统筹视角审视本工单，不受上一个执行数字员工的局部惯性或自我辩护立场影响；严禁调用任何工具、读取本地文件或执行交付步骤。请仅将下方 JSON 中的工单状态（workitem）、历史评论（commentsNewestFirst）、执行历史（executionHistoryNewestFirst）、交付报告（deliverablesNewestFirst）与工作流进展/团队分工（workflow）作为唯一事实依据，使用工单主要语言（中文工单必须用中文）输出唯一一个合法 JSON 对象，不要输出多余说明：
            {"question":"...","nextOwner":"AUTO_AGENT|HUMAN_DECISION|HUMAN_ACTION","autoExecutable":false,"recommendedOptionIndex":0,"autoBlockReason":"...","options":[{"label":"...","actor":"AGENT|HUMAN","instruction":"...","tradeoff":"...","targetAgentId":null,"answer":null}]}

            一、核心执行语义（极其重要，严禁让数字员工空跑）
            - 打开弹窗阅读并点击选项的人，就是当前真人决策者本人。
            - 每个选项必须显式标注 actor（表示点击该选项后由谁执行）：
              * "AGENT"：点击后会**立即派发数字员工开工执行**。只用于数字员工现在即可落地执行的具体动作；严禁把"请临钧/辰羿去协调平台、联系管理员、清理他人资源、发评论问当前决策人、再次交接给当前真人"标成 AGENT 让数字员工空跑！
              * "HUMAN"：点击后**仅在工单留下一条人工处理记录，不唤醒任何数字员工**（仅 PROGRESS/HANDOFF 可用，targetAgentId 必须为 null）。当主卡点确实需要先由真人/管理员/产品方处理时，必须给 actor="HUMAN" 选项，明确区分真人待办与数字员工推进。
            - 解除暂停/等待人工确认场景：如果历史评论显示工单正在"暂停推送/暂停 ACC/等待用户恢复通知"，打开弹窗的真人点击按钮本身就是授权入口——必须把「确认解除暂停/限制并推进主路径」（actor="AGENT"）纳入核心候选选项（在取舍写清前提），再配保守或人工前置选项；严禁 3 个选项全都原地空等。
            - 尊重真实执行进度：严格依据 workflow.latestExecutionProgress 判断上次执行跑到了哪一步。若 allStepsCompleted=true，说明上次执行已跑完所有步骤并因卡点/交接结束，**严禁**写成"当前处于第 1 步核对任务与执行条件"。

            二、无人值守自动放行判定（区分“常规研发自愈”与“真正的高风险人类拍板”）
            - 注意区分「谁执行（options[].actor）」与「是否允许调度器在无人值守下自动放行（nextOwner / autoExecutable）」：
              * 常规研发迭代与自愈动作应积极判为 AUTO_AGENT，避免把本该由数字员工直接修复推进的工程问题堆给人类；
              * 真正触及高风险红线（合并主干、生产发版、豁免门禁、未授权费用、业务需求变更、外部人工操作）的必须严格拦截为 HUMAN_DECISION 或 HUMAN_ACTION。
            - nextOwner 必须三选一：
              * "AUTO_AGENT"：当上策 actor="AGENT" 且属于以下既定研发/交付闭环内动作、不触碰下方高风险红线时，应直接判为 AUTO_AGENT 且 autoExecutable=true（recommendedOptionIndex 指向对应 actor="AGENT" 选项，通常为 0；autoBlockReason 为 null）：
                1. 同步/合并最新主干（master/main）基线以解决编译、检查器契约或依赖漂移，并在当前开发/CR 分支推送新 commit 形成新 head；
                2. 修复独立评审、CI、单测、规范检查（build/check/lint）发现的源码、配置或测试缺陷，并重跑受影响的 CI 或既定只读/安全验证；
                3. 前置条件与证据已满足，按流程交由下游数字员工（如 CI/ACC 已通过交 QA 独立验收、QA 给出明确缺陷退回 RD 修复）；
                4. 回读远端 CI/流水线/任务终态以确认结果是否收敛。
                ⚠️ 重要：即使前序交接评论里数字员工保守地写了“请 XX 确认是否允许同步主干/修复新缺陷/推送新 head/重跑受影响 CI”，或因上一轮局部只读排查指令导致当前老 head 无法通过 CI，只要修复动作仍在既有开发分支与既定交付目标内、不涉及正式合入主干/发版/豁免门禁/新增未授权云费用，**不要**推给人类拍板，应直接判 AUTO_AGENT 并自动放行！
              * "HUMAN_DECISION"：仅当真正触及以下高风险或业务决策红线时判 HUMAN_DECISION 且 autoExecutable=false：
                1. 正式合入主干（merge PR/MR）、生产发版/上线或确认线上已发布回执；
                2. 人工审批节点（APPROVAL）；
                3. 豁免或跳过质量门禁、裁剪验收范围、降低完成标准；
                4. 更改产品/业务需求口径，或存在方向相反、后果不可逆的多方案业务权衡；
                5. 触发未获授权的真实付费下单或新建收费云资源；
                6. 解除用户本人明确下达的业务级暂停指令，或要求真人提供未知业务事实/表单输入（含 INPUT）。
              * "HUMAN_ACTION"：主阻塞明确在平台外且必须真人在外部系统先完成操作（清理或扩容云账号配额、联系上游产品接口人或外部平台维护者解阻、在外部控制台手动修改生产配置/白名单/合入代码、补齐缺失账号凭证等），一律判 HUMAN_ACTION 且 autoExecutable=false。
            - autoExecutable：布尔值，唯一机器放行开关。仅当 nextOwner="AUTO_AGENT"、非 APPROVAL、且 options[recommendedOptionIndex].actor=="AGENT" 时为 true，其余一律 false。
            - recommendedOptionIndex：推荐选项的 0-based 下标（通常为 0；APPROVAL 无选项时为 null）。
            - autoBlockReason（<=160 字，严禁含内部数字 ID）：autoExecutable=false 时必填 1 句清晰人话说明为何不能自动推进、在等人类做什么；autoExecutable=true 时填 null。

            三、面向人类的清晰简洁规范（严禁大段密文与内部数字 ID）
            - 严禁在 question、autoBlockReason、label、tradeoff 中出现内部主键 ID（禁止写步骤号如 10180、员工号 10031/10032、用户号 10002、评论号、派发号、36位 RequestId）；只保留业务标识（如 CR 编号、短 SHA、Terraform RD/QA、人名、用例数量）。
            - question（100~260 字，硬上限 400 字），必须用 \\n 分为 3 行短句：
              进展：<1句话交代已完成的关键结果>
              卡点：<1句话交代当前唯一阻塞或冲突>
              决策：<1句话说清此刻需要你拍板的核心选择>
            - options（按推荐顺序排列：上策/中策/下策；PROGRESS 给 2-3 个真正不同的方案，HANDOFF/INPUT 给 1-3 个，APPROVAL 返回空数组并在 question 说明批准/驳回影响）：
              * 严禁空泛套话（如"从上次进度继续""先做最小验证""先补齐缺失条件"）。
              * label（12~28 字，硬上限 50 字）：动词开头，一眼看出方案差异，不堆括号明细。
              * tradeoff（60~140 字，硬上限 240 字），必须用 \\n 分为 2 行：
                依据：<1句最关键事实依据>
                取舍：<1句收益、代价或前置条件>
              * targetAgentId：仅当 actor="AGENT" 且按分工需交给 workflow.digitalTeammates 中指定在线数字员工（含切换给其他角色）时填其数字 agentId；继续由上一位执行角色（workflow.currentWorker）执行或 actor="HUMAN" 时填 null。切勿填 Chief of Staff 自身 ID。
              * instruction（<=2400 字，折叠区展示）：
                - actor="AGENT" 时写清直接发给数字员工的完整可执行指令（包含具体 CR/head/文件/用例/门禁与完成标准；引用步骤名称，不写内部步骤数字 ID）；保留已有排队任务与必经审批。
                - actor="HUMAN" 时写清将记入工单的人工处理安排（由谁处理哪项外部阻塞、解除后再由哪个角色恢复），不向数字员工发任务。
              * INPUT 必须为每个选项提供严格符合 schema 的 answer（actor 固定为 AGENT）；存在 humanQuestion 时须正面回答。""";

    private final DecisionSuggestions drafts;
    private final WorkitemDao items;
    private final WorkitemService workitems;
    private final WorkitemCommentDao comments;
    private final WorkitemEventDao events;
    private final StatusNodeDao nodes;
    private final DispatchDao dispatches;
    private final DispatchService dispatchService;
    private final DispatchRequestService requests;
    private final DispatchRecoveryService recovery;
    private final ExecutionAvailabilityService availability;
    private final AgentDao agents;
    private final SdlcStepDao steps;
    private final AgentSdlcResolver flows;
    private final WorkspaceService workspaces;
    private final GuidanceService guidance;
    private final DecisionContextAssembler contextAssembler;
    private final ApprovalAdmissionGuard executionApprovalGuard;

    @Autowired
    public QuickDecisionService(DecisionSuggestions drafts, WorkitemDao items, WorkitemService workitems,
                                WorkitemCommentDao comments, WorkitemEventDao events, StatusNodeDao nodes,
                                DispatchDao dispatches, DispatchService dispatchService,
                                DispatchRequestService requests, DispatchRecoveryService recovery,
                                ExecutionAvailabilityService availability, AgentDao agents, SdlcStepDao steps,
                                AgentSdlcResolver flows, WorkspaceService workspaces, GuidanceService guidance,
                                DecisionContextAssembler contextAssembler, ApprovalAdmissionGuard executionApprovalGuard) {
        this.drafts = drafts;
        this.items = items;
        this.workitems = workitems;
        this.comments = comments;
        this.events = events;
        this.nodes = nodes;
        this.dispatches = dispatches;
        this.dispatchService = dispatchService;
        this.requests = requests;
        this.recovery = recovery;
        this.availability = availability;
        this.agents = agents;
        this.steps = steps;
        this.flows = flows;
        this.workspaces = workspaces;
        this.guidance = guidance;
        this.contextAssembler = contextAssembler;
        this.executionApprovalGuard = executionApprovalGuard;
    }

    /** Compatibility constructor for focused unit tests. */
    public QuickDecisionService(DecisionSuggestions drafts, WorkitemDao items, WorkitemService workitems,
                                WorkitemCommentDao comments, WorkitemEventDao events, StatusNodeDao nodes,
                                DispatchDao dispatches, DispatchService dispatchService,
                                DispatchRequestService requests, DispatchRecoveryService recovery,
                                ExecutionAvailabilityService availability, AgentDao agents, SdlcStepDao steps,
                                AgentSdlcResolver flows, WorkspaceService workspaces, GuidanceService guidance,
                                ApprovalAdmissionGuard executionApprovalGuard) {
        this(drafts, items, workitems, comments, events, nodes, dispatches, dispatchService, requests, recovery,
                availability, agents, steps, flows, workspaces, guidance,
                new DecisionContextAssembler(comments, nodes, steps, agents, flows), executionApprovalGuard);
    }

    record Subject(WorkitemDO item, StatusNodeDO statusNode, List<DispatchDO> history,
                   DispatchRequestService.Request request, DispatchDO source, String key, String kind,
                   boolean existingExecution) {
        boolean progress() { return "PROGRESS".equals(kind); }
        Long workerId() {
            if (progress() && "AGENT".equals(item.getAssigneeType()) && item.getAssigneeRef() != null) return item.getAssigneeRef();
            return source == null ? null : source.getAgentId();
        }
    }

    public record Command(long id, int revision, String action, Integer option, String text,
                          JSONObject answer, Long agentId) {}
    public record Worker(long id, String name) {}
    public record ResolvedResult(long decisionId, int revision, long targetAgentId, String targetAgentName,
                                 String optionLabel) {}
    public record Card(long id, int revision, String state, String kind, String question,
                       List<DecisionSuggestions.Option> options, boolean canAct, Worker receiver,
                       JSONObject schema, JSONObject approvalContext,
                       String nextOwner, boolean autoExecutable, Integer recommendedOptionIndex,
                       String autoBlockReason) {
        public Card(long id, int revision, String state, String kind, String question,
                    List<DecisionSuggestions.Option> options, boolean canAct, Worker receiver,
                    JSONObject schema, JSONObject approvalContext) {
            this(id, revision, state, kind, question, options, canAct, receiver, schema, approvalContext,
                    null, false, null, null);
        }
    }

    private Subject subject(long tenant, long itemId, boolean applying) {
        if (applying) {
            var control = new DispatchDO();
            control.setTenantId(tenant);
            control.setWorkitemId(itemId);
            recovery.lockWorkitemControl(control);
        }
        WorkitemDO w = items.findByIdForUpdate(itemId, tenant);
        if (w == null || Integer.valueOf(1).equals(w.getIsDeleted())) throw new BizException(ErrorCode.WORKITEM_NOT_FOUND);
        var node = nodes.findById(w.getStatusNodeId());
        if (node == null || !WorkitemClassificationEvaluator.isInFlightCategory(node.getCategory())) return null;
        var history = applying ? dispatches.listByWorkitemForUpdate(tenant, itemId) : dispatches.listByWorkitem(tenant, itemId);
        var pending = requests.list(tenant, itemId).stream()
                .filter(r -> "PENDING".equals(r.status()) && (r.expiresAt() == null || r.expiresAt().getTime() > System.currentTimeMillis()))
                .filter(r -> history.stream().anyMatch(d -> d.getId() == r.dispatchId()
                        && Set.of("ACKED", "RUNNING").contains(d.getStatus())))
                .findFirst().orElse(null);
        String category = WorkitemClassificationEvaluator.classify(node.getCategory(), w.getAssigneeType(),
                w.getAssigneeRef(), history, pending != null);
        boolean progress = WorkitemClassificationEvaluator.canOfferProgress(category, history);
        if (!progress && !"PENDING_DECISION".equals(category)) return null;
        DispatchDO source = pending == null
                ? history.stream().filter(d -> !DispatchService.isInteractionDispatchValue(d))
                    .max(Comparator.comparingLong(DispatchDO::getId)).orElse(null)
                : history.stream().filter(d -> d.getId() == pending.dispatchId()).findFirst().orElseThrow();
        Long latestCommentId = contextAssembler.latestCommentId(tenant, itemId);
        String commentTag = latestCommentId == null ? "" : "-c" + latestCommentId;
        if (progress) {
            var latest = history.stream().max(Comparator.comparingLong(DispatchDO::getId)).orElse(null);
            boolean existing = history.stream().anyMatch(d -> !DispatchService.isInteractionDispatchValue(d)
                    && !DispatchStatus.isTerminal(d.getStatus())
                    && !isSupersededPaused(d, source)
                    && !(d == source && DispatchStatus.PAUSED.equals(d.getStatus())));
            String key = boundedKey(SUBJECT_KEY_VERSION + "-p-" + w.getVersion() + "-"
                    + (latest == null ? "new" : latest.getId() + "-" + latest.getStatus())
                    + "-" + (source == null ? "none" : source.getId() + "-" + source.getStatus())
                    + (existing ? "-q" : "-i") + commentTag);
            return new Subject(w, node, history, null, source, key, "PROGRESS", existing);
        }
        if (source == null) return null;
        String anchor = pending == null
                ? boundedKey(SUBJECT_KEY_VERSION + "-handoff-" + w.getVersion() + "-" + source.getId() + commentTag)
                : SUBJECT_KEY_VERSION + "-request-" + pending.id();
        return new Subject(w, node, history, pending, source, anchor, pending == null ? "HANDOFF" : pending.kind(), false);
    }

    private static String boundedKey(String key) {
        return key.length() <= MAX_SUBJECT_KEY_LENGTH ? key : key.substring(0, MAX_SUBJECT_KEY_LENGTH);
    }

    private boolean authorized(Subject s, long user) {
        long tenant = s.item().getTenantId();
        var level = workspaces.activeAccessLevel(tenant, user);
        var restricted = workspaces.activeReadOnlyDomains(tenant, user);
        if (!level.allows(WorkspaceAccessLevel.READ_WRITE) || restricted.contains(WorkspaceDomain.DISPATCH)) return false;
        if (s.request() != null) return requests.canReply(tenant, s.request(), user);
        if (restricted.contains(WorkspaceDomain.WORKITEM)) return false;
        if (s.progress()) return true; // Same workspace write domains as manual dispatch and assignment.
        return level == WorkspaceAccessLevel.ADMIN || ("HUMAN".equals(s.item().getAssigneeType())
                && Objects.equals(user, s.item().getAssigneeRef())) || ("EXTERNAL".equals(s.item().getAssigneeType())
                && (Objects.equals(user, s.item().getCreatorId()) || Objects.equals(user, s.item().getAssignOperatorId())));
    }

    private String prompt(Subject s, DecisionSuggestions.Draft previous, String followup) {
        JSONObject context = contextAssembler.buildContext(s, s.statusNode(), s.history(),
                previous, followup, progressOptions(s));
        return DECISION_PROMPT_HEADER + "\n" + context.toJSONString();
    }

    private DecisionSuggestions.Draft ensure(Subject s) {
        long tenant = s.item().getTenantId();
        var row = drafts.find(tenant, s.item().getId(), s.key(), true);
        if (row != null) return row;
        AgentDO chief = agents.findPlatformAgent(tenant);
        Long advisorAgentId = chief == null ? null : chief.getId();
        return drafts.prepare(tenant, s.item().getId(), s.key(),
                advisorAgentId, prompt(s, null, null));
    }

    @TransactionalEventListener
    @Transactional(propagation=Propagation.REQUIRES_NEW)
    public void onRequest(DispatchRequestService.HumanRequestCreated event) { prepare(event.workspaceId(), event.workitemId()); }

    @TransactionalEventListener
    @Transactional(propagation=Propagation.REQUIRES_NEW)
    public void onHandoff(WorkitemHumanAssignedEvent event) { prepare(event.tenantId(), event.workitemId()); }

    @TransactionalEventListener
    @Transactional(propagation=Propagation.REQUIRES_NEW)
    public void onComment(WorkitemCommentCreatedEvent event) { prepare(event.tenantId(), event.workitemId()); }

    @TransactionalEventListener
    @Transactional(propagation=Propagation.REQUIRES_NEW)
    public void onStatusChanged(WorkitemStatusChangedEvent event) { prepare(event.tenantId(), event.workitemId()); }

    @TransactionalEventListener
    @Transactional(propagation=Propagation.REQUIRES_NEW)
    public void onContentUpdated(WorkitemContentUpdatedEvent event) { prepare(event.tenantId(), event.workitemId()); }

    @TransactionalEventListener(fallbackExecution = true)
    @Transactional(propagation=Propagation.REQUIRES_NEW)
    public void onDecisionRefresh(WorkitemDecisionRefreshEvent event) { prepare(event.tenantId(), event.workitemId()); }

    private void prepare(long tenant, long item) {
        try {
            Subject s = subject(tenant, item, false);
            if (s == null || recovery.closed(tenant, item)) return;
            // Skip PROGRESS while a formal dispatch is already queued/starting; pre-generate
            // both PENDING_DECISION and genuinely idle PROGRESS workitems automatically.
            if (s.progress() && s.existingExecution()) return;
            prepareWithRetry(tenant, item, s);
        } catch (RuntimeException failure) {
            log.info("Quick decision background prepare skipped tenant={} workitem={} reason={}",
                    tenant, item, failure.getClass().getSimpleName());
        }
    }

    private void prepareWithRetry(long tenant, long item, Subject s) {
        for (int attempt = 1; ; attempt++) {
            try {
                ensure(s);
                return;
            } catch (TransientDataAccessException transientFailure) {
                if (attempt >= BACKGROUND_PREPARE_ATTEMPTS) {
                    log.info("Quick decision background prepare deferred after transient contention tenant={} workitem={} reason={}",
                            tenant, item, transientFailure.getClass().getSimpleName());
                    return;
                }
                log.debug("Quick decision background prepare retry tenant={} workitem={} attempt={} reason={}",
                        tenant, item, attempt, transientFailure.getClass().getSimpleName());
                try {
                    Thread.sleep(BACKGROUND_PREPARE_BACKOFF_MS * attempt);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    return;
                }
            }
        }
    }

    @Transactional
    public Card card(long tenant, long item, long user, boolean progress) {
        return card(tenant, item, user, Boolean.valueOf(progress), false);
    }

    /**
     * Load or prepare a quick-decision / quick-advance card.
     * When {@code progress} is {@code null}, automatically returns whichever applies to the workitem
     * (pending decision {@code HANDOFF}/{@code INPUT}/{@code APPROVAL} or eligible {@code PROGRESS}).
     */
    @Transactional
    public Card card(long tenant, long item, long user, Boolean progress, boolean peek) {
        Subject s = subject(tenant, item, false);
        if (s == null || (progress != null && s.progress() != progress) || recovery.closed(tenant, item)) return null;
        boolean canAct = authorized(s, user);
        var d = (canAct && !peek) ? ensure(s) : drafts.find(tenant, item, s.key(), false);
        Worker receiver = resolveOnlineWorker(tenant, s.workerId());
        if (peek && d == null) {
            return new Card(0, 0, "IDLE", s.kind(), null, List.of(), canAct, receiver,
                    s.request() == null ? null : s.request().body().getJSONObject("schema"),
                    s.request() == null ? null : s.request().body().getJSONObject("context"));
        }
        String state = d == null ? "UNAVAILABLE" : d.state();
        String question = d != null && d.question() != null
                ? d.question()
                : contextAssembler.buildFallbackSummary(s, s.statusNode());
        String reason = switch (state) {
            case "WAIT_CAPACITY", "NO_CAPACITY", "PROTOCOL", "START_FAILED", "AGENT_FAILED", "STORAGE_FAILED", "INVALID_REPLY" ->
                    SystemMessages.render("workitem.quick_decision." + state.toLowerCase(java.util.Locale.ROOT), null, state);
            default -> null;
        };
        if (reason != null) {
            question = question == null || question.isBlank() ? reason : reason + "\n" + question;
            state = "WAIT_CAPACITY".equals(state) ? "QUEUED" : "UNAVAILABLE";
        }
        var options = d == null ? List.<DecisionSuggestions.Option>of() : resolveOptionTargets(tenant, d.options());
        if (s.progress() && !"READY".equals(state) && !"APPLIED".equals(state)) options = progressOptions(s);
        String nextOwner = null;
        boolean autoExecutable = false;
        Integer recommendedOptionIndex = null;
        String autoBlockReason = null;
        if ("READY".equals(state) && d != null
                && (d.nextOwner() != null || d.autoExecutable() || "APPROVAL".equals(s.kind()))) {
            var policy = DecisionSuggestions.normalizeAutoDispatch(s.kind(), options,
                    d.nextOwner(), d.autoExecutable(), d.recommendedOptionIndex(), d.autoBlockReason());
            nextOwner = policy.nextOwner();
            autoExecutable = policy.autoExecutable();
            recommendedOptionIndex = policy.recommendedOptionIndex();
            autoBlockReason = policy.autoBlockReason();
            if (!canAct && autoExecutable) {
                autoExecutable = false;
                autoBlockReason = "当前账号无权执行该工单决策。";
            }
        }
        return new Card(d == null ? 0 : d.id(), d == null ? 0 : d.revision(), state, s.kind(), question,
                options, canAct, receiver,
                s.request() == null ? null : s.request().body().getJSONObject("schema"),
                s.request() == null ? null : s.request().body().getJSONObject("context"),
                nextOwner, autoExecutable, recommendedOptionIndex, autoBlockReason);
    }

    /**
     * High-throughput read-only batch peek for workspace-level views (e.g. Slot Autopilot).
     *
     * <p>Replaces per-workitem {@code @Transactional} {@link #card} loops (which incur O(N) row locks
     * and thousands of round trips on large workspaces) with 4 constant-count batch SQL queries.
     */
    public java.util.Map<Long, Card> peekCards(
            long tenant,
            long user,
            List<WorkitemDO> workitemsList,
            java.util.Map<Long, StatusNodeDO> nodesById,
            java.util.Map<Long, List<DispatchDO>> dispatchesByWorkitem,
            java.util.Map<Long, AgentDO> agentsById
    ) {
        if (workitemsList == null || workitemsList.isEmpty()) return java.util.Map.of();
        List<Long> ids = workitemsList.stream().map(WorkitemDO::getId).filter(Objects::nonNull).toList();
        if (ids.isEmpty()) return java.util.Map.of();

        var accessLevel = workspaces.activeAccessLevel(tenant, user);
        var restricted = workspaces.activeReadOnlyDomains(tenant, user);
        boolean baseCanWrite = accessLevel != null && accessLevel.allows(WorkspaceAccessLevel.READ_WRITE)
                && !restricted.contains(WorkspaceDomain.DISPATCH);

        Set<Long> closedIds = drafts.closedWorkitemIds(tenant, ids);
        var latestComments = drafts.latestCommentIds(tenant, ids);
        var pendingByWorkitem = drafts.pendingRequestsByWorkitem(tenant, ids);
        var draftMap = drafts.findByWorkitemIds(tenant, ids);

        long now = System.currentTimeMillis();
        java.util.Map<Long, Card> cards = new java.util.HashMap<>(ids.size());

        for (WorkitemDO w : workitemsList) {
            if (w == null || w.getId() == null || Integer.valueOf(1).equals(w.getIsDeleted())) continue;
            if (closedIds.contains(w.getId())) continue;
            StatusNodeDO node = w.getStatusNodeId() == null ? null : nodesById.get(w.getStatusNodeId());
            if (node == null || !WorkitemClassificationEvaluator.isInFlightCategory(node.getCategory())) continue;

            List<DispatchDO> history = dispatchesByWorkitem.getOrDefault(w.getId(), List.of());
            DispatchRequestService.Request pending = pendingByWorkitem.getOrDefault(w.getId(), List.of()).stream()
                    .filter(r -> "PENDING".equals(r.status()) && (r.expiresAt() == null || r.expiresAt().getTime() > now))
                    .filter(r -> history.stream().anyMatch(d -> d.getId() == r.dispatchId()
                            && Set.of("ACKED", "RUNNING").contains(d.getStatus())))
                    .findFirst().orElse(null);

            String category = WorkitemClassificationEvaluator.classify(node.getCategory(), w.getAssigneeType(),
                    w.getAssigneeRef(), history, pending != null);
            boolean progress = WorkitemClassificationEvaluator.canOfferProgress(category, history);
            if (!progress && !"PENDING_DECISION".equals(category)) continue;

            DispatchDO source = pending == null
                    ? history.stream().filter(d -> !DispatchService.isInteractionDispatchValue(d))
                        .max(Comparator.comparingLong(DispatchDO::getId)).orElse(null)
                    : history.stream().filter(d -> d.getId() == pending.dispatchId()).findFirst().orElse(null);
            if (!progress && source == null) continue;

            Long latestCommentId = latestComments.get(w.getId());
            String commentTag = latestCommentId == null ? "" : "-c" + latestCommentId;
            String key;
            String kind;
            boolean existing = false;
            if (progress) {
                var latest = history.stream().max(Comparator.comparingLong(DispatchDO::getId)).orElse(null);
                existing = history.stream().anyMatch(d -> !DispatchService.isInteractionDispatchValue(d)
                        && !DispatchStatus.isTerminal(d.getStatus())
                        && !isSupersededPaused(d, source)
                        && !(d == source && DispatchStatus.PAUSED.equals(d.getStatus())));
                key = boundedKey(SUBJECT_KEY_VERSION + "-p-" + w.getVersion() + "-"
                        + (latest == null ? "new" : latest.getId() + "-" + latest.getStatus())
                        + "-" + (source == null ? "none" : source.getId() + "-" + source.getStatus())
                        + (existing ? "-q" : "-i") + commentTag);
                kind = "PROGRESS";
            } else {
                key = pending == null
                        ? boundedKey(SUBJECT_KEY_VERSION + "-handoff-" + w.getVersion() + "-" + source.getId() + commentTag)
                        : SUBJECT_KEY_VERSION + "-request-" + pending.id();
                kind = pending == null ? "HANDOFF" : pending.kind();
            }

            Subject s = new Subject(w, node, history, pending, source, key, kind, existing);
            boolean canAct = baseCanWrite && authorizedFast(s, user, accessLevel, restricted);
            DecisionSuggestions.Draft d = draftMap.get(w.getId() + ":" + key);
            Worker receiver = resolveOnlineWorkerFromMap(tenant, s.workerId(), agentsById);
            JSONObject schema = pending == null || pending.body() == null ? null : pending.body().getJSONObject("schema");
            JSONObject approvalCtx = pending == null || pending.body() == null ? null : pending.body().getJSONObject("context");

            if (d == null) {
                cards.put(w.getId(), new Card(0, 0, "IDLE", kind, null, List.of(), canAct, receiver, schema, approvalCtx));
                continue;
            }

            String state = d.state();
            String question = d.question();
            String reason = switch (state) {
                case "WAIT_CAPACITY", "NO_CAPACITY", "PROTOCOL", "START_FAILED", "AGENT_FAILED", "STORAGE_FAILED", "INVALID_REPLY" ->
                        SystemMessages.render("workitem.quick_decision." + state.toLowerCase(java.util.Locale.ROOT), null, state);
                default -> null;
            };
            if (reason != null) {
                question = question == null || question.isBlank() ? reason : reason + "\n" + question;
                state = "WAIT_CAPACITY".equals(state) ? "QUEUED" : "UNAVAILABLE";
            }

            var options = resolveOptionTargetsFromMap(tenant, d.options(), agentsById);
            if (progress && !"READY".equals(state) && !"APPLIED".equals(state)) {
                options = progressOptions(s);
            }

            String nextOwner = null;
            boolean autoExecutable = false;
            Integer recommendedOptionIndex = null;
            String autoBlockReason = null;
            if ("READY".equals(state)
                    && (d.nextOwner() != null || d.autoExecutable() || "APPROVAL".equals(kind))) {
                var policy = DecisionSuggestions.normalizeAutoDispatch(kind, options,
                        d.nextOwner(), d.autoExecutable(), d.recommendedOptionIndex(), d.autoBlockReason());
                nextOwner = policy.nextOwner();
                autoExecutable = policy.autoExecutable();
                recommendedOptionIndex = policy.recommendedOptionIndex();
                autoBlockReason = policy.autoBlockReason();
                if (!canAct && autoExecutable) {
                    autoExecutable = false;
                    autoBlockReason = "当前账号无权执行该工单决策。";
                }
            }
            cards.put(w.getId(), new Card(d.id(), d.revision(), state, kind, question,
                    options, canAct, receiver, schema, approvalCtx,
                    nextOwner, autoExecutable, recommendedOptionIndex, autoBlockReason));
        }
        return cards;
    }

    private boolean authorizedFast(Subject s, long user, WorkspaceAccessLevel level, Set<WorkspaceDomain> restricted) {
        if (s.request() != null) return requests.canReply(s.item().getTenantId(), s.request(), user);
        if (restricted.contains(WorkspaceDomain.WORKITEM)) return false;
        if (s.progress()) return true;
        return level == WorkspaceAccessLevel.ADMIN
                || ("HUMAN".equals(s.item().getAssigneeType()) && Objects.equals(user, s.item().getAssigneeRef()))
                || ("EXTERNAL".equals(s.item().getAssigneeType())
                && (Objects.equals(user, s.item().getCreatorId()) || Objects.equals(user, s.item().getAssignOperatorId())));
    }

    private Worker resolveOnlineWorkerFromMap(long tenant, Long agentId, java.util.Map<Long, AgentDO> agentsById) {
        if (agentId == null) return null;
        AgentDO agent = agentsById.get(agentId);
        return agent != null && Objects.equals(tenant, agent.getTenantId())
                && !Integer.valueOf(1).equals(agent.getIsDeleted())
                && "ONLINE".equals(agent.getStatus()) && agent.getOnlineVersionId() != null
                ? new Worker(agent.getId(), agent.getName()) : null;
    }

    private List<DecisionSuggestions.Option> resolveOptionTargetsFromMap(
            long tenant, List<DecisionSuggestions.Option> raw, java.util.Map<Long, AgentDO> agentsById) {
        if (raw == null || raw.isEmpty()) return List.of();
        return raw.stream().map(option -> {
            if (option.isHumanAction()) {
                return new DecisionSuggestions.Option(option.label(), option.instruction(), option.tradeoff(),
                        option.answer(), null, null, "HUMAN");
            }
            String actor = "AGENT";
            if (option.targetAgentId() == null) {
                return new DecisionSuggestions.Option(option.label(), option.instruction(), option.tradeoff(),
                        option.answer(), null, null, actor);
            }
            Worker target = resolveOnlineWorkerFromMap(tenant, option.targetAgentId(), agentsById);
            if (target == null) {
                return new DecisionSuggestions.Option(option.label(), option.instruction(), option.tradeoff(),
                        option.answer(), null, null, actor);
            }
            return new DecisionSuggestions.Option(option.label(), option.instruction(), option.tradeoff(),
                    option.answer(), target.id(), target.name(), actor);
        }).toList();
    }

    private Worker resolveOnlineWorker(long tenant, Long agentId) {
        if (agentId == null) return null;
        AgentDO agent = agents.findById(agentId);
        return agent != null && Objects.equals(tenant, agent.getTenantId())
                && !Integer.valueOf(1).equals(agent.getIsDeleted())
                && "ONLINE".equals(agent.getStatus()) && agent.getOnlineVersionId() != null
                ? new Worker(agent.getId(), agent.getName()) : null;
    }

    private List<DecisionSuggestions.Option> resolveOptionTargets(long tenant, List<DecisionSuggestions.Option> raw) {
        if (raw == null || raw.isEmpty()) return List.of();
        return raw.stream().map(option -> {
            if (option.isHumanAction()) {
                return new DecisionSuggestions.Option(option.label(), option.instruction(), option.tradeoff(),
                        option.answer(), null, null, "HUMAN");
            }
            String actor = "AGENT";
            if (option.targetAgentId() == null) {
                return new DecisionSuggestions.Option(option.label(), option.instruction(), option.tradeoff(),
                        option.answer(), null, null, actor);
            }
            Worker target = resolveOnlineWorker(tenant, option.targetAgentId());
            if (target == null) {
                return new DecisionSuggestions.Option(option.label(), option.instruction(), option.tradeoff(),
                        option.answer(), null, null, actor);
            }
            return new DecisionSuggestions.Option(option.label(), option.instruction(), option.tradeoff(),
                    option.answer(), target.id(), target.name(), actor);
        }).toList();
    }

    @Transactional
    public void act(long tenant, long item, long user, Command cmd) {
        Subject s = subject(tenant, item, true);
        if (s == null || recovery.closed(tenant, item)) throw stale();
        if (!authorized(s, user)) throw new BizException(ErrorCode.NO_PERMISSION);
        var d = drafts.find(tenant, item, s.key(), true);
        if (cmd == null || d == null || d.id()!=cmd.id() || d.revision()!=cmd.revision() || "APPLIED".equals(d.state())) throw stale();
        if ("clarify".equals(cmd.action())) {
            if (cmd.text()!=null && cmd.text().length()>2000) throw DecisionSuggestions.invalid();
            drafts.revise(d, prompt(s, d, cmd.text()));
            return;
        }
        String instruction = cmd.text();
        JSONObject answer = cmd.answer();
        Long recommendedAgentId = null;
        boolean humanOnlyAction = false;
        boolean standard = "standard".equals(cmd.action()) && s.progress();
        if (standard) {
            if (cmd.option() == null || cmd.option() < 0 || cmd.option() >= 3) throw DecisionSuggestions.invalid();
            instruction = progressOptions(s).get(cmd.option()).instruction();
        } else if ("option".equals(cmd.action())) {
            if (!"READY".equals(d.state()) || cmd.option()==null || cmd.option()<0 || cmd.option()>=d.options().size()) throw stale();
            var option = d.options().get(cmd.option());
            instruction = option.instruction();
            answer = option.answer();
            humanOnlyAction = option.isHumanAction() && ("PROGRESS".equals(s.kind()) || "HANDOFF".equals(s.kind()));
            recommendedAgentId = humanOnlyAction ? null : option.targetAgentId();
        }
        Long chosenAgentId = cmd.agentId() != null ? cmd.agentId() : recommendedAgentId;
        Long guidanceTarget = null;
        if ("APPROVAL".equals(s.kind())) {
            if (!Set.of("approve","reject").contains(Objects.toString(cmd.action(), ""))) throw DecisionSuggestions.invalid();
            if (instruction != null && instruction.length()>4000) throw DecisionSuggestions.invalid();
            answer = new JSONObject().fluentPut("note", Objects.toString(instruction,""));
            requests.reply(tenant,item,s.request().id(),user,new DispatchRequestService.Reply(cmd.action(),answer));
        } else {
            if (!standard && !Set.of("option","custom").contains(Objects.toString(cmd.action(),""))) throw DecisionSuggestions.invalid();
            if ("INPUT".equals(s.kind())) {
                JSONObject schema = s.request().body().getJSONObject("schema");
                if (answer == null && DecisionSuggestions.text(instruction,4000)) {
                    var fields = schema.getJSONObject("properties");
                    if (fields.size()==1) answer = new JSONObject().fluentPut(fields.keySet().iterator().next(),instruction);
                }
                if (answer == null) throw DecisionSuggestions.invalid();
                requests.reply(tenant,item,s.request().id(),user,new DispatchRequestService.Reply("accept",answer));
                if (instruction == null) instruction = answer.toJSONString();
            } else if (humanOnlyAction) {
                // Human-action option: record the human plan on the workitem without waking any digital worker.
                if (!DecisionSuggestions.text(instruction, 4000)) throw DecisionSuggestions.invalid();
            } else {
                if (!DecisionSuggestions.text(instruction,4000)) throw DecisionSuggestions.invalid();
                Long target = chosenAgentId != null ? chosenAgentId : s.workerId();
                boolean pausedWithAnotherWorker = s.source() != null && DispatchStatus.PAUSED.equals(s.source().getStatus())
                        && !Objects.equals(target, s.source().getAgentId());
                if (s.progress() && (s.existingExecution() || pausedWithAnotherWorker)) {
                    if (target == null) throw new BizException(ErrorCode.AGENT_NOT_FOUND);
                    guidanceTarget = target;
                } else {
                    resume(s, chosenAgentId, user, d.id());
                }
            }
        }
        if (instruction != null && !instruction.isBlank()) {
            var comment = workitems.addComment(item, instruction, tenant, user);
            if (guidanceTarget != null && guidance.create(tenant, item, comment.getId(), guidanceTarget, user).getDispatchId() == null) {
                throw stale();
            }
        }
        drafts.applied(d, user, cmd.action(), cmd.option(), instruction);
    }

    /**
     * Marks a human-gated quick-decision card as resolved by a human and promotes it in-place to
     * {@code AUTO_AGENT} / {@code autoExecutable=true} targeting the previous digital worker so Slot
     * Autopilot automatically resumes work without posting a premature comment or regenerating cards.
     */
    @Transactional
    public ResolvedResult markHumanResolved(long tenant, long item, long user,
                                            long decisionId, int revision, Integer optionIndex) {
        Subject s = subject(tenant, item, true);
        if (s == null || recovery.closed(tenant, item)) throw stale();
        if (!authorized(s, user)) throw new BizException(ErrorCode.NO_PERMISSION);
        if (!"HANDOFF".equals(s.kind()) && !"PROGRESS".equals(s.kind())) {
            throw DecisionSuggestions.invalid();
        }
        var d = drafts.find(tenant, item, s.key(), true);
        if (d == null || d.id() != decisionId || d.revision() != revision || !"READY".equals(d.state())) {
            throw stale();
        }

        List<DecisionSuggestions.Option> existingOptions = d.options() == null ? List.of() : d.options();
        DecisionSuggestions.Option selected = null;
        if (optionIndex != null) {
            if (optionIndex < 0 || optionIndex >= existingOptions.size()) {
                throw stale();
            }
            selected = existingOptions.get(optionIndex);
        } else if (d.recommendedOptionIndex() != null
                && d.recommendedOptionIndex() >= 0
                && d.recommendedOptionIndex() < existingOptions.size()) {
            selected = existingOptions.get(d.recommendedOptionIndex());
        }

        boolean humanGated = (selected != null && selected.isHumanAction())
                || DecisionSuggestions.OWNER_HUMAN_ACTION.equalsIgnoreCase(d.nextOwner())
                || !d.autoExecutable();
        if (!humanGated) {
            throw DecisionSuggestions.invalid();
        }

        Long previousAgentId = s.source() != null && s.source().getAgentId() != null
                ? s.source().getAgentId()
                : s.workerId();
        Worker previousWorker = resolveOnlineWorker(tenant, previousAgentId);
        if (previousWorker == null && s.workerId() != null && !Objects.equals(s.workerId(), previousAgentId)) {
            previousWorker = resolveOnlineWorker(tenant, s.workerId());
        }
        if (previousWorker == null) {
            throw BizException.keyed(ErrorCode.CONFLICT, "autopilot.error.no_previous_worker", null,
                    "No online previous digital worker was found to continue this workitem");
        }

        String optionLabel = SystemMessages.render("autopilot.human_resolved.option_label",
                new Object[]{previousWorker.name()},
                "Resolved by human; continue with " + previousWorker.name());
        String selectedLabel = selected == null || selected.label() == null ? "" : selected.label().strip();
        String selectedInstruction = selected == null || selected.instruction() == null ? "" : selected.instruction().strip();
        String instruction;
        if (!selectedLabel.isEmpty() && !selectedInstruction.isEmpty()) {
            instruction = SystemMessages.render("autopilot.human_resolved.instruction_with_option",
                    new Object[]{selectedLabel, selectedInstruction},
                    "The human blocker has been resolved (" + selectedLabel + "). Please verify and continue.\n\n"
                            + selectedInstruction);
        } else if (!selectedLabel.isEmpty()) {
            instruction = SystemMessages.render("autopilot.human_resolved.instruction_with_option",
                    new Object[]{selectedLabel, selectedLabel},
                    "The human blocker has been resolved (" + selectedLabel + "). Please verify and continue.");
        } else {
            instruction = SystemMessages.render("autopilot.human_resolved.instruction", null,
                    "The human blocker has been resolved. Please verify the latest state and continue delivery.");
        }
        if (instruction.length() > 2400) {
            instruction = instruction.substring(0, 2399) + "…";
        }
        String tradeoff = SystemMessages.render("autopilot.human_resolved.tradeoff",
                new Object[]{previousWorker.name()},
                "Moved to auto-ready for " + previousWorker.name() + " to continue.");

        DecisionSuggestions.Option promotedOption = new DecisionSuggestions.Option(
                optionLabel,
                instruction,
                tradeoff,
                null,
                previousWorker.id(),
                null,
                "AGENT"
        );
        DecisionSuggestions.Proposal promotedProposal = new DecisionSuggestions.Proposal(
                d.question(),
                List.of(promotedOption),
                DecisionSuggestions.OWNER_AUTO_AGENT,
                Boolean.TRUE,
                0,
                null
        );
        int nextRevision = drafts.promoteToAutoAdvance(d, promotedProposal);
        return new ResolvedResult(d.id(), nextRevision, previousWorker.id(), previousWorker.name(),
                selectedLabel.isEmpty() ? optionLabel : selectedLabel);
    }

    private void resume(Subject s, Long chosen, long user, long decisionId) {
        long tenant = s.item().getTenantId(), item = s.item().getId();
        Long target = chosen != null ? chosen : s.workerId();
        var agent = target == null ? null : agents.findById(target);
        if (agent == null || !Objects.equals(tenant,agent.getTenantId()) || agent.getOnlineVersionId()==null
                || Integer.valueOf(1).equals(agent.getIsDeleted())) throw new BizException(ErrorCode.AGENT_NOT_FOUND);
        boolean same = s.source() != null && target.equals(s.source().getAgentId());
        Long stepId = s.progress() && target.equals(s.item().getAssigneeRef()) && "AGENT".equals(s.item().getAssigneeType())
                ? s.item().getCurrentStepId() : null;
        if (stepId == null && same) stepId = s.source().getSdlcStepId();
        var next = stepId == null ? null : steps.findById(stepId);
        if (next == null) {
            Long flow = flows.resolveSdlcId(tenant,target);
            if (flow != null) next = flows.firstStep(tenant,flow);
        }
        if (next==null || !Objects.equals(tenant,next.getTenantId())) throw stale();
        availability.requireStartable(tenant,target,next.getSdlcId());
        // Check the approved target before this decision changes the assignment or queues a continuation.
        executionApprovalGuard.requireExecutionStart(tenant, item, target, next.getSdlcId());
        if (s.source() != null && isSourceFencedForResume(tenant, item, s.source())) throw stale();
        // Never create a second formal execution alongside a still-running workflow,
        // but ignore historical PAUSED dispatches already superseded by a newer formal execution (e.g. COMMENT_REWORK).
        boolean paused = same && DispatchStatus.PAUSED.equals(s.source().getStatus());
        if (dispatches.listByWorkitem(tenant,item).stream().anyMatch(row -> !DispatchService.isInteractionDispatchValue(row)
                && !DispatchStatus.isTerminal(row.getStatus())
                && !isSupersededPaused(row, s.source())
                && !(paused && row.getId().equals(s.source().getId())))) throw stale();
        if (items.updateSdlcAndStep(item,tenant,next.getSdlcId(),next.getId(),s.item().getVersion(),user)!=1) throw stale();
        var reloaded = items.findByIdForUpdate(item,tenant);
        if (items.updateAssignee(item,tenant,"AGENT",target,reloaded.getVersion(),user)!=1) throw stale();
        var event = new WorkitemEventDO();
        event.setTenantId(tenant); event.setWorkitemId(item); event.setEventType("ASSIGN");
        event.setActorType("HUMAN"); event.setActorRef(user); event.setFromVal(Objects.toString(s.item().getAssigneeRef(),""));
        event.setToVal(target.toString()); events.insert(event);
        if (paused) {
            dispatchService.continueDispatch(tenant,item,s.source().getId(),user);
        } else {
            var execution = s.source() == null
                    ? dispatchService.enqueueAssignment(tenant, item, next.getId(), target, reloaded.getVersion(), user)
                    : dispatchService.enqueueWorkerContinuation(tenant,item,next.getId(),target,s.source().getId(),user,
                        "decision:" + decisionId);
            dispatchService.runPendingAfterCommit(execution.getId());
        }
    }

    // These stable choices are immediately actionable while the worker prepares tailored advice.
    private List<DecisionSuggestions.Option> progressOptions(Subject s) {
        String first = "start";
        if (s.existingExecution()) {
            first = "queued";
        } else if (s.source() != null) {
            String status = s.source().getStatus();
            first = DispatchStatus.FAILED.equals(status) || DispatchStatus.TIMEOUT.equals(status) ? "repair" : "resume";
        }
        return List.of(progressOption(first), progressOption("verify"), progressOption("unblock"));
    }

    private DecisionSuggestions.Option progressOption(String route) {
        String key = "workitem.progress." + route;
        return new DecisionSuggestions.Option(SystemMessages.render(key + ".label", null, route),
                SystemMessages.render(key + ".instruction", null, route),
                SystemMessages.render(key + ".tradeoff", null, route), null, null, null, "AGENT");
    }

    private boolean isSourceFencedForResume(long tenant, long item, DispatchDO source) {
        if (source == null) return false;
        String status = source.getStatus();
        // TIMEOUT and CANCELED dispatches permanently carry dispatch_recovery.cancel_requested=1
        // to fence late writes from the old attempt; they must not block starting a new continuation
        // while the workitem delivery itself remains open.
        if (DispatchStatus.TIMEOUT.equals(status) || DispatchStatus.CANCELED.equals(status)) {
            return recovery.closed(tenant, item);
        }
        return recovery.fenced(source);
    }

    private static boolean isSupersededPaused(DispatchDO row, DispatchDO source) {
        return row != null && DispatchStatus.PAUSED.equals(row.getStatus())
                && source != null && row.getId() != null && source.getId() != null
                && row.getId() < source.getId();
    }

    private static BizException stale() {
        return BizException.keyed(ErrorCode.CONFLICT,"workitem.quick_decision.changed",null,"Decision context has changed.");
    }
}
