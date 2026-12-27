package com.aliyun.autowonder.squad;

import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class SquadRoleCodesTest {
    @Test
    void prefixUsesWordInitialsForLatinNames() {
        assertEquals("AW", SquadRoleCodes.prefix("AutoWonder"));
        assertEquals("AW", SquadRoleCodes.prefix("auto-wonder"));
        assertEquals("DT", SquadRoleCodes.prefix("Dev Team"));
        assertEquals("TO", SquadRoleCodes.prefix("Team123Ops"));
        assertEquals("AW", SquadRoleCodes.prefix("  AutoWonder  "));
    }

    @Test
    void prefixUsesPinyinInitialsForChineseAndMixedNames() {
        assertEquals("YFXD", SquadRoleCodes.prefix("研发小队"));
        assertEquals("YFT", SquadRoleCodes.prefix("研发Team"));
        assertEquals("YFT", SquadRoleCodes.prefix("研发2T"));
    }

    @Test
    void prefixFallsBackWhenNoLettersOrHanRemain() {
        assertEquals("SQUAD", SquadRoleCodes.prefix(""));
        assertEquals("SQUAD", SquadRoleCodes.prefix("   "));
        assertEquals("SQUAD", SquadRoleCodes.prefix(null));
        assertEquals("SQUAD", SquadRoleCodes.prefix("🚀 & 123"));
    }

    @Test
    void suffixKeepsUpperLatinAndDigitsAndPinyinInitials() {
        assertEquals("CR", SquadRoleCodes.suffix("CR"));
        assertEquals("QA", SquadRoleCodes.suffix("QA"));
        assertEquals("DEV", SquadRoleCodes.suffix(" Dev "));
        assertEquals("DEV2", SquadRoleCodes.suffix("Dev 2"));
        assertEquals("DMPS", SquadRoleCodes.suffix("代码评审"));
        assertEquals("CRPS", SquadRoleCodes.suffix("CR评审"));
        assertEquals("QAGCS", SquadRoleCodes.suffix(" QA 工程师 "));
        assertEquals("ROLE", SquadRoleCodes.suffix("🚀 & !"));
        assertEquals("ROLE", SquadRoleCodes.suffix(null));
    }

    @Test
    void assignCodesBuildsPrefixedCodesInOrder() {
        assertEquals(List.of("AW_CR", "AW_QA", "AW_DEV"),
                SquadRoleCodes.assignCodes("AutoWonder", List.of("CR", "QA", " Dev "), Set.of()));
    }

    @Test
    void assignCodesSkipsExistingCodesFromTheWorkspace() {
        assertEquals(List.of("AW_CR3"),
                SquadRoleCodes.assignCodes("AutoWonder", List.of("CR"), Set.of("AW_CR", "AW_CR2")));
        Set<String> withNull = new HashSet<>(Arrays.asList("AW_CR", null));
        assertEquals(List.of("AW_CR2"),
                SquadRoleCodes.assignCodes("AutoWonder", List.of("CR"), withNull));
    }

    @Test
    void assignCodesDeduplicatesWithinTheSameBatch() {
        assertEquals(List.of("AW_CR", "AW_CR2", "AW_CR3"),
                SquadRoleCodes.assignCodes("AutoWonder", List.of("CR", "CR", "CR"), null));
    }

    @Test
    void assignCodesTruncatesToTheColumnLimitAndReservesSuffixDigits() {
        String squad = "a ".repeat(30);
        String roleName = "X".repeat(60);
        List<String> codes = SquadRoleCodes.assignCodes(squad, List.of(roleName, roleName), Set.of());
        assertEquals(64, codes.get(0).length());
        assertEquals(64, codes.get(1).length());
        assertTrue(codes.get(1).endsWith("2"));
        assertNotEquals(codes.get(0), codes.get(1));

        String longPrefix = "a ".repeat(63);
        List<String> extreme = SquadRoleCodes.assignCodes(longPrefix, List.of("CR", "CR"), Set.of());
        assertEquals(64, extreme.get(0).length());
        assertEquals(64, extreme.get(1).length());
        assertTrue(extreme.get(1).endsWith("2"));
        assertEquals("A".repeat(63) + "_", extreme.get(0));

        String nearlyFull = "a ".repeat(62);
        List<String> digitsTrim = SquadRoleCodes.assignCodes(nearlyFull, List.of("CR", "CR"), Set.of());
        assertEquals(64, digitsTrim.get(0).length());
        assertEquals(64, digitsTrim.get(1).length());
        assertTrue(digitsTrim.get(1).endsWith("2"));
    }

    @Test
    void cleanNoteTrimsWhitespaceAndTrailingPunctuation() {
        assertEquals("", SquadRoleCodes.cleanNote(null));
        assertEquals("", SquadRoleCodes.cleanNote("   "));
        assertEquals("", SquadRoleCodes.cleanNote(" 。，"));
        assertEquals("CR通过后交接", SquadRoleCodes.cleanNote("  CR通过后交接。 "));
        assertEquals("CR通过后交接", SquadRoleCodes.cleanNote("CR通过后交接，；：！？、 "));
        assertEquals("A，B", SquadRoleCodes.cleanNote("A，B"));
    }

    @Test
    void handoffTextFormatsSingleAndMultipleOutgoingEdges() {
        List<String> names = List.of("CR", "QA", "Dev");
        List<String> codes = List.of("AW_CR", "AW_QA", "AW_DEV");
        assertEquals("CR通过后交接，交接给AW_QA(QA)",
                SquadRoleCodes.handoffText(List.of(new InitialPlanService.Edge(0, 1, "CR通过后交接")), 0, names, codes));
        assertEquals("CR通过后交接，交接给AW_QA(QA)",
                SquadRoleCodes.handoffText(List.of(new InitialPlanService.Edge(0, 1, "CR通过后交接。")), 0, names, codes));
        assertEquals("交接给AW_QA(QA)",
                SquadRoleCodes.handoffText(List.of(new InitialPlanService.Edge(0, 1, "")), 0, names, codes));
        assertEquals("交接给AW_QA(QA)",
                SquadRoleCodes.handoffText(List.of(new InitialPlanService.Edge(0, 1, " ！? ")), 0, names, codes));
        assertEquals("CR通过后交接给QA，交接给AW_QA(QA)",
                SquadRoleCodes.handoffText(List.of(new InitialPlanService.Edge(0, 1, "CR通过后交接给QA")), 0, names, codes));
        assertEquals("通过，交接给AW_QA(QA)\n退回修改，交接给AW_DEV(Dev)",
                SquadRoleCodes.handoffText(List.of(
                        new InitialPlanService.Edge(0, 1, "通过"),
                        new InitialPlanService.Edge(0, 2, "退回修改")), 0, names, codes));
        assertNull(SquadRoleCodes.handoffText(List.of(
                new InitialPlanService.Edge(0, 1, "通过"),
                new InitialPlanService.Edge(0, 2, "退回修改")), 2, names, codes));
    }

    @Test
    void handoffTextUsesTrimmedTargetNameAndReturnsNullWithoutOutgoingEdges() {
        List<String> names = List.of("CR", "  QA  ");
        List<String> codes = List.of("AW_CR", "AW_QA2");
        assertEquals("交接给AW_QA2(QA)",
                SquadRoleCodes.handoffText(List.of(new InitialPlanService.Edge(0, 1, null)), 0, names, codes));
        assertNull(SquadRoleCodes.handoffText(List.of(new InitialPlanService.Edge(0, 1, "x")), 1, names, codes));
        assertNull(SquadRoleCodes.handoffText(null, 0, names, codes));
        List<InitialPlanService.Edge> withNulls = Arrays.asList(null, new InitialPlanService.Edge(null, 1, "x"));
        assertNull(SquadRoleCodes.handoffText(withNulls, 0, names, codes));
    }
}
