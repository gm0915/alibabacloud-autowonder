package com.aliyun.autowonder.sdlc;

import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.Getter;
import lombok.Setter;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 版本快照模型：只保存语义配置，不含数据库主键/租户/审计字段，回退时据此重建步骤行。
 * 序列化按固定字段顺序输出，保证同一配置每次得到相同 JSON 与 hash。
 */
@Getter
@Setter
public class SdlcConfigurationSnapshot {

    private static final ObjectMapper JSON_MAPPER = new ObjectMapper();

    private String name;
    private String description;
    private String workType;
    private boolean stageTimingEnabled;
    private String status;
    private List<Step> steps = new ArrayList<>();

    @Getter
    @Setter
    public static class Step {
        private Integer stepOrder;
        private String name;
        private String kind;
        private String instructionMd;
        private String checklistJson;
        private String gatePolicyJson;
        private Boolean required;
        private Integer timeoutSeconds;
        private Integer retryBudget;
        private String code;
        private String handlerType;
        private String handlerRoleRef;
        private String statusOnEnterCode;
        private String onSuccess;
        private String onFail;
    }

    public static SdlcConfigurationSnapshot of(SdlcDO sdlc, List<SdlcStepDO> steps) {
        SdlcConfigurationSnapshot snapshot = new SdlcConfigurationSnapshot();
        snapshot.setName(sdlc.getName());
        snapshot.setDescription(sdlc.getDescription());
        snapshot.setWorkType(sdlc.getWorkType());
        snapshot.setStageTimingEnabled(sdlc.isStageTimingEnabled());
        snapshot.setStatus(sdlc.getStatus());
        List<SdlcStepDO> ordered = steps == null ? List.of() : steps.stream()
                .sorted(Comparator.comparing(SdlcStepDO::getStepOrder,
                        Comparator.nullsLast(Comparator.naturalOrder())))
                .toList();
        List<Step> stepSnapshots = new ArrayList<>(ordered.size());
        for (SdlcStepDO step : ordered) {
            Step s = new Step();
            s.setStepOrder(step.getStepOrder());
            s.setName(step.getName());
            s.setKind(step.getKind());
            s.setInstructionMd(step.getInstructionMd());
            s.setChecklistJson(step.getChecklistJson());
            s.setGatePolicyJson(step.getGatePolicyJson());
            s.setRequired(step.getRequired());
            s.setTimeoutSeconds(step.getTimeoutSeconds());
            s.setRetryBudget(step.getRetryBudget());
            s.setCode(step.getCode());
            s.setHandlerType(step.getHandlerType());
            s.setHandlerRoleRef(step.getHandlerRoleRef());
            s.setStatusOnEnterCode(step.getStatusOnEnterCode());
            s.setOnSuccess(step.getOnSuccess());
            s.setOnFail(step.getOnFail());
            stepSnapshots.add(s);
        }
        snapshot.setSteps(stepSnapshots);
        return snapshot;
    }

    public String toJson() {
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("name", name);
        root.put("description", description);
        root.put("workType", workType);
        root.put("stageTimingEnabled", stageTimingEnabled);
        root.put("status", status);
        List<Map<String, Object>> stepMaps = new ArrayList<>(steps == null ? 0 : steps.size());
        if (steps != null) {
            for (Step step : steps) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("stepOrder", step.getStepOrder());
                m.put("name", step.getName());
                m.put("kind", step.getKind());
                m.put("instructionMd", step.getInstructionMd());
                m.put("checklistJson", step.getChecklistJson());
                m.put("gatePolicyJson", step.getGatePolicyJson());
                m.put("required", step.getRequired());
                m.put("timeoutSeconds", step.getTimeoutSeconds());
                m.put("retryBudget", step.getRetryBudget());
                m.put("code", step.getCode());
                m.put("handlerType", step.getHandlerType());
                m.put("handlerRoleRef", step.getHandlerRoleRef());
                m.put("statusOnEnterCode", step.getStatusOnEnterCode());
                m.put("onSuccess", step.getOnSuccess());
                m.put("onFail", step.getOnFail());
                stepMaps.add(m);
            }
        }
        root.put("steps", stepMaps);
        try {
            return JSON_MAPPER.writeValueAsString(root);
        } catch (Exception impossible) {
            throw new IllegalStateException("无法序列化 SDLC 版本快照", impossible);
        }
    }

    public static SdlcConfigurationSnapshot fromJson(String json) throws Exception {
        if (json == null || json.isBlank()) {
            throw new IllegalArgumentException("SDLC 版本快照为空");
        }
        return JSON_MAPPER.readValue(json, SdlcConfigurationSnapshot.class);
    }

    public String hash() {
        return SdlcExecutionSnapshot.sha256(toJson().getBytes(StandardCharsets.UTF_8));
    }

    public List<Step> orderedSteps() {
        List<Step> ordered = new ArrayList<>(steps == null ? List.of() : steps);
        ordered.sort(Comparator.comparing(Step::getStepOrder,
                Comparator.nullsLast(Comparator.naturalOrder())));
        return ordered;
    }
}