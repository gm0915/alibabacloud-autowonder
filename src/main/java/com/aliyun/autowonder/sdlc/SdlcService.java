package com.aliyun.autowonder.sdlc;

import com.aliyun.autowonder.common.result.PageResult;
import com.aliyun.autowonder.agent.AgentDO;
import com.aliyun.autowonder.agent.AgentDao;
import com.aliyun.autowonder.agent.AgentVersionDao;
import com.aliyun.autowonder.common.error.BizException;
import com.aliyun.autowonder.common.error.ErrorCode;

import com.aliyun.autowonder.sdlc.dto.*;
import com.aliyun.autowonder.statemachine.StatusNodeDao;
import com.aliyun.autowonder.squad.SquadAttributionService;
import com.aliyun.autowonder.workitem.WorkitemDao;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

@Service
public class SdlcService {
    @org.springframework.beans.factory.annotation.Autowired
    private com.aliyun.autowonder.dispatch.ManagedWriteGuard managedWrites;


    private static final ObjectMapper JSON_MAPPER = new ObjectMapper();

    private final SdlcDao sdlcDao;
    private final SdlcStepDao stepDao;
    private final StatusNodeDao statusNodeDao;
    private final WorkitemDao workitemDao;
    private final AgentVersionDao agentVersionDao;
    private final AgentDao agentDao;
    private final SdlcVersionService versionService;
    private SquadAttributionService squadAttributionService;

    @Autowired(required = false)
    public void setSquadAttributionService(SquadAttributionService squadAttributionService) {
        this.squadAttributionService = squadAttributionService;
    }

    public SdlcService(SdlcDao sdlcDao, SdlcStepDao stepDao,
                       StatusNodeDao statusNodeDao, WorkitemDao workitemDao,
                       AgentVersionDao agentVersionDao, AgentDao agentDao,
                       SdlcVersionService versionService) {
        this.sdlcDao = sdlcDao;
        this.stepDao = stepDao;
        this.statusNodeDao = statusNodeDao;
        this.workitemDao = workitemDao;
        this.agentVersionDao = agentVersionDao;
        this.agentDao = agentDao;
        this.versionService = versionService;
    }

    @Transactional
    public SdlcVO create(CreateSdlcRequest req, long tenantId, long userId) {
        if(managedWrites!=null) managedWrites.verifyForCommit(tenantId);
        if (req.getName() == null || req.getName().isBlank()) {
            throw new BizException(ErrorCode.SDLC_NAME_REQUIRED);
        }
        SdlcDO s = new SdlcDO();
        s.setTenantId(tenantId);
        s.setName(req.getName().trim());
        s.setDescription(req.getDescription());
        s.setWorkType(req.getWorkType());
        s.setStageTimingEnabled(req.isStageTimingEnabled());
        s.setStatus("DRAFT");
        s.setIsDefault(0);
        s.setCreatorId(userId);
        s.setVersion(0);
        sdlcDao.insert(s);
        versionService.record(s, List.of(), "CREATE", "创建流程", tenantId, userId);
        return toVO(s, List.of());
    }

    public SdlcVO get(long id) {
        SdlcDO s = sdlcDao.findById(id);
        if (s == null) {
            throw new BizException(ErrorCode.SDLC_NOT_FOUND);
        }
        List<SdlcStepDO> steps = stepDao.listBySdlc(id);
        SdlcVO vo = toVO(s, steps);
        if (s.getTenantId() != null) {
            vo.setContentVersionNo(versionService.latestVersionNo(id, s.getTenantId()));
        }
        return vo;
    }

    public List<SdlcVO> list(Long tenantId, String workType, String status, List<Long> squadIds, int page, int size) {
        int p = page < 1 ? 1 : page;
        int sz = Math.min(size < 1 ? 20 : size, 100);
        int offset = (p - 1) * sz;
        List<SdlcVO> result = new ArrayList<>();
        for (SdlcDO s : sdlcDao.list(workType, status, tenantId, squadIds, offset, sz)) {
            result.add(toVO(s, null));
        }
        fillStepCounts(result);
        versionService.fillContentVersionNos(result, tenantId);
        if (squadAttributionService != null) {
            squadAttributionService.fillSdlcSquads(tenantId, result);
        }
        return result;
    }

    public PageResult<SdlcVO> listPage(Long tenantId, String workType, String status,
                                      List<Long> squadIds, int page, int size) {
        int p = Math.max(page, 1);
        int sz = Math.min(size < 1 ? 20 : size, 100);
        List<SdlcVO> items = list(tenantId, workType, status, squadIds, p, sz);
        return new PageResult<>(items, sdlcDao.count(workType, status, tenantId, squadIds), p, sz);
    }

    /**
     * includeDetails 列表：先用一次批量查询取回本页全部流程的步骤再逐条挂载，
     * 避免调用方对每条流程再调 get_sdlc；默认 list 的轻量摘要行为保持不变。
     */
    public List<SdlcVO> listWithDetails(Long tenantId, String workType, String status,
                                        List<Long> squadIds, int page, int size) {
        List<SdlcVO> result = list(tenantId, workType, status, squadIds, page, size);
        if (result.isEmpty()) {
            return result;
        }
        List<Long> ids = new ArrayList<>(result.size());
        for (SdlcVO vo : result) {
            ids.add(vo.getId());
        }
        Map<Long, List<SdlcStepDO>> stepsById = new HashMap<>();
        for (SdlcStepDO step : stepDao.listBySdlcIds(ids)) {
            stepsById.computeIfAbsent(step.getSdlcId(), key -> new ArrayList<>()).add(step);
        }
        for (SdlcVO vo : result) {
            List<StepVO> steps = new ArrayList<>();
            for (SdlcStepDO step : stepsById.getOrDefault(vo.getId(), List.of())) {
                steps.add(toStepVO(step));
            }
            vo.setSteps(steps);
            vo.setStepCount(steps.size());
        }
        return result;
    }

