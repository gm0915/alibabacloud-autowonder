package com.aliyun.autowonder.sdlc;

import com.aliyun.autowonder.common.error.BizException;
import com.aliyun.autowonder.common.error.ErrorCode;
import com.aliyun.autowonder.common.result.PageResult;
import com.aliyun.autowonder.sdlc.dto.SdlcVersionDiffVO;
import com.aliyun.autowonder.sdlc.dto.SdlcVersionNoRow;
import com.aliyun.autowonder.sdlc.dto.SdlcVersionSummaryVO;
import com.aliyun.autowonder.sdlc.dto.SdlcVersionVO;
import com.aliyun.autowonder.sdlc.dto.SdlcVO;
import com.aliyun.autowonder.user.UserDO;
import com.aliyun.autowonder.user.UserDao;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Records immutable SDLC configuration versions and serves their read models.
 * Callers are expected to hold the sdlc row lock so version numbers are serialized per flow.
 */
@Service
public class SdlcVersionService {

    private static final Logger LOG = LoggerFactory.getLogger(SdlcVersionService.class);
    static final int DEFAULT_PAGE_SIZE = 10;
    static final int MAX_PAGE_SIZE = 50;
    private static final int MAX_INSERT_ATTEMPTS = 3;

    /** 人工编辑（含系统根据人工请求自动写的快照）。 */
    public static final String SOURCE_MANUAL = "MANUAL";
    /** AI 生成确认链路写入的版本。 */
    public static final String SOURCE_AI_GEN = "AI_GEN";

    private static final String STATUS_ADDED = "ADDED";
    private static final String STATUS_REMOVED = "REMOVED";
    private static final String STATUS_CHANGED = "CHANGED";
    private static final String STATUS_UNCHANGED = "UNCHANGED";

    private final SdlcVersionDao versionDao;
    private final SdlcDao sdlcDao;
    private final UserDao userDao;

    public SdlcVersionService(SdlcVersionDao versionDao, SdlcDao sdlcDao, UserDao userDao) {
        this.versionDao = versionDao;
        this.sdlcDao = sdlcDao;
        this.userDao = userDao;
    }

    /** 存量流程首次内容变更前补记一条修改前的基线版本；已有任意版本时不再补。 */
    public void ensureBaseline(SdlcDO sdlc, List<SdlcStepDO> currentSteps, long tenantId, long userId) {
        if (versionDao.count(tenantId, sdlc.getId()) > 0) {
            return;
        }
        record(sdlc, currentSteps, "BASELINE", "版本记录启用时的初始配置", tenantId, userId, true);
    }

    public void record(SdlcDO sdlc, List<SdlcStepDO> stepsAfter, String changeType,
                       String summary, long tenantId, long userId) {
        record(sdlc, stepsAfter, changeType, summary, tenantId, userId, false);
    }

    /**
     * @param force 回退动作必须留下痕迹，即使快照与最新版本一致也强制写入
     */
    public void record(SdlcDO sdlc, List<SdlcStepDO> stepsAfter, String changeType,
                       String summary, long tenantId, long userId, boolean force) {
        record(sdlc, stepsAfter, changeType, summary, tenantId, userId, force, SOURCE_MANUAL, null, null);
    }

