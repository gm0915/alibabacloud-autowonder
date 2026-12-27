package com.aliyun.autowonder.approval;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class ApprovalRulesTest {

    private static ApprovalRules.GroupVote vote(String group, long voter, String decision) {
        return new ApprovalRules.GroupVote(group, voter, decision);
    }

    @Test
    void parsesSupportedRuleTypesAndRejectsUnknown() {
        assertEquals(ApprovalRules.RuleType.ANY, ApprovalRules.parseRuleType(" any "));
        assertEquals(ApprovalRules.RuleType.N_OF_M, ApprovalRules.parseRuleType("N_OF_M"));
        assertEquals(ApprovalRules.RuleType.ALL, ApprovalRules.parseRuleType("ALL"));
        assertThrows(IllegalArgumentException.class, () -> ApprovalRules.parseRuleType(null));
        assertThrows(IllegalArgumentException.class, () -> ApprovalRules.parseRuleType("MAJORITY"));
    }

    @Test
    void requiredApprovalsNeverLowerAnUnreachableThreshold() {
        assertEquals(1, ApprovalRules.requiredApprovals(ApprovalRules.RuleType.ANY, 3, 5));
        assertEquals(5, ApprovalRules.requiredApprovals(ApprovalRules.RuleType.ALL, 1, 5));
        assertEquals(3, ApprovalRules.requiredApprovals(ApprovalRules.RuleType.N_OF_M, 3, 5));
        assertEquals(9, ApprovalRules.requiredApprovals(ApprovalRules.RuleType.N_OF_M, 9, 5));
        assertEquals(1, ApprovalRules.requiredApprovals(ApprovalRules.RuleType.N_OF_M, 0, 5));
        assertEquals(0, ApprovalRules.requiredApprovals(ApprovalRules.RuleType.ANY, 1, 0));
    }

    @Test
    void anyGroupPassesWithSingleApprovalAndIgnoresNonMembers() {
        ApprovalRules.GroupRule rule = new ApprovalRules.GroupRule("MODULE:auth", ApprovalRules.RuleType.ANY, 1, null);
        ApprovalRules.GroupOutcome outcome = ApprovalRules.evaluateGroup(rule, List.of(7L, 8L),
                List.of(vote("MODULE:auth", 7, "APPROVE"), vote("MODULE:auth", 99, "APPROVE")));
        assertTrue(outcome.passed());
        assertEquals(1, outcome.approvals());
        assertEquals(1, outcome.required());
        assertNull(outcome.reason());
    }

    @Test
    void allGroupNeedsEveryMemberAndRequiredParticipant() {
        ApprovalRules.GroupRule rule = new ApprovalRules.GroupRule("MODULE:billing", ApprovalRules.RuleType.ALL, 1, 8L);
        ApprovalRules.GroupOutcome pending = ApprovalRules.evaluateGroup(rule, List.of(7L, 8L),
                List.of(vote("MODULE:billing", 7, "APPROVE")));
        assertFalse(pending.passed());
        assertEquals("VOTES_MISSING", pending.reason());
        assertFalse(pending.rejected());

        ApprovalRules.GroupOutcome requiredPending = ApprovalRules.evaluateGroup(rule, List.of(7L, 8L),
                List.of(vote("MODULE:billing", 7, "APPROVE"), vote("MODULE:billing", 8, "APPROVE")));
        assertTrue(requiredPending.passed());

        ApprovalRules.GroupOutcome missingRequired = ApprovalRules.evaluateGroup(
                new ApprovalRules.GroupRule("MODULE:billing", ApprovalRules.RuleType.N_OF_M, 1, 8L),
                List.of(7L, 8L), List.of(vote("MODULE:billing", 7, "APPROVE")));
        assertEquals("REQUIRED_PARTICIPANT_PENDING", missingRequired.reason());
    }

    @Test
    void rejectionStopsTheGroupEvenWithEnoughApprovals() {
        ApprovalRules.GroupRule rule = new ApprovalRules.GroupRule("MODULE:auth", ApprovalRules.RuleType.ANY, 1, null);
        ApprovalRules.GroupOutcome outcome = ApprovalRules.evaluateGroup(rule, List.of(7L, 8L),
                List.of(vote("MODULE:auth", 7, "APPROVE"), vote("MODULE:auth", 8, "REJECT")));
        assertFalse(outcome.passed());
        assertTrue(outcome.rejected());
        assertEquals("REJECTED", outcome.reason());
    }

    @Test
    void emptyGroupCannotPass() {
        ApprovalRules.GroupRule rule = new ApprovalRules.GroupRule("FALLBACK", ApprovalRules.RuleType.ANY, 1, null);
        ApprovalRules.GroupOutcome outcome = ApprovalRules.evaluateGroup(rule, List.of(), List.of());
        assertFalse(outcome.passed());
        assertEquals("NO_ELIGIBLE_MEMBER", outcome.reason());
    }

    @Test
    void roundRequiresAllGroupsToPass() {
        List<ApprovalRules.GroupRule> groups = List.of(
                new ApprovalRules.GroupRule("MODULE:auth", ApprovalRules.RuleType.ANY, 1, null),
                new ApprovalRules.GroupRule("MODULE:billing", ApprovalRules.RuleType.ANY, 1, null));
        Map<String, List<Long>> members = Map.of("MODULE:auth", List.of(7L), "MODULE:billing", List.of(8L));

        ApprovalRules.RoundOutcome partial = ApprovalRules.evaluateRound(groups, members,
                List.of(vote("MODULE:auth", 7, "APPROVE")));
        assertFalse(partial.passed());
        assertFalse(partial.rejected());

        ApprovalRules.RoundOutcome all = ApprovalRules.evaluateRound(groups, members,
                List.of(vote("MODULE:auth", 7, "APPROVE"), vote("MODULE:billing", 8, "APPROVE")));
        assertTrue(all.passed());
        assertEquals(2, all.groups().size());
    }

    @Test
    void emptyRoundCannotPass() {
        ApprovalRules.RoundOutcome outcome = ApprovalRules.evaluateRound(List.of(), Map.of(), List.of());
        assertFalse(outcome.passed());
        assertTrue(outcome.groups().isEmpty());
    }

    @Test
    void groupResolutionKeepsHitsFallbackForUnknownScopeAndProtectedGroups() {
        List<String> all = List.of("MODULE:auth", "MODULE:billing", "FALLBACK", "PROTECTED:prod");
        assertEquals(List.of("MODULE:auth", "MODULE:billing", "PROTECTED:prod"),
                ApprovalRules.resolveGroupKeys(List.of("auth", "billing"), false, List.of("PROTECTED:prod"), all, "FALLBACK"));
        assertEquals(List.of("MODULE:auth", "FALLBACK", "PROTECTED:prod"),
                ApprovalRules.resolveGroupKeys(List.of("auth"), true, List.of("prod"), all, "FALLBACK"));
        assertEquals(List.of("FALLBACK", "PROTECTED:prod"),
                ApprovalRules.resolveGroupKeys(List.of(), false, List.of("PROTECTED:prod"), all, "FALLBACK"));
        assertEquals(List.of("MODULE:auth"),
                ApprovalRules.resolveGroupKeys(List.of("auth", "unknown"), false, List.of(), all, "FALLBACK"));
    }

    @Test
    void blankRuleTypeAndMissingGroupsAreRejectedOrUnresolved() {
        assertThrows(IllegalArgumentException.class, () -> ApprovalRules.parseRuleType(" "));
        ApprovalRules.RoundOutcome outcome = ApprovalRules.evaluateRound(null, Map.of(), List.of());
        assertFalse(outcome.passed());
        assertTrue(outcome.groups().isEmpty());
        assertEquals(List.of("PROTECTED:prod"),
                ApprovalRules.resolveGroupKeys(List.of(), false, List.of("PROTECTED:prod"),
                        List.of("PROTECTED:prod"), null));
        assertEquals(List.of(), ApprovalRules.resolveGroupKeys(List.of(), false, List.of(), List.of(), " "));
        assertEquals("PROTECTED:prod", ApprovalRules.protectedGroupKey("PROTECTED:prod"));
        assertEquals("PROTECTED:prod", ApprovalRules.protectedGroupKey("prod"));
        assertEquals("MODULE:auth", ApprovalRules.moduleGroupKey("auth"));
    }
}