    // 列表 VO 的 steps 恒为 null（不拉 MEDIUMTEXT 明细），改用一次聚合查询填 stepCount，
    // 否则前端只能按 steps 长度兜底成 0。
    private void fillStepCounts(List<SdlcVO> vos) {
        if (vos.isEmpty()) {
            return;
        }
        List<Long> ids = new ArrayList<>(vos.size());
        for (SdlcVO vo : vos) {
            ids.add(vo.getId());
        }
        Map<Long, Integer> countById = new HashMap<>();
        for (SdlcStepCount count : stepDao.countBySdlcIds(ids)) {
            countById.put(count.getSdlcId(), count.getCnt());
        }
        for (SdlcVO vo : vos) {
            // GROUP BY 不会给「无步骤」的 SDLC 产出记录，这里补 0 而不是留 null
            Integer count = countById.get(vo.getId());
            vo.setStepCount(count == null ? 0 : count);
        }
    }

    @Transactional
    public SdlcVO update(long id, UpdateSdlcRequest req, long tenantId, long userId) {
        if(managedWrites!=null) managedWrites.verifyForCommit(tenantId,com.aliyun.autowonder.dispatch.ExecutionFenceVerifier.Target.sdlc(id));
        // 版本号在流程行锁内串行分配，update 也需要行锁。
        SdlcDO s = sdlcDao.findByIdForUpdate(id, tenantId);
        if (s == null) {
            throw new BizException(ErrorCode.SDLC_NOT_FOUND);
        }
        String name = req.getName() != null ? req.getName().trim() : s.getName();
        String description = req.getDescription() != null ? req.getDescription() : s.getDescription();
        String workType = req.getWorkType() != null ? req.getWorkType() : s.getWorkType();
        boolean stageTimingEnabled = req.getStageTimingEnabled() != null
                ? req.getStageTimingEnabled() : s.isStageTimingEnabled();
        if (req.getStageTimingEnabled() != null && Objects.equals(name, s.getName())
                && Objects.equals(description, s.getDescription()) && Objects.equals(workType, s.getWorkType())) {
            requireContentEditable(s);
        } else {
            requireEditable(s);
        }
        boolean changed = !Objects.equals(name, s.getName())
                || !Objects.equals(description, s.getDescription())
                || !Objects.equals(workType, s.getWorkType())
                || stageTimingEnabled != s.isStageTimingEnabled();
        if (changed) {
            // 无实际变化不生成版本；存量流程也不应因此被补出一条 BASELINE。
            versionService.ensureBaseline(s, stepDao.listBySdlc(id), tenantId, userId);
        }
        int rows = sdlcDao.update(id, tenantId, name, description, workType,
                req.getStageTimingEnabled(), s.getVersion(), userId);
        if (rows == 0) {
            throw new BizException(ErrorCode.SDLC_VERSION_CONFLICT);
        }
        if (changed) {
            SdlcDO after = copyForSnapshot(s);
            after.setName(name);
            after.setDescription(description);
            after.setWorkType(workType);
            after.setStageTimingEnabled(stageTimingEnabled);
            versionService.record(after, stepDao.listBySdlc(id), "UPDATE_INFO",
                    describeInfoChanges(s, name, description, workType, stageTimingEnabled), tenantId, userId);
        }
        return get(id);
    }

    private String describeInfoChanges(SdlcDO before, String name, String description,
                                       String workType, boolean stageTimingEnabled) {
        List<String> changed = new ArrayList<>();
        if (!Objects.equals(name, before.getName())) changed.add("流程名称");
        if (!Objects.equals(description, before.getDescription())) changed.add("描述");
        if (!Objects.equals(workType, before.getWorkType())) changed.add("工单类型");
        if (stageTimingEnabled != before.isStageTimingEnabled()) changed.add("阶段耗时");
        if (changed.isEmpty()) return "更新流程信息";
        return "更新流程信息：" + String.join("、", changed.subList(0, Math.min(3, changed.size())));
    }