    /**
     * @param changeSource    MANUAL / AI_GEN
     * @param parentSdlcId    AI 优化来源流程，人工编辑为 null
     * @param parentVersionNo AI 优化基于的来源流程版本号，无父版本为 null
     */
    public void record(SdlcDO sdlc, List<SdlcStepDO> stepsAfter, String changeType,
                       String summary, long tenantId, long userId, boolean force,
                       String changeSource, Long parentSdlcId, Integer parentVersionNo) {
        SdlcConfigurationSnapshot snapshot = SdlcConfigurationSnapshot.of(sdlc, stepsAfter);
        String json = snapshot.toJson();
        String hash = SdlcExecutionSnapshot.sha256(json.getBytes(StandardCharsets.UTF_8));
        SdlcVersionDO latest = versionDao.findLatest(tenantId, sdlc.getId());
        if (!force && latest != null && hash.equals(latest.getContentHash())) {
            return;
        }
        int nextVersionNo = (latest == null ? 0 : latest.getVersionNo()) + 1;
        for (int attempt = 1; ; attempt++) {
            try {
                SdlcVersionDO row = new SdlcVersionDO();
                row.setTenantId(tenantId);
                row.setSdlcId(sdlc.getId());
                row.setVersionNo(nextVersionNo);
                row.setStatusAtCapture(sdlc.getStatus());
                row.setChangeType(changeType);
                row.setChangeSource(changeSource == null || changeSource.isBlank() ? SOURCE_MANUAL : changeSource);
                row.setParentSdlcId(parentSdlcId);
                row.setParentVersionNo(parentVersionNo);
                row.setChangeSummary(summary);
                row.setContentHash(hash);
                row.setConfigurationJson(json);
                row.setCreatorId(userId);
                versionDao.insert(row);
                return;
            } catch (DuplicateKeyException e) {
                if (attempt >= MAX_INSERT_ATTEMPTS) {
                    throw new BizException(ErrorCode.SDLC_VERSION_CONFLICT, e);
                }
                SdlcVersionDO current = versionDao.findLatest(tenantId, sdlc.getId());
                nextVersionNo = (current == null ? 0 : current.getVersionNo()) + 1;
            }
        }
    }

    public PageResult<SdlcVersionSummaryVO> list(long sdlcId, long tenantId, int page, int size) {
        // 流程不存在或不属于当前工作空间时返回 16001，而不是伪装成空版本页。
        if (sdlcDao.findById(sdlcId) == null) {
            throw new BizException(ErrorCode.SDLC_NOT_FOUND);
        }
        int p = Math.max(page, 1);
        int sz = size < 1 ? DEFAULT_PAGE_SIZE : Math.min(size, MAX_PAGE_SIZE);
        List<SdlcVersionDO> rows = versionDao.listPage(tenantId, sdlcId, (p - 1) * sz, sz);
        long total = versionDao.count(tenantId, sdlcId);
        Integer latestNo = versionDao.maxVersionNo(tenantId, sdlcId);
        Map<Long, String> names = resolveCreatorNames(rows);
        List<SdlcVersionSummaryVO> items = new ArrayList<>(rows.size());
        for (SdlcVersionDO row : rows) {
            SdlcVersionSummaryVO vo = new SdlcVersionSummaryVO();
            vo.setId(row.getId());
            vo.setVersionNo(row.getVersionNo());
            vo.setChangeType(row.getChangeType());
            vo.setChangeSource(row.getChangeSource());
            vo.setParentSdlcId(row.getParentSdlcId());
            vo.setParentVersionNo(row.getParentVersionNo());
            vo.setChangeSummary(row.getChangeSummary());
            vo.setStatusAtCapture(row.getStatusAtCapture());
            vo.setCreatorId(row.getCreatorId());
            vo.setCreatorName(names.get(row.getCreatorId()));
            vo.setGmtCreate(row.getGmtCreate());
            vo.setCurrent(latestNo != null && latestNo.equals(row.getVersionNo()));
            items.add(vo);
        }
        return new PageResult<>(items, total, p, sz);
    }

    public SdlcVersionVO get(long sdlcId, int versionNo, long tenantId) {
        SdlcVersionDO row = requireVersion(sdlcId, versionNo, tenantId);
        SdlcVersionVO vo = new SdlcVersionVO();
        vo.setId(row.getId());
        vo.setVersionNo(row.getVersionNo());
        vo.setChangeType(row.getChangeType());
        vo.setChangeSource(row.getChangeSource());
        vo.setParentSdlcId(row.getParentSdlcId());
        vo.setParentVersionNo(row.getParentVersionNo());
        vo.setChangeSummary(row.getChangeSummary());
        vo.setStatusAtCapture(row.getStatusAtCapture());
        vo.setCreatorId(row.getCreatorId());
        vo.setCreatorName(resolveCreatorName(row.getCreatorId()));
        vo.setGmtCreate(row.getGmtCreate());
        Integer latestNo = versionDao.maxVersionNo(tenantId, sdlcId);
        vo.setCurrent(latestNo != null && latestNo.equals(row.getVersionNo()));
        try {
            vo.setConfiguration(SdlcConfigurationSnapshot.fromJson(row.getConfigurationJson()));
        } catch (Exception e) {
            LOG.error("无法解析 SDLC 版本快照 sdlcId={} versionNo={}", sdlcId, versionNo, e);
            throw new BizException(ErrorCode.SYSTEM_ERROR, e);
        }
        return vo;
    }

