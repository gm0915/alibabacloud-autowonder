package com.aliyun.autowonder.guidance;

import com.aliyun.autowonder.agent.AgentDO;
import com.aliyun.autowonder.agent.AgentDao;
import com.aliyun.autowonder.dispatch.DispatchDO;
import com.aliyun.autowonder.dispatch.DispatchDao;
import com.aliyun.autowonder.dispatch.DispatchRecoveryService;
import com.aliyun.autowonder.dispatch.DispatchService;
import com.aliyun.autowonder.dispatch.DispatchStatus;
import com.aliyun.autowonder.dispatch.ExecutionAvailabilityService;
import com.aliyun.autowonder.dispatch.ExecutionSourceType;
import com.aliyun.autowonder.artifact.ArtifactOwnerRef;
import com.aliyun.autowonder.common.error.BizException;
import com.aliyun.autowonder.common.error.KeyedIllegalArgumentException;
import com.aliyun.autowonder.common.error.ErrorCode;
import com.aliyun.autowonder.scheduledtask.ScheduledTaskRunDao;
import com.aliyun.autowonder.scheduledtask.ScheduledTaskRunDO;
import com.aliyun.autowonder.scheduledtask.ScheduledTaskRunCommentService;
import com.aliyun.autowonder.json.JSON;
import com.aliyun.autowonder.json.JSONArray;
import com.aliyun.autowonder.json.JSONObject;
import com.aliyun.autowonder.dispatch.AgentSdlcResolver;
import com.aliyun.autowonder.sdlc.SdlcStepDO;
import com.aliyun.autowonder.workitem.WorkitemDO;
import com.aliyun.autowonder.workitem.WorkitemCommentDO;
import com.aliyun.autowonder.workitem.WorkitemCommentDao;
import com.aliyun.autowonder.workitem.WorkitemDao;
import com.aliyun.autowonder.workitem.DispatchEndControlPolicy;
import com.aliyun.autowonder.workitem.WorkitemService;
import com.aliyun.autowonder.workitem.dto.CommentInteractionVO;
import com.aliyun.autowonder.workitem.dto.CommentVO;
import com.aliyun.autowonder.workitem.dto.ParticipantVO;
import com.aliyun.autowonder.workitem.dto.TimelineItemVO;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.util.HtmlUtils;

import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.HashSet;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Service
public class GuidanceService {
    @org.springframework.beans.factory.annotation.Autowired
    private com.aliyun.autowonder.dispatch.ManagedWriteGuard managedWrites;

    private static final Logger log = LoggerFactory.getLogger(GuidanceService.class);
    private static final String FORMAL_WORKFLOW_ACKNOWLEDGEMENT = "收到，已转入正式工作流程。";
    private static final Set<String> ACTIVE_TURN_STATUSES = Set.of(
            "PENDING", "PACKAGING", "DISPATCHED", "ACKED", "RUNNING", "PAUSING", "PAUSE_FAILED");
    private static final Pattern SPAN_START = Pattern.compile("(?i)<span\\b");
    private static final Pattern MENTION_ATTRIBUTE =
            Pattern.compile("(?i)\\bdata-type\\s*=\\s*['\"]mention['\"]");
    private static final Pattern SPAN_END = Pattern.compile("(?i)</span>");
    private static final String WORKER_PREFIX = "(WORKER_";
    private static final Pattern TEXT_MENTION_PATTERN = Pattern.compile("@([^\\s\\u00a0@]+)");
    private static final String MENTION_PUNCTUATION = ",，。.!！?？;；:：";

