package com.aliyun.autowonder.approval;

import java.util.*;

/**
 * Deterministic approval semantics shared by policy validation and round tallying:
 * group rules (ANY / N_OF_M / ALL), required participants, rejection, and cross-group AND.
 */
public final class ApprovalRules {

    public enum RuleType { ANY, N_OF_M, ALL }

    public static final String DECISION_APPROVE = "APPROVE";
    public static final String DECISION_REJECT = "REJECT";
    public static final String DECISION_CHANGES_REQUESTED = "CHANGES_REQUESTED";
    public static final String MODULE_GROUP_PREFIX = "MODULE:";
    public static final String PROTECTED_GROUP_PREFIX = "PROTECTED:";

    public record GroupRule(String groupKey, RuleType ruleType, int threshold, Long requiredUserId) {}

    public record GroupVote(String groupKey, long voterId, String decision) {}

    public record GroupOutcome(String groupKey, boolean passed, boolean rejected, int approvals, int required, String reason) {}

    public record RoundOutcome(boolean passed, boolean rejected, List<GroupOutcome> groups) {}

    private ApprovalRules() {}

    public static RuleType parseRuleType(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new IllegalArgumentException("rule type is required");
        }
        try {
            return RuleType.valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException invalid) {
            throw new IllegalArgumentException("unsupported rule type: " + raw);
        }
    }

    public static int requiredApprovals(RuleType type, int threshold, int memberCount) {
        if (memberCount <= 0) {
            return 0;
        }
        return switch (type) {
            case ANY -> 1;
            case ALL -> memberCount;
            case N_OF_M -> Math.max(threshold, 1);
        };
    }

    public static RoundOutcome evaluateRound(Collection<GroupRule> groups,
            Map<String, List<Long>> membersByGroup, List<GroupVote> votes) {
        if (groups == null || groups.isEmpty()) {
            return new RoundOutcome(false, false, List.of());
        }
        List<GroupOutcome> outcomes = new ArrayList<>();
        for (GroupRule group : groups) {
            outcomes.add(evaluateGroup(group, membersByGroup.getOrDefault(group.groupKey(), List.of()), votes));
        }
        boolean rejected = outcomes.stream().anyMatch(GroupOutcome::rejected);
        boolean passed = !rejected && outcomes.stream().allMatch(GroupOutcome::passed);
        return new RoundOutcome(passed, rejected, List.copyOf(outcomes));
    }

    public static GroupOutcome evaluateGroup(GroupRule rule, List<Long> members, List<GroupVote> votes) {
        Set<Long> memberSet = new LinkedHashSet<>();
        for (Long member : members) {
            if (member != null) {
                memberSet.add(member);
            }
        }
        if (memberSet.isEmpty()) {
            return new GroupOutcome(rule.groupKey(), false, false, 0, 0, "NO_ELIGIBLE_MEMBER");
        }
        Map<Long, String> decisions = new HashMap<>();
        for (GroupVote vote : votes) {
            if (rule.groupKey().equals(vote.groupKey()) && memberSet.contains(vote.voterId())) {
                decisions.put(vote.voterId(), vote.decision());
            }
        }
        boolean rejected = decisions.values().stream()
                .anyMatch(decision -> !DECISION_APPROVE.equals(decision));
        Set<Long> approvers = new LinkedHashSet<>();
        decisions.forEach((voter, decision) -> {
            if (DECISION_APPROVE.equals(decision)) {
                approvers.add(voter);
            }
        });
        int required = requiredApprovals(rule.ruleType(), rule.threshold(), memberSet.size());
        boolean requiredApproved = rule.requiredUserId() == null || approvers.contains(rule.requiredUserId());
        boolean passed = !rejected && approvers.size() >= required && requiredApproved;
        String reason;
        if (rejected) {
            reason = "REJECTED";
        } else if (approvers.size() < required) {
            reason = "VOTES_MISSING";
        } else if (!requiredApproved) {
            reason = "REQUIRED_PARTICIPANT_PENDING";
        } else {
            reason = null;
        }
        return new GroupOutcome(rule.groupKey(), passed, rejected, approvers.size(), required, reason);
    }

    /**
     * Resolves which approval groups a round must satisfy. Every hit module keeps its group;
     * a successful-but-unknown scope adds the fallback group; protected groups always apply.
     */
    public static List<String> resolveGroupKeys(Collection<String> hitModuleKeys, boolean unknownScope,
            Collection<String> protectedGroupKeys, Collection<String> allGroupKeys, String fallbackGroupKey) {
        LinkedHashSet<String> keys = new LinkedHashSet<>();
        for (String moduleKey : hitModuleKeys) {
            keys.add(MODULE_GROUP_PREFIX + moduleKey);
        }
        if ((keys.isEmpty() || unknownScope) && fallbackGroupKey != null && !fallbackGroupKey.isBlank()) {
            keys.add(fallbackGroupKey);
        }
        for (String protectedKey : protectedGroupKeys) {
            keys.add(allGroupKeys.contains(protectedKey) ? protectedKey : protectedGroupKey(protectedKey));
        }
        keys.retainAll(new HashSet<>(allGroupKeys));
        return List.copyOf(keys);
    }

    public static String moduleGroupKey(String moduleKey) {
        return MODULE_GROUP_PREFIX + moduleKey;
    }

    public static String protectedGroupKey(String rawKey) {
        return rawKey.startsWith(PROTECTED_GROUP_PREFIX) ? rawKey : PROTECTED_GROUP_PREFIX + rawKey;
    }
}
