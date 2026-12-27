package com.aliyun.autowonder.approval;

import com.fasterxml.jackson.databind.ObjectMapper;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.BiPredicate;
import java.util.function.Predicate;

/** Only durable formal handoffs and same-worker recoveries can inherit a delivery approval. */
final class ApprovalDeliveryRoute {
    record Handoff(ApprovalDao.ExecutionRoute target, ApprovalDao.ExecutionRoute source) {}
    record Chain(ApprovalDao.ExecutionRoute root, List<Handoff> handoffs) {
        Chain { handoffs = List.copyOf(handoffs); }
    }

    private static final Set<String> INTERACTIONS = Set.of(
            "COMMENT_INTERACTION", "SIDE_INTERACTION", "CANONICAL_INTERACTION", "COMMENT_REWORK");

    static Optional<Chain> resolve(ApprovalDao dao, ObjectMapper mapper, long tenantId, long workitemId,
            ApprovalDao.ExecutionRoute leaf, long grantId, String specDigest,
            Predicate<ApprovalDao.ExecutionRoute> approvedRoot,
            BiPredicate<ApprovalDao.ExecutionRoute, ApprovalDao.ExecutionRoute> sameWorkflow) {
        Set<Long> visited = new HashSet<>();
        List<Handoff> handoffs = new ArrayList<>();
        ApprovalDao.ExecutionRoute current = leaf;
        for (int depth = 0; depth < 64; depth++) {
            if (!valid(current, tenantId, workitemId) || !visited.add(current.dispatchId())) return Optional.empty();
            ApprovalDao.DispatchBinding binding = dao.findDispatchBinding(tenantId, current.dispatchId());
            if (binding != null && (binding.grantId() != grantId || !specDigest.equals(binding.specDigest()))) {
                return Optional.empty();
            }
            if (binding != null && approvedRoot.test(current)) {
                return handoffs.isEmpty() ? Optional.empty() : Optional.of(new Chain(current, handoffs));
            }
            if ("RECOVERY".equals(current.resumeMode()) && current.resumeFromDispatchId() != null) {
                ApprovalDao.ExecutionRoute parent = parent(dao, tenantId, workitemId, current,
                        current.resumeFromDispatchId());
                if (!valid(parent, tenantId, workitemId)
                        || !Objects.equals(current.agentId(), parent.agentId())
                        || !Objects.equals(current.agentVersionId(), parent.agentVersionId())
                        || !Objects.equals(current.sdlcId(), parent.sdlcId())
                        || !sameWorkflow.test(current, parent)) return Optional.empty();
                current = parent;
                continue;
            }
            Long sourceId = handoffSource(current.idempotencyKey());
            ApprovalDao.ExecutionRoute source = sourceId == null ? null
                    : parent(dao, tenantId, workitemId, current, sourceId);
            if (!valid(source, tenantId, workitemId) || !"SUCCEEDED".equals(source.status())
                    || !hasHandoffStep(mapper, source.workflowJson())) return Optional.empty();
            handoffs.add(new Handoff(current, source));
            current = source;
        }
        return Optional.empty();
    }

    private static boolean valid(ApprovalDao.ExecutionRoute row, long tenantId, long workitemId) {
        return row != null && row.dispatchId() > 0 && row.tenantId() == tenantId && row.workitemId() == workitemId
                && row.agentId() != null && row.agentVersionId() != null && row.sdlcId() != null
                && row.workflowJson() != null && row.snapshotDigest() != null && row.fencedBy() == null
                && (row.resumeMode() == null || !INTERACTIONS.contains(row.resumeMode()));
    }

    private static ApprovalDao.ExecutionRoute parent(ApprovalDao dao, long tenantId, long workitemId,
            ApprovalDao.ExecutionRoute current, long parentId) {
        return parentId > 0 && parentId < current.dispatchId()
                ? dao.findExecutionRoute(tenantId, workitemId, parentId) : null;
    }

    private static Long handoffSource(String key) {
        if (key == null || !key.matches("handoff:[1-9][0-9]*")) return null;
        try { return Long.parseLong(key.substring("handoff:".length())); }
        catch (NumberFormatException invalid) { return null; }
    }

    private static boolean hasHandoffStep(ObjectMapper mapper, String workflow) {
        try {
            for (var step : mapper.readTree(workflow).path("steps")) {
                if ("handoff".equalsIgnoreCase(step.path("kind").asText())) return true;
            }
        } catch (Exception invalid) { return false; }
        return false;
    }
}
