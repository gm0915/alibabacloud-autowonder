package com.aliyun.autowonder.workitem;

import com.aliyun.autowonder.dispatch.DispatchDO;
import com.aliyun.autowonder.dispatch.DispatchRuntimeEventDO;
import com.aliyun.autowonder.dispatch.DispatchRuntimeEventDao;
import com.aliyun.autowonder.dispatch.DispatchStatus;
import com.aliyun.autowonder.dispatch.ExecutionSourceType;
import com.aliyun.autowonder.sdlc.SdlcStepDO;
import com.aliyun.autowonder.sdlc.SdlcStepDao;
import com.aliyun.autowonder.statemachine.StatusNodeDO;
import com.aliyun.autowonder.statemachine.StatusNodeDao;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.Date;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * 普通工单执行异常的共享判定与去重。
 *
 * <p>实时路径只把已提交的 FAILED/TIMEOUT 事实写入账本，消费时重新加载权威数据；后台扫描复用列表口径
 * ({@link WorkitemHealthEvaluator} + 最新 WORKITEM 派发 + 状态节点真实分类) 发现新进入 STUCK 的工单。
 * 两条路径共用按工单加锁的异常区间账本：同一区间内每位收件人只收到一条通知，确认恢复或新一轮执行异常后重新武装。
 * 上线前的异常作为基线抑制，不会在启用时集中补发。
 */
@Service
public class WorkitemExecutionAlertService {

    private static final Logger log = LoggerFactory.getLogger(WorkitemExecutionAlertService.class);

    static final String REASON_STALLED = "STALLED";
    static final String CONDITION_OK = WorkitemHealthEvaluator.OK;
    static final String CONDITION_STUCK = WorkitemHealthEvaluator.STUCK;

    private static final Set<String> IMMEDIATE_TERMINAL = Set.of(DispatchStatus.FAILED, DispatchStatus.TIMEOUT);
    private static final int CATEGORY_FACT_WORKITEM_LIMIT = 1000;
    private static final int CATEGORY_FACT_MAX_PAGES = 50;

    private final WorkitemExecutionAlertDao alertDao;
    private final WorkitemExecutionAlertNotification notification;
    private final WorkitemDao workitemDao;
    private final com.aliyun.autowonder.dispatch.DispatchDao dispatchDao;
    private final StatusNodeDao statusNodeDao;
    private final DispatchRuntimeEventDao runtimeEventDao;
    private final SdlcStepDao sdlcStepDao;
    private final TransactionTemplate tx;

    @Value("${autowonder.workitem.execution-alert.enabled:false}")
    private boolean enabled = false;
    @Value("${autowonder.workitem.stuck-threshold-ms:3600000}")
    private long stuckThresholdMs = 3_600_000L;
    /** Open episodes are re-checked for recovery at most once per this interval, bounding scan writes. */
    @Value("${autowonder.workitem.execution-alert.open-episode-recheck-ms:300000}")
    private long openEpisodeRecheckMs = 300_000L;

    /** Immutable once established; cached to keep the hot reconcile path read-free. */
    private volatile Date cachedActivation;

    public WorkitemExecutionAlertService(WorkitemExecutionAlertDao alertDao,
                                         WorkitemExecutionAlertNotification notification,
                                         WorkitemDao workitemDao,
                                         com.aliyun.autowonder.dispatch.DispatchDao dispatchDao,
                                         StatusNodeDao statusNodeDao,
                                         DispatchRuntimeEventDao runtimeEventDao,
                                         SdlcStepDao sdlcStepDao,
                                         PlatformTransactionManager transactionManager) {
        this.alertDao = alertDao;
        this.notification = notification;
        this.workitemDao = workitemDao;
        this.dispatchDao = dispatchDao;
        this.statusNodeDao = statusNodeDao;
        this.runtimeEventDao = runtimeEventDao;
        this.sdlcStepDao = sdlcStepDao;
        this.tx = new TransactionTemplate(transactionManager);
    }

    /** 首次启用时建立共享 UTC 水位；所有实例读取同一行，而不是各自启动时间。 */
    public Date activation() {
        Date cached = cachedActivation;
        if (cached != null) {
            return cached;
        }
        alertDao.ensureActivation();
        WorkitemExecutionAlertWatermark watermark = alertDao.watermark();
        Date activation = watermark == null ? null : watermark.getActivationTime();
        if (activation != null) {
            cachedActivation = activation;
        }
        return activation;
    }

