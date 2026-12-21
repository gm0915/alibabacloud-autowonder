package com.aliyun.autowonder.audit;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AuditLogDaoMappingTest {

    private static final String SHARED_FRAGMENT =
            "com.aliyun.autowonder.audit.AuditLogDao.riskLevelCase";

    @Test
    void riskLevelFragmentUsesExactActionMatch() throws IOException {
        String fragment = sectionOf(auditXml(), "id=\"riskLevelCase\"", "</sql>");

        assertTrue(fragment.contains("WHEN al.action IN ('DELETE', 'FORCE_PUBLISH', 'ROLE_CHANGE') THEN 'high'"));
        assertTrue(fragment.contains("WHEN al.action IN ('UPDATE', 'REJECT', 'RETRY') THEN 'medium'"));
        assertTrue(fragment.contains("ELSE 'low'"));
        assertFalse(fragment.contains("LIKE"));
        assertFalse(fragment.contains("UPDATE_WORKITEM_STATUS"));
    }

    @Test
    void insightsAuditQueriesReuseTheSharedFragmentWithoutACopy() throws IOException {
        String xml = insightsXml();

        for (String statement : new String[]{"id=\"listAuditItems\"", "id=\"countAuditItems\""}) {
            String query = sectionOf(xml, statement, "</select>");
            assertTrue(query.contains(SHARED_FRAGMENT), statement);
            assertFalse(query.contains("THEN 'high'"), statement + " must not duplicate the risk CASE");
        }
    }

    @Test
    void auditSearchDerivesRiskLevelAndFallsBackToHumanForMissingActorType() throws IOException {
        String xml = auditXml();
        String search = sectionOf(xml, "id=\"search\"", "</select>");
        String condition = sectionOf(xml, "id=\"searchCondition\"", "</sql>");

        assertTrue(search.contains("AS risk_level"));
        assertTrue(search.contains("<include refid=\"riskLevelCase\"/>"), "search must reuse the risk fragment");
        assertTrue(condition.contains("al.action IN ('DELETE', 'FORCE_PUBLISH', 'ROLE_CHANGE')"),
                "high risk filter must be an indexable action set");
        assertTrue(condition.contains("al.action IN ('UPDATE', 'REJECT', 'RETRY')"),
                "medium risk filter must be an indexable action set");
        assertTrue(condition.contains("al.action NOT IN ('DELETE', 'FORCE_PUBLISH', 'ROLE_CHANGE', 'UPDATE', 'REJECT', 'RETRY')"),
                "low risk filter must exclude every higher-risk action");
        assertTrue(condition.contains("COALESCE(JSON_UNQUOTE(JSON_EXTRACT"));
        assertTrue(condition.contains("'HUMAN'"));
        assertTrue(condition.contains("riskLevel"));
        assertFalse(condition.contains("LIKE '"));
    }

    @Test
    void searchByCursorUsesKeysetOrderingWithoutOffset() throws IOException {
        String cursor = sectionOf(auditXml(), "id=\"searchByCursor\"", "</select>");

        assertTrue(cursor.contains("<include refid=\"searchCondition\"/>"));
        assertTrue(cursor.contains("al.gmt_create &lt; #{cursorTime}"));
        assertTrue(cursor.contains("al.gmt_create = #{cursorTime} AND al.id &lt; #{cursorId}"));
        assertTrue(cursor.contains("ORDER BY al.gmt_create DESC, al.id DESC"));
        assertTrue(cursor.contains("LIMIT #{limit}"));
        assertFalse(cursor.contains("offset"));
    }

    @Test
    void offsetSearchAlsoBreaksTiesById() throws IOException {
        String search = sectionOf(auditXml(), "id=\"search\"", "</select>");
        assertTrue(search.contains("ORDER BY al.gmt_create DESC, al.id DESC LIMIT #{offset}, #{limit}"));
    }

    @Test
    void riskFilterActionSetsStayAlignedWithSharedRiskCase() throws IOException {
        String xml = auditXml();
        String caseFragment = sectionOf(xml, "id=\"riskLevelCase\"", "</sql>");
        String condition = sectionOf(xml, "id=\"searchCondition\"", "</sql>");

        String high = actionSetForRisk(caseFragment, "high");
        String medium = actionSetForRisk(caseFragment, "medium");
        List<String> filterSets = actionSets(condition);

        assertEquals(3, filterSets.size(), "high/medium/low filters");
        assertEquals(high, filterSets.get(0), "high filter must match the shared risk CASE");
        assertEquals(medium, filterSets.get(1), "medium filter must match the shared risk CASE");
        assertEquals(high + ", " + medium, filterSets.get(2),
                "low filter must exclude exactly the high and medium actions");
    }

    private static String actionSetForRisk(String fragment, String risk) {
        Matcher matcher = Pattern.compile("WHEN al\\.action IN \\(([^)]*)\\) THEN '" + risk + "'")
                .matcher(fragment);
        assertTrue(matcher.find(), risk);
        return matcher.group(1);
    }

    private static List<String> actionSets(String condition) {
        Matcher matcher = Pattern.compile("al\\.action (?:NOT )?IN \\(([^)]*)\\)").matcher(condition);
        List<String> sets = new ArrayList<>();
        while (matcher.find()) {
            sets.add(matcher.group(1));
        }
        return sets;
    }

    private static String auditXml() throws IOException {
        return Files.readString(Path.of("src/main/resources/mapping/AuditLogDao.xml"));
    }

    private static String insightsXml() throws IOException {
        return Files.readString(Path.of("src/main/resources/mapping/InsightsDao.xml"));
    }

    private static String sectionOf(String xml, String marker, String terminator) {
        int start = xml.indexOf(marker);
        assertTrue(start >= 0, marker);
        int end = xml.indexOf(terminator, start);
        return xml.substring(start, end < 0 ? xml.length() : end);
    }
}