    public SdlcVersionDO requireVersion(long sdlcId, int versionNo, long tenantId) {
        SdlcVersionDO row = versionDao.findBySdlcAndNo(tenantId, sdlcId, versionNo);
        if (row == null) {
            throw new BizException(ErrorCode.SDLC_VERSION_NOT_FOUND);
        }
        return row;
    }

    /**
     * Semantic diff between two stored versions of the same flow. Steps are paired by code when
     * present, otherwise by name (k-th occurrence), so reordering is reported as an order change
     * instead of a delete followed by an add.
     */
    public SdlcVersionDiffVO diff(long sdlcId, int baseVersionNo, int targetVersionNo, long tenantId) {
        SdlcVersionDO baseRow = requireVersion(sdlcId, baseVersionNo, tenantId);
        SdlcVersionDO targetRow = requireVersion(sdlcId, targetVersionNo, tenantId);
        SdlcConfigurationSnapshot base = parseSnapshot(baseRow, sdlcId);
        SdlcConfigurationSnapshot target = parseSnapshot(targetRow, sdlcId);

        SdlcVersionDiffVO diff = new SdlcVersionDiffVO();
        diff.setBaseVersionNo(baseVersionNo);
        diff.setTargetVersionNo(targetVersionNo);
        addMetaChange(diff, "name", base.getName(), target.getName());
        addMetaChange(diff, "description", base.getDescription(), target.getDescription());
        addMetaChange(diff, "workType", base.getWorkType(), target.getWorkType());
        addMetaChange(diff, "stageTimingEnabled",
                String.valueOf(base.isStageTimingEnabled()), String.valueOf(target.isStageTimingEnabled()));
        addMetaChange(diff, "status", base.getStatus(), target.getStatus());

        List<SdlcConfigurationSnapshot.Step> baseSteps = base.orderedSteps();
        List<SdlcConfigurationSnapshot.Step> targetSteps = target.orderedSteps();
        int[] baseToTarget = new int[baseSteps.size()];
        Arrays.fill(baseToTarget, -1);
        boolean[] targetMatched = new boolean[targetSteps.size()];
        matchSteps(baseSteps, targetSteps, indexByKey(targetSteps, true), baseToTarget, targetMatched, true);
        // 编码被改动的步骤再按名称兜底配对，避免被误报为删除 + 新增。
        matchSteps(baseSteps, targetSteps, indexByKey(targetSteps, false), baseToTarget, targetMatched, false);

        List<SdlcVersionDiffVO.StepDiff> stepDiffs = new ArrayList<>();
        for (int i = 0; i < baseSteps.size(); i++) {
            if (baseToTarget[i] >= 0) {
                continue;
            }
            SdlcVersionDiffVO.StepDiff removed = new SdlcVersionDiffVO.StepDiff();
            removed.setStatus(STATUS_REMOVED);
            removed.setName(baseSteps.get(i).getName());
            removed.setBaseStepOrder(baseSteps.get(i).getStepOrder());
            stepDiffs.add(removed);
            diff.setRemovedCount(diff.getRemovedCount() + 1);
        }
        for (int i = 0; i < targetSteps.size(); i++) {
            if (!targetMatched[i]) {
                SdlcVersionDiffVO.StepDiff added = new SdlcVersionDiffVO.StepDiff();
                added.setStatus(STATUS_ADDED);
                added.setName(targetSteps.get(i).getName());
                added.setTargetStepOrder(targetSteps.get(i).getStepOrder());
                stepDiffs.add(added);
                diff.setAddedCount(diff.getAddedCount() + 1);
            }
        }
        for (int i = 0; i < baseSteps.size(); i++) {
            if (baseToTarget[i] < 0) {
                continue;
            }
            SdlcVersionDiffVO.StepDiff stepDiff = compareStep(baseSteps.get(i), targetSteps.get(baseToTarget[i]));
            if (STATUS_CHANGED.equals(stepDiff.getStatus())) {
                diff.setChangedCount(diff.getChangedCount() + 1);
            } else {
                diff.setUnchangedCount(diff.getUnchangedCount() + 1);
            }
            stepDiffs.add(stepDiff);
        }
        stepDiffs.sort(Comparator
                .comparing(SdlcVersionDiffVO.StepDiff::getTargetStepOrder,
                        Comparator.nullsLast(Comparator.naturalOrder()))
                .thenComparing(SdlcVersionDiffVO.StepDiff::getBaseStepOrder,
                        Comparator.nullsLast(Comparator.naturalOrder())));
        diff.setSteps(stepDiffs);
        return diff;
    }