    /**
     * 实时路径：把已提交的正式失败/超时写成不可变事实。与来源状态写入同一事务，消费失败可重放。
     */
    public void captureDispatchTerminal(DispatchDO dispatch, String status, Date committedAt) {
        if (!enabled || dispatch == null || dispatch.getId() == null || dispatch.getWorkitemId() == null
                || dispatch.executionSourceType() != ExecutionSourceType.WORKITEM
                || !IMMEDIATE_TERMINAL.contains(status)) {
            return;
        }
        alertDao.insertFactIgnore(dispatch.getTenantId(), dispatch.getWorkitemId(), dispatch.getId(),
                WorkitemExecutionAlertFactDO.SOURCE_DISPATCH_TERMINAL,
                dispatch.getId() + ":" + status, status, committedAt == null ? new Date() : committedAt);
    }

    /**
     * 状态节点分类变更后，把受影响的有效工单写入事实，由后台消费重新判定。
     * 按工单 id 分页续扫，避免固定上限导致超限工单永久漏处理（N-2）。
     */
    public void captureCategoryChange(long tenantId, long statusNodeId, String fromCategory, String toCategory) {
        if (!enabled || Objects.equals(fromCategory, toCategory)) {
            return;
        }
        Date now = new Date();
        long afterId = 0L;
        for (int page = 0; page < CATEGORY_FACT_MAX_PAGES; page++) {
            List<Long> workitemIds = alertDao.listLiveWorkitemIdsByStatusNodeAfter(
                    statusNodeId, afterId, CATEGORY_FACT_WORKITEM_LIMIT);
            if (workitemIds == null || workitemIds.isEmpty()) {
                return;
            }
            for (Long workitemId : workitemIds) {
                if (workitemId == null) {
                    continue;
                }
                afterId = Math.max(afterId, workitemId);
                alertDao.insertFactIgnore(tenantId, workitemId, null,
                        WorkitemExecutionAlertFactDO.SOURCE_STATUS_CATEGORY,
                        statusNodeId + ":" + fromCategory + "->" + toCategory + ":" + workitemId + ":"
                                + factSuffix(), toCategory, now);
            }
            if (workitemIds.size() < CATEGORY_FACT_WORKITEM_LIMIT) {
                return;
            }
        }
        log.warn("workitem execution alert category facts capped tenantId={} statusNodeId={} from={} to={} "
                + "afterId={}", tenantId, statusNodeId, fromCategory, toCategory, afterId);
    }

    /**
     * 工单在状态节点间流转时捕获分类变化事实（CR-02）：上线后从非 IN_PROGRESS 回到 IN_PROGRESS 时，
     * 即使最新派发早已终态或停滞起点早于水位，也能由事实驱动一次健康复核。
     */
    public void captureWorkitemCategoryChange(long tenantId, long workitemId,
                                              String fromCategory, String toCategory) {
        if (!enabled || Objects.equals(fromCategory, toCategory)) {
            return;
        }
        alertDao.insertFactIgnore(tenantId, workitemId, null,
                WorkitemExecutionAlertFactDO.SOURCE_WORKITEM_CATEGORY,
                workitemId + ":" + fromCategory + "->" + toCategory + ":" + factSuffix(), toCategory, new Date());
    }

    private static String factSuffix() {
        return System.currentTimeMillis() + "-" + UUID.randomUUID().toString().replace("-", "").substring(0, 10);
    }

    /** 后台消费：重放未处理事实，包含服务重启后的补处理。 */
    public int processPendingFacts(int limit) {
        if (!enabled || limit <= 0) {
            return 0;
        }
        int handled = 0;
        for (WorkitemExecutionAlertFactDO pending : alertDao.listPendingFacts(limit)) {
            if (pending == null || pending.getId() == null) {
                continue;
            }
            try {
                reconcileFact(pending.getId());
                handled++;
            } catch (Exception e) {
                // 事务已回滚，事实保持未处理，下一轮继续。
                log.error("workitem execution alert fact deferred factId={} tenantId={} workitemId={}",
                        pending.getId(), pending.getTenantId(), pending.getWorkitemId(), e);
            }
        }
        return handled;
    }