    private final GuidanceDao guidanceDao;
    private final WorkitemDao workitemDao;
    private final WorkitemCommentDao commentDao;
    private final AgentDao agentDao;
    private final DispatchDao dispatchDao;
    private final GuidanceTransport transport;
    private final WorkitemService workitemService;
    private final DispatchService dispatchService;
    private final AgentSdlcResolver sdlcResolver;
    private final ApplicationEventPublisher eventPublisher;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private ScheduledTaskRunDao scheduledTaskRunDao;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    @org.springframework.context.annotation.Lazy
    private ScheduledTaskRunCommentService scheduledTaskRunCommentService;
    private DispatchRecoveryService recoveryService;
    private ExecutionAvailabilityService executionAvailabilityService;
    private com.aliyun.autowonder.approval.ApprovalAdmissionGuard executionApprovalGuard;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setExecutionApprovalGuard(com.aliyun.autowonder.approval.ApprovalAdmissionGuard value) {
        executionApprovalGuard = value;
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setRecoveryService(DispatchRecoveryService value) {
        recoveryService = value;
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setExecutionAvailabilityService(ExecutionAvailabilityService value) {
        executionAvailabilityService = value;
    }

    public GuidanceService(GuidanceDao guidanceDao, WorkitemDao workitemDao, WorkitemCommentDao commentDao,
            AgentDao agentDao,
            DispatchDao dispatchDao, GuidanceTransport transport, WorkitemService workitemService,
            DispatchService dispatchService, AgentSdlcResolver sdlcResolver,
            ApplicationEventPublisher eventPublisher) {
        this.guidanceDao = guidanceDao;
        this.workitemDao = workitemDao;
        this.commentDao = commentDao;
        this.agentDao = agentDao;
        this.dispatchDao = dispatchDao;
        this.transport = transport;
        this.workitemService = workitemService;
        this.dispatchService = dispatchService;
        this.sdlcResolver = sdlcResolver;
        this.eventPublisher = eventPublisher;
    }

    @Transactional
    public void createForComment(long workspaceId, long workitemId, long commentId, String contentMd,
            List<Long> explicitTargetAgentIds, long creatorId) {
        createForCommentWithWarnings(workspaceId, workitemId, commentId, contentMd, explicitTargetAgentIds, creatorId);
    }

    private List<CommentVO.InteractionWarning> createForCommentWithWarnings(long workspaceId, long workitemId,
            long commentId, String contentMd, List<Long> explicitTargetAgentIds, long creatorId) {
        if(managedWrites!=null) managedWrites.verifyForCommit(workspaceId,com.aliyun.autowonder.dispatch.ExecutionFenceVerifier.Target.workitem(workitemId));
        WorkitemCommentDO comment = requireComment(workspaceId, ExecutionSourceType.WORKITEM, workitemId, commentId);
        if ("AGENT".equals(comment.getAuthorType())) {
            // An agent-authored comment must never wake another agent, whether the target came
            // from targetAgentIds or from text. Human mentions are already persisted by the
            // comment service before this method runs.
            log.info("drop agent targets on agent-authored comment workitemId={} commentId={} "
                            + "authorAgentId={} explicitTargets={}",
                    workitemId, commentId, comment.getAuthorRef(), explicitTargetAgentIds);
            return List.of();
        }
        List<Long> targetAgentIds = explicitTargetAgentIds == null ? List.of()
                : explicitTargetAgentIds.stream().filter(Objects::nonNull).distinct().toList();
        if (targetAgentIds.isEmpty()) {
            targetAgentIds = resolveMention(workspaceId, workitemId, contentMd);
        }
        if (!targetAgentIds.isEmpty()) {
            if (executionApprovalGuard != null) {
                executionApprovalGuard.lockWorkitemForAdmission(workspaceId, workitemId);
            }
            if (recoveryService != null) {
                DispatchDO subject = new DispatchDO();
                subject.setTenantId(workspaceId);
                subject.setWorkitemId(workitemId);
                subject.setSourceType(ExecutionSourceType.WORKITEM.name());
                try {
                    recoveryService.requireOpen(subject);
                } catch (BizException ex) {
                    throw commentInteractionFailure(ex);
                }
            }
        }
        // The newly persisted comment is execution input. Check after saving it so an older
        // approval cannot authorize new instructions, while preserving the ordinary comment.
        if (!targetAgentIds.isEmpty() && executionApprovalGuard != null) {
            var preflight = executionApprovalGuard.preflight(workspaceId, workitemId);
            if (!preflight.allowed()) {
                String message = com.aliyun.autowonder.common.i18n.SystemMessages.render(
                        "approval.comment.execution_not_started", new Object[]{
                                com.aliyun.autowonder.approval.ApprovalAdmissionGuard.reasonMessage(preflight.reason())},
                        "comment saved; agent execution was not started because execution approval is required");
                return List.of(new CommentVO.InteractionWarning(ErrorCode.CONFLICT.getCode(), preflight.reason(),
                        preflight.discussionKey(), message));
            }
        }
        for (Long targetAgentId : targetAgentIds) {
            try {
                create(workspaceId, workitemId, commentId, targetAgentId, creatorId, contentMd);
            } catch (BizException ex) {
                throw commentInteractionFailure(ex);
            }
        }
        return List.of();
    }

    private BizException commentInteractionFailure(BizException failure) {
        // Human comment and interaction share a transaction. Closed delivery rolls both back;
        // other conflicts retain their original metadata and diagnostic.
        if (DispatchRecoveryService.DELIVERY_CLOSED_MESSAGE_KEY.equals(failure.getMessageKey())) {
            return BizException.keyed(ErrorCode.WORKITEM_DELIVERY_CLOSED,
                    "workitem.comment.delivery_closed", new Object[0],
                    "交付已关闭，评论未发送，无法启动数字员工", failure);
        }
        return failure;
    }

    /**
     * Saves a human comment and starts its interactions in one transaction, matching the REST
     * entry so a closed delivery still rolls the comment back with the notice.
     */
    @Transactional
    public CommentVO addCommentWithInteraction(long workspaceId, long workitemId, String contentMd,
            List<Long> targetHumanIds, List<Long> targetAgentIds, long userId) {
        if(managedWrites!=null) managedWrites.verifyForCommit(workspaceId,com.aliyun.autowonder.dispatch.ExecutionFenceVerifier.Target.workitem(workitemId));
        if (executionApprovalGuard != null) executionApprovalGuard.lockWorkitemForAdmission(workspaceId, workitemId);
        CommentVO comment = workitemService.addComment(workitemId, contentMd, targetHumanIds, workspaceId, userId);
        List<CommentVO.InteractionWarning> warnings = createForCommentWithWarnings(
                workspaceId, workitemId, comment.getId(), contentMd, targetAgentIds, userId);
        if (!warnings.isEmpty()) comment.setInteractionWarnings(warnings);
        return comment;
    }

    /** Saves an agent comment of a dispatch credential and starts its interactions in one transaction. */
    @Transactional
    public CommentVO addAgentCommentWithInteraction(long workspaceId, long workitemId, long agentId,
            long operatorUserId, String contentMd, List<Long> targetHumanIds, List<Long> targetAgentIds) {
        if(managedWrites!=null) managedWrites.verifyForCommit(workspaceId,com.aliyun.autowonder.dispatch.ExecutionFenceVerifier.Target.workitem(workitemId));
        CommentVO comment = workitemService.addAgentComment(workitemId, contentMd, targetHumanIds, workspaceId,
                agentId, operatorUserId);
        createForComment(workspaceId, workitemId, comment.getId(), contentMd, targetAgentIds, operatorUserId);
        return comment;
    }

    /** Creates a guidance delivery bound to a Run, never the similarly numbered Workitem. */
    @Transactional
    public GuidanceDO createForScheduledRunComment(long workspaceId, long runId, long commentId,
            long targetAgentId, long creatorId) {
        if(managedWrites!=null) managedWrites.verifyForCommit(workspaceId);
        if (scheduledTaskRunDao == null) throw new IllegalStateException("scheduled run guidance unavailable");
        ScheduledTaskRunDO run = scheduledTaskRunDao.findById(workspaceId, runId);
        if (run == null || !Objects.equals(run.getWorkspaceId(), workspaceId)) {
            throw new KeyedIllegalArgumentException("guidance.validation.run_wrong_tenant", new Object[0], "scheduled run does not belong to tenant");
        }
        AgentDO agent = agentDao.findById(targetAgentId);
        if (agent == null || !Objects.equals(agent.getTenantId(), workspaceId)) {
            throw new KeyedIllegalArgumentException("guidance.validation.agent_wrong_tenant", new Object[0], "target agent does not belong to tenant");
        }
        WorkitemCommentDO comment = commentDao.findBySourceAndId(workspaceId,
                ExecutionSourceType.SCHEDULED_TASK_RUN.name(), runId, commentId);
        if (comment == null) throw new KeyedIllegalArgumentException("guidance.validation.comment_wrong_run", new Object[0], "guidance comment does not belong to scheduled run");
        if (executionAvailabilityService != null) {
            // The Run's frozen ledger decides the effective flow; a frozen version never
            // bypasses the current management state for a new interaction execution.
            executionAvailabilityService.requireStartable(workspaceId, targetAgentId, run.getSdlcId());
        }
        GuidanceDO guidance = new GuidanceDO();
        guidance.setTenantId(workspaceId);
        guidance.setSourceType(ExecutionSourceType.SCHEDULED_TASK_RUN.name());
        guidance.setWorkitemId(runId);
        guidance.setCommentId(commentId);
        guidance.setTargetAgentId(targetAgentId);
        guidance.setStatus(GuidanceStatus.QUEUED);
        guidanceDao.insert(guidance);
        DispatchDO interaction = dispatchService.enqueueScheduledRunCommentInteraction(workspaceId, runId,
                targetAgentId, null, guidance.getId(), creatorId);
        dispatchService.pinScheduledAgentVersion(interaction.getId(), workspaceId,
                frozenAgentVersion(run, targetAgentId));
        guidance.setDispatchId(interaction.getId());
        if (guidanceDao.bindPendingDispatch(guidance.getId(), workspaceId, interaction.getId()) != 1) {
            throw new IllegalStateException("failed to bind scheduled-run guidance dispatch");
        }
        eventPublisher.publishEvent(new GuidanceDispatchQueuedEvent(workspaceId, interaction.getId()));
        return guidance;
    }

    private List<Long> resolveMention(long workspaceId, long workitemId, String contentMd) {
        if (contentMd == null) {
            return List.of();
        }
        for (String mentionName : mentionNames(contentMd)) {
            List<Long> matches = workitemService.getParticipants(workitemId, workspaceId).stream()
                    .filter(Objects::nonNull)
                    .filter(ParticipantVO::isAgent)
                    .filter(participant -> participant.getUserId() != null && participant.getName() != null)
                    .filter(participant -> mentionName.equals(participant.getName().trim()))
                    .map(ParticipantVO::getUserId)
                    .distinct()
                    .toList();
            if (matches.size() == 1) {
                return matches;
            }
            List<AgentDO> tenantMatches = safeList(agentDao.findByExactName(workspaceId, mentionName)).stream()
                    .filter(agent -> agent != null && Objects.equals(agent.getTenantId(), workspaceId)
                            && agent.getId() != null)
                    .toList();
            if (tenantMatches.size() == 1) {
                return List.of(tenantMatches.get(0).getId());
            }
        }
        return resolveKnownPlainTextMention(workspaceId, htmlText(contentMd));
    }

    /**
     * Plain text has no mention boundary metadata. Match the known agent names so
     * Chinese instructions may follow the mention without an intervening space,
     * for example {@code 请@Terraform-PD数字人处理一下}.
     */
    private List<Long> resolveKnownPlainTextMention(long workspaceId, String content) {
        if (content == null || !content.contains("@")) {
            return List.of();
        }
        int earliest = Integer.MAX_VALUE;
        int longestName = -1;
        List<Long> matchedAgentIds = new ArrayList<>();
        for (AgentDO agent : safeList(agentDao.listByTenant(workspaceId))) {
            if (agent == null || !Objects.equals(agent.getTenantId(), workspaceId)
                    || agent.getId() == null || agent.getName() == null || agent.getName().isBlank()) {
                continue;
            }
            int index = textMentionIndex(content, agent.getName().trim());
            if (index < 0) {
                continue;
            }
            int nameLength = agent.getName().trim().length();
            if (index < earliest || (index == earliest && nameLength > longestName)) {
                earliest = index;
                longestName = nameLength;
                matchedAgentIds.clear();
            }
            if (index == earliest && nameLength == longestName) {
                matchedAgentIds.add(agent.getId());
            }
        }
        return matchedAgentIds.stream().distinct().count() == 1
                ? List.of(matchedAgentIds.get(0)) : List.of();
    }

    private int textMentionIndex(String content, String agentName) {
        String token = "@" + agentName;
        for (int index = content.indexOf(token); index >= 0; index = content.indexOf(token, index + 1)) {
            int end = index + token.length();
            if (end >= content.length() || isTextMentionBoundary(content.charAt(end))) {
                return index;
            }
        }
        return -1;
    }

    private boolean isTextMentionBoundary(char ch) {
        return Character.isWhitespace(ch) || Character.isSpaceChar(ch)
                || Character.UnicodeScript.of(ch) == Character.UnicodeScript.HAN
                || !Character.isLetterOrDigit(ch);
    }

    private record RichMention(int start, String body, int end) {}

    private RichMention nextRichMention(String content, int from) {
        // Scan disjoint opening tags. If a delimiter is missing, no later span can complete either.
        Matcher opening = SPAN_START.matcher(content);
        Matcher attribute = MENTION_ATTRIBUTE.matcher(content);
        while (opening.find(from)) {
            int tagEnd = content.indexOf('>', opening.end());
            if (tagEnd < 0) {
                return null;
            }
            from = tagEnd + 1;
            if (!attribute.region(opening.end(), tagEnd).find()) {
                continue;
            }
            Matcher closing = SPAN_END.matcher(content);
            if (!closing.find(from)) {
                return null;
            }
            return new RichMention(opening.start(), content.substring(from, closing.start()), closing.end());
        }
        return null;
    }

    private List<String> mentionNames(String contentMd) {
        List<String> names = new ArrayList<>();
        for (RichMention mention = nextRichMention(contentMd, 0); mention != null;
                mention = nextRichMention(contentMd, mention.end())) {
            String mentionName = normalizeMentionName(htmlText(mention.body()));
            if (mentionName != null) {
                names.add(mentionName);
            }
        }
        if (!names.isEmpty()) {
            return names;
        }
        Matcher textMention = TEXT_MENTION_PATTERN.matcher(htmlText(contentMd));
        while (textMention.find()) {
            String mentionName = normalizeMentionName("@" + textMention.group(1));
            if (mentionName != null) {
                names.add(mentionName);
            }
        }
        return names;
    }

    private String normalizeMentionName(String mention) {
        if (mention == null) {
            return null;
        }
        String name = mention.strip();
        if (!name.startsWith("@")) {
            return null;
        }
        name = stripWorkerSuffix(name.substring(1).strip());
        int end = suffixEnd(name);
        int start = end;
        while (start > 0 && MENTION_PUNCTUATION.indexOf(name.charAt(start - 1)) >= 0) {
            start--;
        }
        if (start < end) {
            name = (name.substring(0, start) + name.substring(end)).strip();
        }
        return name.isBlank() ? null : name;
    }

    private static int suffixEnd(String name) {
        // Of the final line terminators recognized by Java's regex $, only NEL survives strip().
        return name.endsWith("\u0085") ? name.length() - 1 : name.length();
    }

    private static String stripWorkerSuffix(String name) {
        int end = suffixEnd(name);
        if (end == 0 || name.charAt(end - 1) != ')') {
            return name;
        }
        // The first prefix after the previous ')' wins, and the worker ID must be nonempty.
        int start = name.indexOf(WORKER_PREFIX, name.lastIndexOf(')', end - 2) + 1);
        if (start < 0 || start + WORKER_PREFIX.length() >= end - 1) {
            return name;
        }
        return (name.substring(0, start) + name.substring(end)).strip();
    }

    private String mentionComparableContent(String contentMd) {
        if (contentMd == null) {
            return "";
        }
        String content = contentMd.stripLeading();
        if (!content.startsWith("<")) {
            return content;
        }
        RichMention mention = nextRichMention(content, 0);
        if (mention != null && htmlText(content.substring(0, mention.start())).isBlank()) {
            String displayName = htmlText(mention.body()).strip();
            if (displayName.startsWith("@")) {
                String agentName = stripWorkerSuffix(displayName.substring(1).strip());
                if (!agentName.isBlank()) {
                    String trailingText = htmlText(content.substring(mention.end())).strip();
                    return "@" + agentName + (trailingText.isBlank() ? "" : " " + trailingText);
                }
            }
        }
        return htmlText(content).stripLeading();
    }

    private String htmlText(String content) {
        if (content == null) {
            return "";
        }
        StringBuilder text = new StringBuilder();
        int from = 0;
        for (int open = content.indexOf('<'); open >= 0; open = content.indexOf('<', from)) {
            int close = content.indexOf('>', open + 1);
            if (close < 0) {
                break;
            }
            text.append(content, from, open);
            from = close + 1;
        }
        text.append(content, from, content.length());
        return HtmlUtils.htmlUnescape(text.toString()).replace('\u00a0', ' ');
    }

    private <T> List<T> safeList(List<T> rows) {
        return rows == null ? List.of() : rows;
    }

    @Transactional
    public GuidanceDO create(long workspaceId, long workitemId, long commentId, long targetAgentId,
            long creatorId) {
        if(managedWrites!=null) managedWrites.verifyForCommit(workspaceId,com.aliyun.autowonder.dispatch.ExecutionFenceVerifier.Target.workitem(workitemId));
        return create(workspaceId, workitemId, commentId, targetAgentId, creatorId, null);
    }

    private GuidanceDO create(long workspaceId, long workitemId, long commentId, long targetAgentId,
            long creatorId, String commentContentMd) {
        WorkitemDO workitem = workitemDao.findById(workitemId);
        if (workitem == null || !Objects.equals(workitem.getTenantId(), workspaceId)) {
            throw new KeyedIllegalArgumentException("guidance.validation.workitem_wrong_tenant", new Object[0], "workitem does not belong to tenant");
        }
        AgentDO agent = agentDao.findById(targetAgentId);
        if (agent == null || !Objects.equals(agent.getTenantId(), workspaceId)) {
            throw new KeyedIllegalArgumentException("guidance.validation.agent_wrong_tenant", new Object[0], "target agent does not belong to tenant");
        }
        requireComment(workspaceId, ExecutionSourceType.WORKITEM, workitemId, commentId);
        if (executionApprovalGuard != null) executionApprovalGuard.requireExecutionStart(workspaceId, workitemId);

        GuidanceDO guidance = new GuidanceDO();
        guidance.setTenantId(workspaceId);
        guidance.setWorkitemId(workitemId);
        guidance.setCommentId(commentId);
        guidance.setTargetAgentId(targetAgentId);
        if (agent.getOnlineVersionId() == null) {
            guidance.setStatus(GuidanceStatus.FAILED);
            guidance.setError("目标数字员工未发布在线版本，无法启动会话");
            guidanceDao.insert(guidance);
            return guidance;
        }
        Long sdlcId = sdlcResolver.resolveSdlcId(workspaceId, targetAgentId);
        if (executionAvailabilityService != null) {
            // A new server-side interaction execution is subject to the same management state
            // as formal delivery, so reject before writing the guidance row.
            executionAvailabilityService.requireStartable(workspaceId, targetAgentId, sdlcId);
        }
        guidance.setStatus(GuidanceStatus.QUEUED);
        guidanceDao.insert(guidance);
        List<DispatchDO> dispatches = dispatchDao.listByWorkitem(workspaceId, workitemId);
        DispatchDO prior = latestForAgent(dispatches, targetAgentId);
        SdlcStepDO firstStep = sdlcId == null ? null : sdlcResolver.firstStep(workspaceId, sdlcId);
        if (prior == null && !hasWorkerHistory(dispatches, targetAgentId)
                && isMentionOnly(commentContentMd, agent.getName())
                && sdlcId != null && firstStep != null && firstStep.getId() != null) {
            // A worker with no delivery history on this workitem cannot resume a
            // conversation. Treat its first @ mention as a formal SDLC start.
            workitemService.rebindForInteractionRework(workspaceId, workitemId, targetAgentId,
                    sdlcId, firstStep.getId(), creatorId);
            var acknowledgement = workitemService.addAgentComment(workitemId,
                    FORMAL_WORKFLOW_ACKNOWLEDGEMENT, workspaceId, targetAgentId);
            if (acknowledgement == null || acknowledgement.getId() == null
                    || guidanceDao.bindReplyComment(guidance.getId(), workspaceId,
                    acknowledgement.getId()) != 1) {
                throw new IllegalStateException("failed to record formal workflow acknowledgement");
            }
            DispatchDO formal = dispatchService.enqueue(workspaceId, workitemId, firstStep.getId(),
                    targetAgentId, 1, creatorId);
            guidance.setDispatchId(formal.getId());
            if (guidanceDao.bindPendingDispatch(guidance.getId(), workspaceId, formal.getId()) != 1) {
                throw new IllegalStateException("failed to bind formal worker dispatch");
            }
            guidance.setStatus(GuidanceStatus.APPLIED);
            guidanceDao.updateStatus(guidance.getId(), workspaceId, GuidanceStatus.APPLIED, null);
            eventPublisher.publishEvent(new GuidanceDispatchQueuedEvent(workspaceId, formal.getId()));
            return guidance;
        }
        boolean forkSourceSession = prior != null
                && ACTIVE_TURN_STATUSES.contains(prior.getStatus())
                && dispatchService.hasResumableSession(workspaceId, prior.getId());
        DispatchDO interaction = dispatchService.enqueueCommentInteraction(
                workspaceId, workitemId, targetAgentId, prior == null ? null : prior.getId(),
                forkSourceSession, firstStep == null ? null : firstStep.getId(), guidance.getId(), creatorId);
        if (interaction != null) {
            guidance.setDispatchId(interaction.getId());
            if (guidanceDao.bindPendingDispatch(guidance.getId(), workspaceId, interaction.getId()) != 1) {
                throw new IllegalStateException("failed to bind comment interaction dispatch");
            }
            eventPublisher.publishEvent(new GuidanceDispatchQueuedEvent(workspaceId, interaction.getId()));
        }
        return guidance;
    }

    private boolean isMentionOnly(String contentMd, String agentName) {
        if (contentMd == null || agentName == null || agentName.isBlank()) {
            return false;
        }
        return mentionComparableContent(contentMd).strip().equals("@" + agentName.strip());
    }

    private boolean hasWorkerHistory(List<DispatchDO> dispatches, long targetAgentId) {
        return dispatches != null && dispatches.stream()
                .anyMatch(dispatch -> dispatch != null
                        && Objects.equals(dispatch.getAgentId(), targetAgentId));
    }

    @Transactional
    public void deliverQueuedForDispatch(long workspaceId, long dispatchId) {
        DispatchDO dispatch = dispatchDao.findById(dispatchId);
        if (dispatch != null && Objects.equals(dispatch.getTenantId(), workspaceId)) {
            deliverQueued(dispatch);
        }
    }

    @Transactional
    public void deliverQueued(DispatchDO dispatch) {
        if (dispatch == null || dispatch.getExecutorId() == null || dispatch.getAgentId() == null) {
            return;
        }
        if (!"SIDE_INTERACTION".equals(dispatch.getResumeMode())
                && !"CANONICAL_INTERACTION".equals(dispatch.getResumeMode())) {
            return;
        }
        List<GuidanceDO> queued = guidanceDao.listQueuedForDispatch(
                dispatch.getTenantId(), dispatch.getId());
        for (GuidanceDO guidance : queued) {
            if (guidanceDao.bindDispatch(guidance.getId(), dispatch.getTenantId(),
                    dispatch.getId(), dispatch.getExecutorId()) != 1) {
                continue;
            }
            guidance.setDispatchId(dispatch.getId());
            guidance.setExecutorId(dispatch.getExecutorId());
            guidance.setStatus(GuidanceStatus.DELIVERED);
            guidanceDao.updateStatus(guidance.getId(), dispatch.getTenantId(), GuidanceStatus.DELIVERED, null);
            WorkitemCommentDO comment = requireComment(dispatch.getTenantId(), sourceType(guidance),
                    guidance.getWorkitemId(), guidance.getCommentId());
            Runnable delivery=()->transport.send(guidance, comment.getContentMd());
            if(org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive()) {
                org.springframework.transaction.support.TransactionSynchronizationManager.registerSynchronization(new org.springframework.transaction.support.TransactionSynchronization() {
                    @Override public void afterCommit() { try { delivery.run(); } catch(RuntimeException unavailable) { /* Existing DELIVERED row is retried on reconnect. */ } }
                });
            } else delivery.run();
        }
    }

    public void redeliverUnacknowledged(long workspaceId, long executorId) {
        for (GuidanceDO guidance : safeList(guidanceDao.listDeliveredForExecutor(workspaceId, executorId))) {
            WorkitemCommentDO comment = requireComment(workspaceId, sourceType(guidance),
                    guidance.getWorkitemId(), guidance.getCommentId());
            transport.send(guidance, comment.getContentMd());
        }
    }

    @Transactional
    public void acknowledge(long workspaceId, long executorId, long guidanceId, String status, String error,
            String replyMarkdown) {
        if (!Set.of(GuidanceStatus.APPLIED, GuidanceStatus.FAILED).contains(status)) {
            throw new IllegalArgumentException("invalid guidance status");
        }
        int updated = guidanceDao.acknowledge(guidanceId, workspaceId, executorId, status, error);
        if (updated != 1) {
            return;
        }
        GuidanceDO guidance = guidanceDao.findById(guidanceId);
        if (guidance == null || !Objects.equals(guidance.getTenantId(), workspaceId)) {
            throw new IllegalStateException("acknowledged guidance is missing");
        }
        if (GuidanceStatus.FAILED.equals(status)) {
            DispatchDO dispatch = guidance.getDispatchId() == null
                    ? null : dispatchDao.findById(guidance.getDispatchId());
            if (dispatch == null
                    || !Objects.equals(dispatch.getTenantId(), workspaceId)
                    || !Set.of("SIDE_INTERACTION", "CANONICAL_INTERACTION").contains(dispatch.getResumeMode())) {
                throw new IllegalStateException("guidance interaction dispatch is missing");
            }
            if (!dispatchService.onResult(workspaceId, executorId, dispatch.getId(), false,
                    null, error, false)) {
                throw new IllegalStateException("failed to terminate guidance interaction dispatch");
            }
            return;
        }
        if (replyMarkdown != null && !replyMarkdown.isBlank()) {
            Long replyId;
            if (sourceType(guidance) == ExecutionSourceType.SCHEDULED_TASK_RUN) {
                if (scheduledTaskRunCommentService == null) {
                    throw new IllegalStateException("scheduled run comment service unavailable");
                }
                replyId = scheduledTaskRunCommentService.addAgentComment(workspaceId,
                        guidance.getWorkitemId(), guidance.getTargetAgentId(), replyMarkdown).getId();
            } else {
                var reply = workitemService.addAgentComment(guidance.getWorkitemId(), replyMarkdown, workspaceId,
                        guidance.getTargetAgentId());
                replyId = reply == null ? null : reply.getId();
            }
            if (replyId == null || guidanceDao.bindReplyComment(guidanceId, workspaceId, replyId) != 1) {
                throw new IllegalStateException("failed to bind side interaction reply comment");
            }
        }
    }

    /** Resolves the durable dispatch binding of a daemon guidance acknowledgement without mutating it. */
    public InboundAcknowledgementBinding bindingForInboundAcknowledgement(
            long workspaceId, long executorId, long guidanceId) {
        GuidanceDO guidance = guidanceDao.findById(guidanceId);
        if (guidance == null
                || !Objects.equals(guidance.getTenantId(), workspaceId)
                || !Objects.equals(guidance.getExecutorId(), executorId)
                || guidance.getWorkitemId() == null
                || guidance.getWorkitemId() <= 0
                || guidance.getDispatchId() == null
                || guidance.getDispatchId() <= 0) {
            throw new BizException(ErrorCode.NO_PERMISSION);
        }
        DispatchDO dispatch = dispatchDao.findById(guidance.getDispatchId());
        if (dispatch == null
                || !Objects.equals(dispatch.getTenantId(), workspaceId)
                || !Objects.equals(dispatch.getExecutorId(), executorId)
                || !Objects.equals(dispatch.getExecutorId(), guidance.getExecutorId())
                || dispatch.getWorkitemId() == null
                || dispatch.getWorkitemId() <= 0
                || !Objects.equals(dispatch.getWorkitemId(), guidance.getWorkitemId())
                || (guidance.getTargetAgentId() != null
                && !Objects.equals(dispatch.getAgentId(), guidance.getTargetAgentId()))) {
            throw new BizException(ErrorCode.NO_PERMISSION);
        }
        return new InboundAcknowledgementBinding(dispatch.getId(),
                new ArtifactOwnerRef(dispatch.executionSourceType(), dispatch.getWorkitemId()));
    }

    public record InboundAcknowledgementBinding(long dispatchId, ArtifactOwnerRef owner) {
    }

    @Transactional
    public void requeueDeliveredForDispatch(long workspaceId, long dispatchId) {
        guidanceDao.requeueDeliveredForDispatch(workspaceId, dispatchId);
    }

    @Transactional
    public void requeueForExecutorFailover(long workspaceId, long dispatchId) {
        guidanceDao.requeueForExecutorFailover(workspaceId, dispatchId);
    }

    @Transactional
    public void failForDispatch(long workspaceId, long dispatchId, String error) {
        guidanceDao.failForDispatch(workspaceId, dispatchId, error);
    }

    public void attachInteractionStatuses(long workspaceId, long workitemId, List<TimelineItemVO> timeline) {
        Map<Long, TimelineItemVO> comments = new LinkedHashMap<>();
        for (TimelineItemVO item : timeline) {
            if (item != null && "comment".equals(item.getType())) {
                comments.put(item.getId(), item);
            }
        }
        List<GuidanceDO> rows = guidanceDao.listByWorkitem(workspaceId, workitemId);
        if (rows == null) {
            return;
        }
        Set<Long> nestedReplyCommentIds = new HashSet<>();
        List<CommentInteractionVO> controllable = new ArrayList<>();
        for (GuidanceDO guidance : rows) {
            if (GuidanceStatus.APPLIED.equals(guidance.getStatus()) && guidance.getReplyCommentId() == null) {
                continue;
            }
            TimelineItemVO comment = comments.get(guidance.getCommentId());
            if (comment == null) {
                continue;
            }
            CommentInteractionVO interaction = new CommentInteractionVO();
            interaction.setGuidanceId(guidance.getId());
            interaction.setTargetAgentId(guidance.getTargetAgentId());
            AgentDO target = agentDao.findById(guidance.getTargetAgentId());
            interaction.setTargetAgentName(target == null ? String.valueOf(guidance.getTargetAgentId()) : target.getName());
            interaction.setStatus(guidance.getStatus());
            interaction.setError(guidance.getError());
            interaction.setDispatchId(guidance.getDispatchId());
            DispatchDO execution = guidance.getDispatchId() == null ? null : dispatchDao.findById(guidance.getDispatchId());
            if (execution != null && Objects.equals(execution.getTenantId(), workspaceId)) {
                interaction.setExecutionStatus(execution.getStatus());
                if (Set.of("QUEUED", "DELIVERED").contains(guidance.getStatus())
                        && Set.of("FAILED", "TIMEOUT", "CANCELED").contains(execution.getStatus())) {
                    interaction.setStatus("CANCELED".equals(execution.getStatus()) ? "CANCELED" : "FAILED");
                    interaction.setError(execution.getError());
                }
                if (commentControlEligible(execution, workitemId, guidance)) {
                    interaction.setControlEligible(true);
                    controllable.add(interaction);
                }
            }
            if (guidance.getReplyCommentId() != null) {
                TimelineItemVO reply = comments.get(guidance.getReplyCommentId());
                if (reply != null) {
                    interaction.setReplyCommentId(reply.getId());
                    interaction.setReplyContent(reply.getContent());
                    interaction.setRepliedAt(reply.getGmtCreate());
                    nestedReplyCommentIds.add(reply.getId());
                }
            }
            if (comment.getInteractions() == null) {
                comment.setInteractions(new ArrayList<>());
            }
            comment.getInteractions().add(interaction);
        }
        attachInteractionControl(workspaceId, controllable);
        if (!nestedReplyCommentIds.isEmpty()) {
            timeline.removeIf(item -> item != null && "comment".equals(item.getType())
                    && nestedReplyCommentIds.contains(item.getId()));
        }
    }

    /** Only the dispatch really bound to this workitem interaction may expose comment-side control. */
    private boolean commentControlEligible(DispatchDO execution, long workitemId, GuidanceDO guidance) {
        // The caller already rejected dispatches from another workspace.
        return execution.getId() != null
                && Objects.equals(execution.getWorkitemId(), workitemId)
                && execution.executionSourceType() == ExecutionSourceType.WORKITEM
                && DispatchService.isInteractionDispatchValue(execution)
                && Objects.equals(execution.getAgentId(), guidance.getTargetAgentId());
    }

    private void attachInteractionControl(long workspaceId, List<CommentInteractionVO> interactions) {
        if (interactions.isEmpty() || recoveryService == null) {
            return;
        }
        Set<Long> dispatchIds = new LinkedHashSet<>();
        for (CommentInteractionVO interaction : interactions) {
            dispatchIds.add(interaction.getDispatchId());
        }
        Map<Long, DispatchRecoveryService.ControlState> states = recoveryService.controlStates(workspaceId, dispatchIds);
        for (CommentInteractionVO interaction : interactions) {
            DispatchRecoveryService.ControlState state = states.getOrDefault(interaction.getDispatchId(),
                    DispatchRecoveryService.ControlState.none());
            interaction.setCancelRequested(state.cancelRequested());
            interaction.setStopPending(state.stopPending());
            interaction.setControl(DispatchEndControlPolicy.endCapabilities(
                    DispatchStatus.isTerminal(interaction.getExecutionStatus()), state.cancelRequested()));
        }
    }

    private WorkitemCommentDO requireComment(long workspaceId, ExecutionSourceType sourceType,
            long workitemId, long commentId) {
        // The legacy DAO is now explicitly source-filtered to WORKITEM in XML,
        // retaining compatibility for existing callers/tests while the Run path
        // always supplies the complete three-part owner key.
        WorkitemCommentDO comment = sourceType == ExecutionSourceType.WORKITEM
                ? commentDao.findById(workspaceId, commentId)
                : commentDao.findBySourceAndId(workspaceId, sourceType.name(), workitemId, commentId);
        if (comment == null || !Objects.equals(comment.getWorkitemId(), workitemId)) {
            throw new KeyedIllegalArgumentException("guidance.validation.comment_wrong_source", new Object[0], "guidance comment does not belong to source");
        }
        return comment;
    }

    private ExecutionSourceType sourceType(GuidanceDO guidance) {
        return ExecutionSourceType.valueOrWorkitem(guidance == null ? null : guidance.getSourceType());
    }

    private long frozenAgentVersion(ScheduledTaskRunDO run, long agentId) {
        try {
            JSONObject root = JSON.parseObject(run.getExecutionSnapshotJson());
            JSONArray contexts = root == null ? null : root.getJSONArray("agentContexts");
            Long match = null;
            for (int i = 0; contexts != null && i < contexts.size(); i++) {
                JSONObject context = contexts.getJSONObject(i);
                if (context != null && context.getLongValue("agentId") == agentId) {
                    if (match != null || context.getLongValue("agentVersionId") <= 0) break;
                    match = context.getLong("agentVersionId");
                }
            }
            if (match == null || match <= 0) throw new IllegalArgumentException("frozen target agent context is missing");
            return match;
        } catch (RuntimeException invalid) {
            throw new KeyedIllegalArgumentException("guidance.validation.run_snapshot_invalid", new Object[0], "scheduled run snapshot is invalid for guidance", invalid);
        }
    }

    private DispatchDO latestForAgent(List<DispatchDO> dispatches, long targetAgentId) {
        DispatchDO latest = null;
        if (dispatches == null) {
            return null;
        }
        for (DispatchDO dispatch : dispatches) {
            if (!Objects.equals(dispatch.getAgentId(), targetAgentId)) {
                continue;
            }
            if ("SIDE_INTERACTION".equals(dispatch.getResumeMode())) {
                continue;
            }
            if (latest == null || dispatch.getId() > latest.getId()) {
                latest = dispatch;
            }
        }
        return latest;
    }
}