    private SdlcDO copyForSnapshot(SdlcDO source) {
        SdlcDO copy = new SdlcDO();
        copy.setId(source.getId());
        copy.setTenantId(source.getTenantId());
        copy.setName(source.getName());
        copy.setDescription(source.getDescription());
        copy.setWorkType(source.getWorkType());
        copy.setStageTimingEnabled(source.isStageTimingEnabled());
        copy.setStatus(source.getStatus());
        copy.setIsDefault(source.getIsDefault());
        copy.setEntryStepId(source.getEntryStepId());
        copy.setVersion(source.getVersion());
        copy.setGmtCreate(source.getGmtCreate());
        copy.setCreatorId(source.getCreatorId());
        return copy;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void delete(long id, long tenantId, long userId) {
        if(managedWrites!=null) managedWrites.verifyForCommit(tenantId,com.aliyun.autowonder.dispatch.ExecutionFenceVerifier.Target.sdlc(id));
        SdlcDO s = sdlcDao.findByIdForUpdate(id, tenantId);
        if (s == null) {
            throw new BizException(ErrorCode.SDLC_NOT_FOUND);
        }
        long workitemCount = workitemDao.countBySdlcId(id);
        List<Long> agentIds = agentVersionDao.listAgentIdsBySdlcId(id);
        if (workitemCount > 0 || !agentIds.isEmpty()) {
            List<Long> workitemIds = workitemCount > 0
                    ? workitemDao.listIdsBySdlcId(id, 5) : List.of();
            throw buildInUseException(workitemCount, workitemIds, agentIds);
        }
        int rows = sdlcDao.softDelete(id, tenantId, s.getVersion(), userId);
        if (rows == 0) {
            throw new BizException(ErrorCode.SDLC_VERSION_CONFLICT);
        }
        stepDao.deleteAllForDeletedParent(id, tenantId);
        versionService.deleteForSdlc(id, tenantId);
    }

    private BizException buildInUseException(long workitemCount, List<Long> workitemIds, List<Long> agentIds) {
        List<String> refs = new ArrayList<>();
        String workitemSample = workitemIds.stream().map(id -> "#" + id).collect(java.util.stream.Collectors.joining(", "));
        String agentReferences = null;
        if (workitemCount > 0) {
            StringBuilder part = new StringBuilder("工单 ").append(workitemCount).append(" 个");
            if (!workitemIds.isEmpty()) {
                part.append("(");
                for (int i = 0; i < workitemIds.size(); i++) {
                    if (i > 0) {
                        part.append(", ");
                    }
                    part.append("#").append(workitemIds.get(i));
                }
                if (workitemCount > workitemIds.size()) {
                    part.append(" 等");
                }
                part.append(")");
            }
            refs.add(part.toString());
        }
        if (!agentIds.isEmpty()) {
            List<String> names = new ArrayList<>();
            for (Long agentId : agentIds) {
                AgentDO agent = agentDao.findById(agentId);
                if (agent != null && agent.getName() != null && !agent.getName().isBlank()) {
                    names.add(agent.getName() + "(ID:" + agentId + ")");
                } else {
                    names.add("ID:" + agentId);
                }
            }
            agentReferences = String.join(", ", names);
            refs.add("数字员工 " + agentIds.size() + " 个(" + agentReferences + ")");
        }
        String diagnostic = ErrorCode.SDLC_DELETE_IN_USE.getMessage()
                + ": 引用源: " + String.join("; ", refs) + "。请先解除上述引用后再删除。";
        if (workitemCount == 0) {
            return BizException.keyed(ErrorCode.SDLC_DELETE_IN_USE, "sdlc.delete_in_use.agents",
                    new Object[]{String.valueOf(agentIds.size()), agentReferences}, diagnostic);
        }
        String key = agentIds.isEmpty() ? "sdlc.delete_in_use.workitems" : "sdlc.delete_in_use.combined";
        if (!workitemIds.isEmpty()) key += workitemCount > workitemIds.size() ? ".more" : ".sample";
        return BizException.keyed(ErrorCode.SDLC_DELETE_IN_USE, key,
                new Object[]{String.valueOf(workitemCount), workitemSample,
                        String.valueOf(agentIds.size()), agentReferences}, diagnostic);
    }

    // The parent row serializes this flow. Avoid RR empty-range gap locks between unrelated flows.
    // Enclosing MCP and harness creation transactions must use the same isolation level.
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public StepVO addStep(long sdlcId, CreateStepRequest req, long tenantId, long userId) {
        if(managedWrites!=null) managedWrites.verifyForCommit(tenantId,com.aliyun.autowonder.dispatch.ExecutionFenceVerifier.Target.sdlc(sdlcId));
        SdlcDO s = sdlcDao.findByIdForUpdate(sdlcId, tenantId);
        if (s == null) {
            throw new BizException(ErrorCode.SDLC_NOT_FOUND);
        }
        requireEditable(s);
        String checklistJson = normalizeJson(req.getChecklistJson());
        String gatePolicyJson = normalizeJson(req.getGatePolicyJson());
        requireValidJson("checklistJson", checklistJson);
        ChecklistDefinitionValidator.validate(checklistJson);
        requireValidJson("gatePolicyJson", gatePolicyJson);
        versionService.ensureBaseline(s, stepDao.listBySdlcForUpdate(sdlcId, tenantId), tenantId, userId);
        SdlcStepDO step = new SdlcStepDO();
        step.setTenantId(tenantId);
        step.setSdlcId(sdlcId);
        Integer requestedOrder = req.getStepOrder();
        step.setStepOrder(requestedOrder != null && requestedOrder > 0
                ? requestedOrder : nextStepOrder(sdlcId, tenantId));
        step.setName(req.getName());
        step.setKind(req.getKind());
        step.setInstructionMd(req.getInstructionMd());
        step.setChecklistJson(checklistJson);
        step.setGatePolicyJson(gatePolicyJson);
        step.setRequired(req.getRequired() == null ? Boolean.TRUE : req.getRequired());
        step.setTimeoutSeconds(req.getTimeoutSeconds());
        step.setRetryBudget(req.getRetryBudget());
        step.setCode(req.getCode());
        step.setHandlerType(req.getHandlerType());
        step.setHandlerRoleRef(req.getHandlerRoleRef());
        step.setStatusOnEnterCode(req.getStatusOnEnterCode());
        step.setOnSuccess(req.getOnSuccess());
        step.setOnFail(req.getOnFail());
        step.setCreatorId(userId);
        insertStepWithOrderRetry(step, sdlcId, tenantId);
        versionService.record(s, stepDao.listBySdlc(sdlcId), "ADD_STEP",
                "新增步骤「" + step.getName() + "」", tenantId, userId);
        return toStepVO(step);
    }

    /**
     * 唯一键冲突（并发新增或历史软删除占位）时重新计算序号重试，避免直接暴露系统内部错误。
     */
    private void insertStepWithOrderRetry(SdlcStepDO step, long sdlcId, long tenantId) {
        int maxAttempts = 3;
        for (int attempt = 1; ; attempt++) {
            try {
                stepDao.insert(step);
                return;
            } catch (DuplicateKeyException e) {
                if (attempt >= maxAttempts) {
                    throw new BizException(ErrorCode.SDLC_STEP_ORDER_DUPLICATE);
                }
                step.setStepOrder(nextStepOrder(sdlcId, tenantId));
            }
        }
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public StepVO updateStep(long sdlcId, long stepId, UpdateStepRequest req, long tenantId, long userId) {
        if(managedWrites!=null) managedWrites.verifyForCommit(tenantId,com.aliyun.autowonder.dispatch.ExecutionFenceVerifier.Target.sdlc(sdlcId));
        // 版本号在流程行锁内串行分配，步骤内容编辑同样需要行锁。
        SdlcDO s = sdlcDao.findByIdForUpdate(sdlcId, tenantId);
        if (s == null) {
            throw new BizException(ErrorCode.SDLC_NOT_FOUND);
        }
        requireContentEditable(s);
        SdlcStepDO step = stepDao.findById(stepId);
        if (step == null || step.getSdlcId() != sdlcId) {
            throw new BizException(ErrorCode.SDLC_STEP_NOT_FOUND);
        }
        String checklistJson = normalizeJson(req.getChecklistJson() != null ? req.getChecklistJson() : step.getChecklistJson());
        String gatePolicyJson = normalizeJson(req.getGatePolicyJson() != null ? req.getGatePolicyJson() : step.getGatePolicyJson());
        requireValidJson("checklistJson", checklistJson);
        ChecklistDefinitionValidator.validate(checklistJson);
        requireValidJson("gatePolicyJson", gatePolicyJson);
        versionService.ensureBaseline(s, stepDao.listBySdlcForUpdate(sdlcId, tenantId), tenantId, userId);
        // 读出原行后按「请求是否携带」逐字段覆盖再整行写回：未携带的字段保留原值而不是被写成 NULL
        if (req.getName() != null) {
            step.setName(req.getName());
        }
        if (req.getKind() != null) {
            step.setKind(req.getKind());
        }
        if (req.getCode() != null) {
            step.setCode(req.getCode());
        }
        if (req.getHandlerType() != null) {
            step.setHandlerType(req.getHandlerType());
        }
        if (req.getRequired() != null) {
            step.setRequired(req.getRequired());
        }
        // timeoutSeconds/retryBudget 支持显式 null 恢复未配置，请求体未携带时保持原值
        if (req.isTimeoutSecondsPresent()) {
            step.setTimeoutSeconds(req.getTimeoutSeconds());
        }
        if (req.isRetryBudgetPresent()) {
            step.setRetryBudget(req.getRetryBudget());
        }
        step.setInstructionMd(mergeNullableText(req.getInstructionMd(), step.getInstructionMd()));
        step.setHandlerRoleRef(mergeNullableText(req.getHandlerRoleRef(), step.getHandlerRoleRef()));
        step.setStatusOnEnterCode(mergeNullableText(req.getStatusOnEnterCode(), step.getStatusOnEnterCode()));
        step.setOnSuccess(mergeNullableText(req.getOnSuccess(), step.getOnSuccess()));
        step.setOnFail(mergeNullableText(req.getOnFail(), step.getOnFail()));
        step.setChecklistJson(checklistJson);
        step.setGatePolicyJson(gatePolicyJson);
        step.setTenantId(tenantId);
        step.setModifierId(userId);
        stepDao.update(step);
        SdlcStepDO updated = stepDao.findById(stepId);
        SdlcStepDO effective = updated != null ? updated : step;
        versionService.record(s, stepDao.listBySdlc(sdlcId), "UPDATE_STEP",
                "修改步骤「" + effective.getName() + "」", tenantId, userId);
        return toStepVO(effective);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void deleteStep(long sdlcId, long stepId, long tenantId, long userId) {
        if(managedWrites!=null) managedWrites.verifyForCommit(tenantId,com.aliyun.autowonder.dispatch.ExecutionFenceVerifier.Target.sdlc(sdlcId));
        SdlcDO s = sdlcDao.findByIdForUpdate(sdlcId, tenantId);
        if (s == null) {
            throw new BizException(ErrorCode.SDLC_NOT_FOUND);
        }
        requireEditable(s);
        List<SdlcStepDO> live = stepDao.listBySdlcForUpdate(sdlcId, tenantId);
        SdlcStepDO target = live.stream().filter(step -> step.getId() == stepId).findFirst()
                .orElseThrow(() -> new BizException(ErrorCode.SDLC_STEP_NOT_FOUND));
        versionService.ensureBaseline(s, live, tenantId, userId);
        int order = new SdlcStepOrderAllocator(stepDao).allocate(sdlcId, tenantId, 1).get(0);
        requireStepWrite(stepDao.softDelete(stepId, tenantId, sdlcId, order, userId));
        renumberSteps(live.stream().filter(step -> step.getId() != stepId).toList(), sdlcId, tenantId, userId);
        versionService.record(s, stepDao.listBySdlc(sdlcId), "DELETE_STEP",
                "删除步骤「" + target.getName() + "」", tenantId, userId);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void reorderSteps(long sdlcId, ReorderRequest req, long tenantId, long userId) {
        if(managedWrites!=null) managedWrites.verifyForCommit(tenantId,com.aliyun.autowonder.dispatch.ExecutionFenceVerifier.Target.sdlc(sdlcId));
        SdlcDO s = sdlcDao.findByIdForUpdate(sdlcId, tenantId);
        if (s == null) {
            throw new BizException(ErrorCode.SDLC_NOT_FOUND);
        }
        requireEditable(s);
        List<Long> ids = req.getStepIds();
        if (ids == null || ids.isEmpty()) {
            return;
        }
        List<SdlcStepDO> live = stepDao.listBySdlcForUpdate(sdlcId, tenantId);
        Set<Long> validIds = new HashSet<>();
        for (SdlcStepDO step : live) validIds.add(step.getId());
        if (ids.size() != live.size() || !validIds.equals(new HashSet<>(ids))) {
            throw new BizException(ErrorCode.SDLC_STEP_NOT_FOUND);
        }
        versionService.ensureBaseline(s, live, tenantId, userId);
        List<Integer> temporaryOrders = new SdlcStepOrderAllocator(stepDao).allocate(sdlcId, tenantId, ids.size());
        for (int i = 0; i < ids.size(); i++) {
            requireStepWrite(stepDao.updateOrder(ids.get(i), tenantId, sdlcId, temporaryOrders.get(i), userId));
        }
        for (int i = 0; i < ids.size(); i++) {
            requireStepWrite(stepDao.updateOrder(ids.get(i), tenantId, sdlcId, i + 1, userId));
        }
        versionService.record(s, stepDao.listBySdlc(sdlcId), "REORDER_STEPS", "调整步骤顺序", tenantId, userId);
    }

    @Transactional
    public SdlcVO enable(long id, Long statusTemplateId, long tenantId, long userId) {
        if(managedWrites!=null) managedWrites.verifyForCommit(tenantId,com.aliyun.autowonder.dispatch.ExecutionFenceVerifier.Target.sdlc(id));
        // 版本号在流程行锁内串行分配，启停同样需要行锁。
        SdlcDO s = sdlcDao.findByIdForUpdate(id, tenantId);
        if (s == null) {
            throw new BizException(ErrorCode.SDLC_NOT_FOUND);
        }
        if ("ENABLED".equals(s.getStatus())) {
            throw new BizException(ErrorCode.SDLC_ALREADY_ENABLED);
        }
        List<SdlcStepDO> steps = stepDao.listBySdlc(id);
        if (steps.isEmpty()) {
            throw new BizException(ErrorCode.SDLC_ENABLE_NO_STEPS);
        }
        versionService.ensureBaseline(s, steps, tenantId, userId);
        Long entryStepId = steps.get(0).getId();
        int rows = sdlcDao.updateStatus(id, tenantId, "ENABLED", entryStepId, s.getVersion(), userId);
        if (rows == 0) {
            throw new BizException(ErrorCode.SDLC_VERSION_CONFLICT);
        }
        SdlcDO after = copyForSnapshot(s);
        after.setStatus("ENABLED");
        after.setEntryStepId(entryStepId);
        versionService.record(after, steps, "ENABLE", "启用流程", tenantId, userId);
        return get(id);
    }

    @Transactional
    public void disable(long id, long tenantId, long userId) {
        if(managedWrites!=null) managedWrites.verifyForCommit(tenantId,com.aliyun.autowonder.dispatch.ExecutionFenceVerifier.Target.sdlc(id));
        // Row lock makes disable the linearization peer of dispatch admission: whichever
        // transaction commits first decides whether an in-flight attempt may be sent.
        SdlcDO s = sdlcDao.findByIdForUpdate(id, tenantId);
        if (s == null) {
            throw new BizException(ErrorCode.SDLC_NOT_FOUND);
        }
        if (!"ENABLED".equals(s.getStatus())) {
            throw new BizException(ErrorCode.SDLC_NOT_ENABLED);
        }
        versionService.ensureBaseline(s, stepDao.listBySdlc(id), tenantId, userId);
        int rows = sdlcDao.updateStatus(id, tenantId, "DISABLED", null, s.getVersion(), userId);
        if (rows == 0) {
            throw new BizException(ErrorCode.SDLC_VERSION_CONFLICT);
        }
        SdlcDO after = copyForSnapshot(s);
        after.setStatus("DISABLED");
        after.setEntryStepId(null);
        versionService.record(after, stepDao.listBySdlc(id), "DISABLE", "停用流程", tenantId, userId);
    }

    /** 导出当前生效配置；不含数据库主键与审计字段，可在另一空间导入还原。 */
    public SdlcExportVO exportConfiguration(long id, long tenantId) {
        SdlcDO s = sdlcDao.findById(id);
        if (s == null || s.getTenantId() == null || s.getTenantId() != tenantId) {
            throw new BizException(ErrorCode.SDLC_NOT_FOUND);
        }
        SdlcExportVO export = new SdlcExportVO();
        export.setConfiguration(SdlcConfigurationSnapshot.of(s, stepDao.listBySdlc(id)));
        return export;
    }

    /**
     * 从导出 JSON 在当前空间创建一条新的草稿流程。导入只还原配置内容（名称/描述/工单类型/
     * 步骤），不恢复启停状态、入口步骤或版本历史，避免把来源空间的运行状态一并带入。
     */
    @Transactional
    public SdlcVO importSdlc(ImportSdlcRequest req, long tenantId, long userId) {
        if (managedWrites != null) managedWrites.verifyForCommit(tenantId);
        if (req == null || req.getConfiguration() == null) {
            throw BizException.keyed(ErrorCode.PARAM_INVALID, "sdlc.import.configuration_required",
                    null, "import payload missing configuration");
        }
        if (!SdlcExportVO.FORMAT.equals(req.getFormat())
                || req.getFormatVersion() == null
                || req.getFormatVersion() != SdlcExportVO.FORMAT_VERSION) {
            throw BizException.keyed(ErrorCode.PARAM_INVALID, "sdlc.import.format_unsupported",
                    new Object[]{SdlcExportVO.FORMAT, String.valueOf(SdlcExportVO.FORMAT_VERSION)},
                    "unsupported import format: " + req.getFormat() + " v" + req.getFormatVersion());
        }
        SdlcConfigurationSnapshot configuration = req.getConfiguration();
        String name = configuration.getName() == null ? null : configuration.getName().trim();
        if (name == null || name.isBlank()) {
            throw new BizException(ErrorCode.SDLC_NAME_REQUIRED);
        }
        List<SdlcConfigurationSnapshot.Step> snapshotSteps = configuration.orderedSteps();
        for (int i = 0; i < snapshotSteps.size(); i++) {
            SdlcConfigurationSnapshot.Step step = snapshotSteps.get(i);
            if (step.getName() == null || step.getName().isBlank()) {
                throw BizException.keyed(ErrorCode.PARAM_INVALID, "sdlc.import.step_name_required",
                        new Object[]{String.valueOf(i + 1)}, "step " + (i + 1) + " missing name");
            }
            step.setChecklistJson(normalizeJson(step.getChecklistJson()));
            step.setGatePolicyJson(normalizeJson(step.getGatePolicyJson()));
            requireValidJson("checklistJson", step.getChecklistJson());
            ChecklistDefinitionValidator.validate(step.getChecklistJson());
            requireValidJson("gatePolicyJson", step.getGatePolicyJson());
        }
        SdlcDO s = new SdlcDO();
        s.setTenantId(tenantId);
        s.setName(name);
        s.setDescription(configuration.getDescription());
        s.setWorkType(configuration.getWorkType());
        s.setStageTimingEnabled(configuration.isStageTimingEnabled());
        s.setStatus("DRAFT");
        s.setIsDefault(0);
        s.setCreatorId(userId);
        s.setVersion(0);
        sdlcDao.insert(s);
        int order = 1;
        for (SdlcConfigurationSnapshot.Step snapshotStep : snapshotSteps) {
            insertStepWithOrderRetry(fromSnapshotStep(s.getId(), tenantId, order++, snapshotStep, userId),
                    s.getId(), tenantId);
        }
        versionService.record(s, stepDao.listBySdlc(s.getId()), "CREATE", "导入流程", tenantId, userId);
        return get(s.getId());
    }

    /**
     * 用目标版本快照覆盖当前配置：基础信息、全部步骤与入口步骤；状态保持不变，
     * 并强制追加一条 ROLLBACK 版本记录，便于再次回退。
     */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public SdlcVO rollback(long id, Integer versionNo, long tenantId, long userId) {
        if (versionNo == null) {
            throw new BizException(ErrorCode.PARAM_INVALID);
        }
        SdlcDO s = sdlcDao.findByIdForUpdate(id, tenantId);
        if (s == null) {
            throw new BizException(ErrorCode.SDLC_NOT_FOUND);
        }
        SdlcVersionDO target = versionService.requireVersion(id, versionNo, tenantId);
        SdlcConfigurationSnapshot snapshot;
        try {
            snapshot = SdlcConfigurationSnapshot.fromJson(target.getConfigurationJson());
        } catch (Exception e) {
            throw new BizException(ErrorCode.SYSTEM_ERROR, e);
        }
        List<SdlcConfigurationSnapshot.Step> snapshotSteps = snapshot.orderedSteps();
        boolean enabled = "ENABLED".equals(s.getStatus());
        if (enabled && snapshotSteps.isEmpty()) {
            throw new BizException(ErrorCode.SDLC_ROLLBACK_NO_STEPS);
        }
        List<SdlcStepDO> live = stepDao.listBySdlcForUpdate(id, tenantId);
        if (!live.isEmpty()) {
            List<Integer> temporaryOrders = new SdlcStepOrderAllocator(stepDao).allocate(id, tenantId, live.size());
            for (int i = 0; i < live.size(); i++) {
                requireStepWrite(stepDao.softDelete(live.get(i).getId(), tenantId, id, temporaryOrders.get(i), userId));
            }
        }
        List<SdlcStepDO> rebuilt = new ArrayList<>(snapshotSteps.size());
        int order = 1;
        for (SdlcConfigurationSnapshot.Step snapshotStep : snapshotSteps) {
            SdlcStepDO step = fromSnapshotStep(id, tenantId, order++, snapshotStep, userId);
            insertStepWithOrderRetry(step, id, tenantId);
            rebuilt.add(step);
        }
        // 回退不改变启停状态：仅启用中的流程把入口步骤指向重建后的首步。
        Long entryStepId = enabled
                ? (rebuilt.isEmpty() ? null : rebuilt.get(0).getId()) : s.getEntryStepId();
        int rows = sdlcDao.updateContentAndEntry(id, tenantId, snapshot.getName(), snapshot.getDescription(),
                snapshot.getWorkType(), snapshot.isStageTimingEnabled(), entryStepId, s.getVersion(), userId);
        if (rows == 0) {
            throw new BizException(ErrorCode.SDLC_VERSION_CONFLICT);
        }
        SdlcDO after = copyForSnapshot(s);
        after.setName(snapshot.getName());
        after.setDescription(snapshot.getDescription());
        after.setWorkType(snapshot.getWorkType());
        after.setStageTimingEnabled(snapshot.isStageTimingEnabled());
        // 回退是显式动作：即使内容与最新版本一致也强制留下记录。
        versionService.record(after, rebuilt, "ROLLBACK", "回退到 v" + versionNo, tenantId, userId, true);
        return get(id);
    }

    private SdlcStepDO fromSnapshotStep(long sdlcId, long tenantId, int order,
                                        SdlcConfigurationSnapshot.Step snapshotStep, long userId) {
        SdlcStepDO step = new SdlcStepDO();
        step.setTenantId(tenantId);
        step.setSdlcId(sdlcId);
        step.setStepOrder(order);
        step.setName(snapshotStep.getName());
        step.setKind(snapshotStep.getKind());
        step.setInstructionMd(snapshotStep.getInstructionMd());
        step.setChecklistJson(snapshotStep.getChecklistJson());
        step.setGatePolicyJson(snapshotStep.getGatePolicyJson());
        step.setRequired(snapshotStep.getRequired() == null ? Boolean.TRUE : snapshotStep.getRequired());
        step.setTimeoutSeconds(snapshotStep.getTimeoutSeconds());
        step.setRetryBudget(snapshotStep.getRetryBudget());
        step.setCode(snapshotStep.getCode());
        step.setHandlerType(snapshotStep.getHandlerType());
        step.setHandlerRoleRef(snapshotStep.getHandlerRoleRef());
        step.setStatusOnEnterCode(snapshotStep.getStatusOnEnterCode());
        step.setOnSuccess(snapshotStep.getOnSuccess());
        step.setOnFail(snapshotStep.getOnFail());
        step.setCreatorId(userId);
        return step;
    }

    private void requireEditable(SdlcDO sdlc) {
        if (!"DRAFT".equals(sdlc.getStatus())
                && !"DISABLED".equals(sdlc.getStatus())
                && !"ENABLED".equals(sdlc.getStatus())) {
            throw new BizException(ErrorCode.SDLC_NOT_DRAFT);
        }
    }

    // 步骤内容级编辑（instructionMd/checklistJson/gatePolicyJson 等）不改变流程结构，
    // 相比 requireEditable 额外放行 ACTIVE 流程，与结构变更（增删步骤、调整顺序）区分开。
    private void requireContentEditable(SdlcDO sdlc) {
        if (!"DRAFT".equals(sdlc.getStatus())
                && !"DISABLED".equals(sdlc.getStatus())
                && !"ENABLED".equals(sdlc.getStatus())
                && !"ACTIVE".equals(sdlc.getStatus())) {
            throw new BizException(ErrorCode.SDLC_NOT_DRAFT);
        }
    }

    // MySQL JSON 列不接受空串写入（ERROR 3140），空白输入归一化为 null，
    // 既实现「清空字段」语义，又避免 DataIntegrityViolation 被映射为误导性 409。
    private String normalizeJson(String value) {
        return value == null || value.isBlank() ? null : value;
    }

    // 可空文本列的 PATCH 语义：请求未携带(null)保留原值，显式空白串视为清空，
    // 与 normalizeJson 对 JSON 列「空串即清空」的既有约定一致。
    private String mergeNullableText(String incoming, String current) {
        if (incoming == null) {
            return current;
        }
        return incoming.isBlank() ? null : incoming;
    }

    // sdlc_step 的 checklist_json/gate_policy_json 是 MySQL JSON 列，
    // 非法 JSON 写入会触发 DataIntegrityViolation 并被映射为误导性的 409「数据冲突」，
    // 因此在写库前做语法校验并以参数错误（400）快速失败。
    private void requireValidJson(String field, String value) {
        if (value == null || value.isBlank()) {
            return;
        }
        try {
            var node = JSON_MAPPER.readTree(value);
            if ("gatePolicyJson".equals(field) && (!node.isObject()
                    || node.has("humanApprovalRequired") && !node.get("humanApprovalRequired").isBoolean()
                    || node.has("askWhenUnclear") && !node.get("askWhenUnclear").isBoolean())) {
                throw BizException.keyed(ErrorCode.PARAM_INVALID, "sdlc.human_gate_policy_invalid", null, "gatePolicyJson 必须是对象，humanApprovalRequired 和 askWhenUnclear 必须是布尔值");
            }
            if ("gatePolicyJson".equals(field) && node.has("humanApprovers")) {
                var approvers = node.get("humanApprovers");
                if (!approvers.isObject()
                        || approvers.has("includeCreator") && !approvers.get("includeCreator").isBoolean()
                        || approvers.has("userIds") && !approvers.get("userIds").isArray()
                        || approvers.has("identityTags") && !approvers.get("identityTags").isArray()) {
                    throw BizException.keyed(ErrorCode.PARAM_INVALID, "sdlc.human_approvers_invalid", null, "humanApprovers 需要 includeCreator 布尔值、userIds 和 identityTags 数组");
                }
                for (var id : approvers.path("userIds")) {
                    if (!id.isIntegralNumber() || !id.canConvertToLong() || id.asLong() <= 0) throw BizException.keyed(ErrorCode.PARAM_INVALID, "sdlc.approver_id_invalid", null, "审批人 ID 必须为正整数");
                }
                for (var tag : approvers.path("identityTags")) {
                    if (!tag.isTextual() || tag.asText().isBlank() || tag.asText().length() > 32) throw BizException.keyed(ErrorCode.PARAM_INVALID, "sdlc.approver_tag_invalid", null, "审批身份标签必须为 1 至 32 字的文本");
                }
                if (!approvers.path("includeCreator").asBoolean() && approvers.path("userIds").isEmpty() && approvers.path("identityTags").isEmpty()) {
                    throw BizException.keyed(ErrorCode.PARAM_INVALID, "sdlc.approver_selection_required", null, "请至少选择一位审批人、身份标签或工单创建人");
                }
            }
        } catch (JsonProcessingException e) {
            throw BizException.keyed(ErrorCode.PARAM_INVALID,
                    "sdlc.json_invalid", new Object[]{field}, field + " 不是合法的 JSON");
        }
    }

    private void renumberSteps(List<SdlcStepDO> remaining, long sdlcId, long tenantId, long userId) {
        for (int i = 0; i < remaining.size(); i++) {
            if (remaining.get(i).getStepOrder() != i + 1) {
                requireStepWrite(stepDao.updateOrder(remaining.get(i).getId(), tenantId, sdlcId, i + 1, userId));
            }
        }
    }

    private int nextStepOrder(long sdlcId, long tenantId) {
        List<SdlcStepDO> steps = stepDao.listBySdlcForUpdate(sdlcId, tenantId);
        long max = 0;
        for (SdlcStepDO st : steps) {
            if (st.getStepOrder() != null && st.getStepOrder() > max) {
                max = st.getStepOrder();
            }
        }
        if (max >= Integer.MAX_VALUE) throw new BizException(ErrorCode.SDLC_STEP_ORDER_EXHAUSTED);
        return (int) (max + 1L);
    }

    private void requireStepWrite(int rows) {
        if (rows != 1) throw new BizException(ErrorCode.SDLC_STEP_NOT_FOUND);
    }

    SdlcVO toVO(SdlcDO s, List<SdlcStepDO> steps) {
        SdlcVO vo = new SdlcVO();
        vo.setId(s.getId());
        vo.setName(s.getName());
        vo.setDescription(s.getDescription());
        vo.setWorkType(s.getWorkType());
        vo.setStageTimingEnabled(s.isStageTimingEnabled());
        vo.setStatus(s.getStatus());
        vo.setIsDefault(s.getIsDefault());
        vo.setEntryStepId(s.getEntryStepId());
        vo.setVersion(s.getVersion());
        vo.setGmtCreate(s.getGmtCreate());
        if (steps != null) {
            List<StepVO> svos = new ArrayList<>();
            for (SdlcStepDO st : steps) {
                svos.add(toStepVO(st));
            }
            vo.setSteps(svos);
            vo.setStepCount(svos.size());
        }
        return vo;
    }

    StepVO toStepVO(SdlcStepDO st) {
        StepVO v = new StepVO();
        v.setId(st.getId());
        v.setSdlcId(st.getSdlcId());
        v.setStepOrder(st.getStepOrder());
        v.setName(st.getName());
        v.setKind(st.getKind());
        v.setInstructionMd(st.getInstructionMd());
        v.setChecklistJson(st.getChecklistJson());
        v.setGatePolicyJson(st.getGatePolicyJson());
        v.setRequired(st.getRequired() == null ? Boolean.TRUE : st.getRequired());
        v.setTimeoutSeconds(st.getTimeoutSeconds());
        v.setRetryBudget(st.getRetryBudget());
        v.setCode(st.getCode());
        v.setHandlerType(st.getHandlerType());
        v.setHandlerRoleRef(st.getHandlerRoleRef());
        v.setStatusOnEnterCode(st.getStatusOnEnterCode());
        v.setOnSuccess(st.getOnSuccess());
        v.setOnFail(st.getOnFail());
        return v;
    }
}