    /**
     * 周期扫描：终端异常、越过阈值的停滞执行，以及到期待复核的打开区间。
     * 候选查询按状态账本排除已处理区间并按异常起点倒序取最近 N 条，因此新异常总在首页；
     * 处理进度由账本（processed）而非回绕游标保证，积压不会延迟新候选的发现（CR-04）。
     */
    public void scan(int limit, long nowMs) {
        if (!enabled || limit <= 0) {
            return;
        }
        WorkitemExecutionAlertWatermark watermark = alertDao.watermark();
        if (watermark == null || watermark.getActivationTime() == null) {
            activation();
            watermark = alertDao.watermark();
        }
        if (watermark == null || watermark.getActivationTime() == null) {
            return;
        }
        Date activation = watermark.getActivationTime();
        Date cutoff = new Date(nowMs - stuckThresholdMs);
        Date windowStart = new Date(activation.getTime() - stuckThresholdMs);
        Date staleBefore = new Date(nowMs - openEpisodeRecheckMs);

        reconcileCandidates(alertDao.listTerminalCandidates(activation, limit), nowMs);
        reconcileCandidates(alertDao.listStalledCandidates(windowStart, cutoff, limit), nowMs);
        reconcileCandidates(alertDao.listOpenEpisodeCandidates(staleBefore, limit), nowMs);
    }

    private void reconcileCandidates(List<WorkitemExecutionAlertCandidate> candidates, long nowMs) {
        if (candidates == null || candidates.isEmpty()) {
            return;
        }
        for (WorkitemExecutionAlertCandidate candidate : candidates) {
            if (candidate == null) {
                continue;
            }
            try {
                reconcileHealth(candidate.getTenantId(), candidate.getWorkitemId(), new Date(nowMs));
            } catch (Exception e) {
                log.error("workitem execution alert scan candidate failed tenantId={} workitemId={} dispatchId={}",
                        candidate.getTenantId(), candidate.getWorkitemId(), candidate.getDispatchId(), e);
            }
        }
    }

    /** 重新加载权威投影后的单次观测；供扫描与测试使用。 */
    public void observe(long tenantId, long workitemId, Date observedAt) {
        reconcileHealth(tenantId, workitemId, observedAt == null ? new Date() : observedAt);
    }

    private void reconcileFact(long factId) {
        tx.executeWithoutResult(status -> {
            WorkitemExecutionAlertFactDO fact = alertDao.findFactById(factId);
            if (fact == null || fact.isProcessed()) {
                return;
            }
            if (WorkitemExecutionAlertFactDO.SOURCE_DISPATCH_TERMINAL.equals(fact.getSource())) {
                reconcileTerminalFact(fact);
            } else {
                // A category-change fact is itself an enabling transition: it can make an older,
                // already-idle dispatch eligible even when the idle anchor predates activation.
                boolean notified = reconcileHealth(fact.getTenantId(), fact.getWorkitemId(),
                        fact.getSourceTime() == null ? new Date() : fact.getSourceTime(),
                        fact.getSourceTime());
                alertDao.markFactProcessed(fact.getId(), notified);
            }
        });
    }