    private SdlcConfigurationSnapshot parseSnapshot(SdlcVersionDO row, long sdlcId) {
        try {
            return SdlcConfigurationSnapshot.fromJson(row.getConfigurationJson());
        } catch (Exception e) {
            LOG.error("无法解析 SDLC 版本快照 sdlcId={} versionNo={}", sdlcId, row.getVersionNo(), e);
            throw new BizException(ErrorCode.SYSTEM_ERROR, e);
        }
    }

    private Map<String, Deque<Integer>> indexByKey(List<SdlcConfigurationSnapshot.Step> steps, boolean byCode) {
        Map<String, Deque<Integer>> index = new LinkedHashMap<>();
        for (int i = 0; i < steps.size(); i++) {
            index.computeIfAbsent(stepKey(steps.get(i), byCode), k -> new ArrayDeque<>()).addLast(i);
        }
        return index;
    }

    private void matchSteps(List<SdlcConfigurationSnapshot.Step> baseSteps,
                            List<SdlcConfigurationSnapshot.Step> targetSteps,
                            Map<String, Deque<Integer>> targetIndex,
                            int[] baseToTarget, boolean[] targetMatched, boolean byCode) {
        for (int i = 0; i < baseSteps.size(); i++) {
            if (baseToTarget[i] >= 0) {
                continue;
            }
            Deque<Integer> candidates = targetIndex.get(stepKey(baseSteps.get(i), byCode));
            if (candidates == null) {
                continue;
            }
            while (!candidates.isEmpty()) {
                int candidate = candidates.pollFirst();
                if (!targetMatched[candidate]) {
                    baseToTarget[i] = candidate;
                    targetMatched[candidate] = true;
                    break;
                }
            }
        }
    }

    private String stepKey(SdlcConfigurationSnapshot.Step step, boolean byCode) {
        String code = normalizedCode(step);
        if (byCode && code != null) {
            return "code:" + code;
        }
        return "name:" + String.valueOf(step.getName());
    }

    private String normalizedCode(SdlcConfigurationSnapshot.Step step) {
        String code = step.getCode();
        return code == null || code.isBlank() ? null : code;
    }