    /** 正式失败/超时的即时路径：不要求派发仍是最新或工单仍在进行中。 */
    private void reconcileTerminalFact(WorkitemExecutionAlertFactDO fact) {
        WorkitemDO workitem = workitemDao.findById(fact.getWorkitemId());
        if (!live(workitem, fact.getTenantId())) {
            alertDao.markFactProcessed(fact.getId(), false);
            return;
        }
        DispatchDO dispatch = dispatchDao.findById(fact.getDispatchId());
        if (dispatch == null || !Objects.equals(dispatch.getTenantId(), fact.getTenantId())
                || dispatch.executionSourceType() != ExecutionSourceType.WORKITEM
                || !IMMEDIATE_TERMINAL.contains(dispatch.getStatus())) {
            alertDao.markFactProcessed(fact.getId(), false);
            return;
        }
        Date activation = activation();
        Date onset = fact.getSourceTime() != null ? fact.getSourceTime() : dispatch.getGmtModified();
        boolean eligible = eligible(onset, activation);

        alertDao.ensureState(workitem.getTenantId(), workitem.getId());
        WorkitemExecutionAlertStateDO state = lockedState(workitem.getTenantId(), workitem.getId());
        boolean sameEpisode = state.isEpisodeOpen() && Objects.equals(state.getDispatchId(), dispatch.getId());
        if (sameEpisode && state.isNotified()) {
            alertDao.markFactProcessed(fact.getId(), true);
            return;
        }
        boolean stale = state.getDispatchId() != null && dispatch.getId() < state.getDispatchId();

        int sent = 0;
        if (eligible) {
            WorkitemExecutionAlertNotification.Observation observation = new WorkitemExecutionAlertNotification.Observation(
                    dispatch.getStatus(), resolveStep(dispatch), WorkitemExecutionAlertNotification.safeError(dispatch.getError()),
                    null, dispatch.getStatus());
            sent = notification.notify(workitem, observation);
            log.info("workitem execution alert sent tenantId={} workitemId={} dispatchId={} recipients={}",
                    workitem.getTenantId(), workitem.getId(), dispatch.getId(), sent);
        }

        if (!stale) {
            writeState(state, dispatch.getId(), CONDITION_STUCK, true,
                    episodeKey(dispatch), !eligible || sent > 0, onset, dispatch.getGmtModified(), onset);
        }
        // Baseline observations are marked handled so they cannot resend inside the same episode.
        alertDao.markFactProcessed(fact.getId(), sent > 0);
    }

    /** 列表口径的健康判定；同时负责确认恢复并关闭异常区间。 */
    private boolean reconcileHealth(long tenantId, long workitemId, Date observedAt) {
        return reconcileHealth(tenantId, workitemId, observedAt, null);
    }

    /**
     * @param onsetFloor 额外可用的异常起点（如分类变更事实的提交时间）；取与停滞起点中较晚者作为区间锚点，
     *                   保证上线后才进入异常分类的旧执行也能被识别，而上线前就已停滞的执行仍按基线抑制。
     */
    private boolean reconcileHealth(long tenantId, long workitemId, Date observedAt, Date onsetFloor) {
        return Boolean.TRUE.equals(tx.execute(status -> {
            WorkitemDO workitem = workitemDao.findById(workitemId);
            if (!live(workitem, tenantId)) {
                return false;
            }
            DispatchDO latest = latestDispatch(tenantId, workitemId);
            StatusNodeDO node = workitem.getStatusNodeId() == null
                    ? null : statusNodeDao.findById(workitem.getStatusNodeId());
            String category = node == null ? null : node.getCategory();
            WorkitemHealthEvaluator.Result result = WorkitemHealthEvaluator.evaluate(
                    category, latest, observedAt.getTime(), stuckThresholdMs);

            alertDao.ensureState(tenantId, workitemId);
            WorkitemExecutionAlertStateDO state = lockedState(tenantId, workitemId);
            if (latest == null || !CONDITION_STUCK.equals(result.health())) {
                closeEpisode(tenantId, workitemId, latest, state, observedAt);
                return false;
            }

            boolean terminal = Set.of(DispatchStatus.FAILED, DispatchStatus.TIMEOUT, DispatchStatus.CANCELED)
                    .contains(latest.getStatus());
            Date idleAnchor = latest.getGmtModified();
            Date onset = idleAnchor;
            if (onsetFloor != null && (onset == null || onsetFloor.after(onset))) {
                onset = onsetFloor;
            }
            boolean sameEpisode = state.isEpisodeOpen()
                    && Objects.equals(state.getDispatchId(), latest.getId())
                    && (terminal || sameInstant(state.getIdleAnchor(), idleAnchor));
            boolean eligible = eligible(onset, activation());

            if (sameEpisode) {
                if (state.isNotified()) {
                    touch(state, latest.getId(), idleAnchor, observedAt);
                    return false;
                }
                int sent = eligible ? sendHealthNotification(workitem, latest, result) : 0;
                writeState(state, latest.getId(), CONDITION_STUCK, true,
                        episodeKey(latest, terminal, idleAnchor), !eligible || sent > 0,
                        state.getEpisodeStartedAt(), idleAnchor, observedAt);
                logIfSuppressed(eligible, sent, workitem, latest);
                return sent > 0;
            }

            int sent = eligible ? sendHealthNotification(workitem, latest, result) : 0;
            writeState(state, latest.getId(), CONDITION_STUCK, true,
                    episodeKey(latest, terminal, idleAnchor), !eligible || sent > 0, onset, idleAnchor, observedAt);
            logIfSuppressed(eligible, sent, workitem, latest);
            return sent > 0;
        }));
    }

    private int sendHealthNotification(WorkitemDO workitem, DispatchDO dispatch,
                                       WorkitemHealthEvaluator.Result result) {
        String condition = Set.of(DispatchStatus.FAILED, DispatchStatus.TIMEOUT, DispatchStatus.CANCELED)
                .contains(dispatch.getStatus()) ? dispatch.getStatus() : REASON_STALLED;
        WorkitemExecutionAlertNotification.Observation observation = new WorkitemExecutionAlertNotification.Observation(
                condition, resolveStep(dispatch), WorkitemExecutionAlertNotification.safeError(dispatch.getError()),
                result.stalledMinutes(), dispatch.getStatus());
        int sent = notification.notify(workitem, observation);
        log.info("workitem execution alert sent tenantId={} workitemId={} dispatchId={} condition={} recipients={}",
                workitem.getTenantId(), workitem.getId(), dispatch.getId(), condition, sent);
        return sent;
    }

    private void logIfSuppressed(boolean eligible, int sent, WorkitemDO workitem, DispatchDO dispatch) {
        if (!eligible || sent == 0) {
            log.info("workitem execution alert suppressed tenantId={} workitemId={} dispatchId={} baseline={} recipients={}",
                    workitem.getTenantId(), workitem.getId(), dispatch.getId(), !eligible, sent);
        }
    }

    private void closeEpisode(long tenantId, long workitemId, DispatchDO latest,
                              WorkitemExecutionAlertStateDO state, Date observedAt) {
        Long latestId = latest == null ? null : latest.getId();
        Long dispatchId = latestId;
        if (state.getDispatchId() != null) {
            dispatchId = latestId == null ? state.getDispatchId() : Math.max(state.getDispatchId(), latestId);
        }
        boolean changed = state.isEpisodeOpen() || state.isNotified()
                || !CONDITION_OK.equals(state.getAlertCondition());
        if (!changed && Objects.equals(state.getDispatchId(), dispatchId)) {
            return;
        }
        state.setDispatchId(dispatchId);
        state.setAlertCondition(CONDITION_OK);
        state.setEpisodeOpen(false);
        state.setEpisodeKey(null);
        state.setNotified(false);
        state.setEpisodeStartedAt(null);
        state.setIdleAnchor(latest == null ? null : latest.getGmtModified());
        state.setLastObservedAt(observedAt);
        updateStateQuietly(state, tenantId, workitemId);
    }

    private void touch(WorkitemExecutionAlertStateDO state, long dispatchId, Date idleAnchor, Date observedAt) {
        state.setDispatchId(state.getDispatchId() == null ? dispatchId : Math.max(state.getDispatchId(), dispatchId));
        state.setIdleAnchor(idleAnchor);
        state.setLastObservedAt(observedAt);
        updateStateQuietly(state, state.getTenantId(), state.getWorkitemId());
    }

    private void writeState(WorkitemExecutionAlertStateDO state, Long dispatchId, String condition,
                            boolean episodeOpen, String episodeKey, boolean notified,
                            Date episodeStartedAt, Date idleAnchor, Date observedAt) {
        Long effectiveDispatch = dispatchId;
        if (state.getDispatchId() != null && dispatchId != null) {
            effectiveDispatch = Math.max(state.getDispatchId(), dispatchId);
        }
        state.setDispatchId(effectiveDispatch);
        state.setAlertCondition(condition);
        state.setEpisodeOpen(episodeOpen);
        state.setEpisodeKey(episodeKey);
        state.setNotified(notified);
        state.setEpisodeStartedAt(episodeStartedAt);
        state.setIdleAnchor(idleAnchor);
        state.setLastObservedAt(observedAt);
        updateStateQuietly(state, state.getTenantId(), state.getWorkitemId());
    }