    private SdlcVersionDiffVO.StepDiff compareStep(SdlcConfigurationSnapshot.Step base,
                                                    SdlcConfigurationSnapshot.Step target) {
        SdlcVersionDiffVO.StepDiff stepDiff = new SdlcVersionDiffVO.StepDiff();
        stepDiff.setName(target.getName() != null ? target.getName() : base.getName());
        stepDiff.setBaseStepOrder(base.getStepOrder());
        stepDiff.setTargetStepOrder(target.getStepOrder());
        stepDiff.setOrderChanged(!Objects.equals(base.getStepOrder(), target.getStepOrder()));
        List<SdlcVersionDiffVO.FieldChange> changes = stepDiff.getChanges();
        addStepChange(changes, "name", base.getName(), target.getName());
        addStepChange(changes, "kind", base.getKind(), target.getKind());
        addStepChange(changes, "instructionMd", base.getInstructionMd(), target.getInstructionMd());
        addStepChange(changes, "checklistJson", base.getChecklistJson(), target.getChecklistJson());
        addStepChange(changes, "gatePolicyJson", base.getGatePolicyJson(), target.getGatePolicyJson());
        addStepChange(changes, "required", stringify(base.getRequired()), stringify(target.getRequired()));
        addStepChange(changes, "timeoutSeconds", stringify(base.getTimeoutSeconds()), stringify(target.getTimeoutSeconds()));
        addStepChange(changes, "retryBudget", stringify(base.getRetryBudget()), stringify(target.getRetryBudget()));
        addStepChange(changes, "code", base.getCode(), target.getCode());
        addStepChange(changes, "handlerType", base.getHandlerType(), target.getHandlerType());
        addStepChange(changes, "handlerRoleRef", base.getHandlerRoleRef(), target.getHandlerRoleRef());
        addStepChange(changes, "statusOnEnterCode", base.getStatusOnEnterCode(), target.getStatusOnEnterCode());
        addStepChange(changes, "onSuccess", base.getOnSuccess(), target.getOnSuccess());
        addStepChange(changes, "onFail", base.getOnFail(), target.getOnFail());
        stepDiff.setStatus(changes.isEmpty() && !stepDiff.isOrderChanged() ? STATUS_UNCHANGED : STATUS_CHANGED);
        return stepDiff;
    }

    private void addMetaChange(SdlcVersionDiffVO diff, String field, String baseValue, String targetValue) {
        addStepChange(diff.getMetaChanges(), field, baseValue, targetValue);
    }

    private void addStepChange(List<SdlcVersionDiffVO.FieldChange> changes, String field,
                               String baseValue, String targetValue) {
        if (!Objects.equals(baseValue, targetValue)) {
            changes.add(new SdlcVersionDiffVO.FieldChange(field, baseValue, targetValue));
        }
    }

    private String stringify(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    /** Nullable: a flow whose content was never changed has no version row yet. */
    public Integer latestVersionNo(long sdlcId, long tenantId) {
        return versionDao.maxVersionNo(tenantId, sdlcId);
    }

    public void fillContentVersionNos(List<SdlcVO> vos, long tenantId) {
        if (vos.isEmpty()) {
            return;
        }
        List<Long> ids = new ArrayList<>(vos.size());
        for (SdlcVO vo : vos) {
            ids.add(vo.getId());
        }
        Map<Long, Integer> byId = new HashMap<>();
        for (SdlcVersionNoRow row : versionDao.listLatestVersionNos(tenantId, ids)) {
            byId.put(row.getSdlcId(), row.getVersionNo());
        }
        for (SdlcVO vo : vos) {
            vo.setContentVersionNo(byId.get(vo.getId()));
        }
    }

    public void deleteForSdlc(long sdlcId, long tenantId) {
        versionDao.softDeleteBySdlc(tenantId, sdlcId);
    }

    private Map<Long, String> resolveCreatorNames(List<SdlcVersionDO> rows) {
        Set<Long> ids = new HashSet<>();
        for (SdlcVersionDO row : rows) {
            if (row.getCreatorId() != null) {
                ids.add(row.getCreatorId());
            }
        }
        if (ids.isEmpty()) {
            // Rows may carry a null creator; Map.of() would throw when querying a null key.
            return new HashMap<>();
        }
        Map<Long, String> names = new HashMap<>();
        for (UserDO user : userDao.listByIdsIncludingDeleted(ids)) {
            names.put(user.getId(), displayName(user));
        }
        return names;
    }

    private String resolveCreatorName(Long creatorId) {
        if (creatorId == null) {
            return null;
        }
        UserDO user = userDao.findByIdIncludingDeleted(creatorId);
        return user == null ? null : displayName(user);
    }

    private String displayName(UserDO user) {
        if (user.getNickname() != null && !user.getNickname().isBlank()) {
            return user.getNickname();
        }
        return user.getUsername();
    }
}