    private WorkitemExecutionAlertStateDO lockedState(long tenantId, long workitemId) {
        WorkitemExecutionAlertStateDO state = alertDao.findStateForUpdate(tenantId, workitemId);
        if (state != null) {
            return state;
        }
        // Defensive: a concurrently deleted row must not abort reconciliation; the update below is a no-op.
        WorkitemExecutionAlertStateDO fresh = new WorkitemExecutionAlertStateDO();
        fresh.setTenantId(tenantId);
        fresh.setWorkitemId(workitemId);
        fresh.setAlertCondition(CONDITION_OK);
        fresh.setVersion(0);
        return fresh;
    }

    private void updateStateQuietly(WorkitemExecutionAlertStateDO state, long tenantId, long workitemId) {
        if (state.getTenantId() == null) {
            state.setTenantId(tenantId);
        }
        if (state.getWorkitemId() == null) {
            state.setWorkitemId(workitemId);
        }
        if (alertDao.updateState(state) != 1) {
            log.info("workitem execution alert state lost update tenantId={} workitemId={} version={}",
                    tenantId, workitemId, state.getVersion());
        }
    }

    private static String episodeKey(DispatchDO dispatch) {
        return "T:" + dispatch.getId() + ":" + dispatch.getStatus();
    }

    private static String episodeKey(DispatchDO dispatch, boolean terminal, Date idleAnchor) {
        return terminal ? "T:" + dispatch.getId() + ":" + dispatch.getStatus()
                : "S:" + dispatch.getId() + ":" + (idleAnchor == null ? 0L : idleAnchor.getTime());
    }

    private static boolean eligible(Date onset, Date activation) {
        return onset != null && activation != null && !onset.before(activation);
    }

    private static boolean sameInstant(Date left, Date right) {
        if (left == null || right == null) {
            return false;
        }
        return left.getTime() == right.getTime();
    }

    private static boolean live(WorkitemDO workitem, long tenantId) {
        return workitem != null && workitem.getTenantId() != null && workitem.getTenantId() == tenantId
                && !Integer.valueOf(1).equals(workitem.getIsDeleted());
    }

    private DispatchDO latestDispatch(long tenantId, long workitemId) {
        List<DispatchDO> rows = dispatchDao.listLatestByWorkitemIds(tenantId, List.of(workitemId));
        if (rows == null || rows.isEmpty()) {
            return null;
        }
        DispatchDO latest = null;
        for (DispatchDO row : rows) {
            if (row != null && row.getId() != null && (latest == null || row.getId() > latest.getId())) {
                latest = row;
            }
        }
        return latest;
    }

    private String resolveStep(DispatchDO dispatch) {
        if (dispatch == null || dispatch.getId() == null) {
            return null;
        }
        try {
            String runtimeStep = latestRuntimeStep(dispatch);
            if (runtimeStep != null) {
                return runtimeStep;
            }
        } catch (Exception e) {
            log.warn("workitem execution alert runtime step lookup failed dispatchId={}", dispatch.getId(), e);
        }
        if (dispatch.getSdlcStepId() != null) {
            try {
                SdlcStepDO step = sdlcStepDao.findById(dispatch.getSdlcStepId());
                if (step != null && step.getName() != null && !step.getName().isBlank()) {
                    return step.getName();
                }
            } catch (Exception e) {
                log.warn("workitem execution alert sdlc step lookup failed dispatchId={} stepId={}",
                        dispatch.getId(), dispatch.getSdlcStepId(), e);
            }
        }
        return null;
    }

    private String latestRuntimeStep(DispatchDO dispatch) {
        List<DispatchRuntimeEventDO> events = runtimeEventDao.listByDispatchInArrivalOrder(
                dispatch.getTenantId(), dispatch.getId());
        String lastStep = null;
        String lastFailedStep = null;
        if (events != null) {
            for (DispatchRuntimeEventDO event : events) {
                if (event == null || event.getStepName() == null || event.getStepName().isBlank()) {
                    continue;
                }
                lastStep = event.getStepName();
                if (event.getError() != null && !event.getError().isBlank()) {
                    lastFailedStep = event.getStepName();
                }
            }
        }
        return lastFailedStep != null ? lastFailedStep : lastStep;
    }

    // Test seams: properties are normally injected by Spring.
    void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    void setStuckThresholdMs(long stuckThresholdMs) {
        this.stuckThresholdMs = stuckThresholdMs;
    }
}