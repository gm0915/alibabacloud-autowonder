package com.aliyun.autowonder.insights;

import com.aliyun.autowonder.common.error.BizException;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class SquadDeliveryServiceTest {
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");

    static class StubDao implements SquadDeliveryDao {
        List<SquadDeliveryService.Squad> squads = new ArrayList<>();
        List<SquadDeliveryService.SquadCount> counts = new ArrayList<>();
        @Override public List<SquadDeliveryService.Squad> squads(long tenantId) { return squads; }
        @Override public List<SquadDeliveryService.SquadCount> counts(long tenantId, Date start, Date end) { return counts; }
    }

    private static String d(int minusDays) { return LocalDate.now(ZONE).minusDays(minusDays).toString(); }

    private static SquadDeliveryService.SquadCount counts(Long squadId, long completed, long total) {
        var c = new SquadDeliveryService.SquadCount();
        c.setSquadId(squadId); c.setCompleted(completed); c.setTotal(total); c.setRequirements(completed);
        return c;
    }

    private static SquadDeliveryService.Squad squad(long id, String name) {
        var s = new SquadDeliveryService.Squad(); s.setSquadId(id); s.setSquadName(name); return s;
    }

    @Test void rejectsInvalidPeriodsWithParamInvalid() {
        var service = new SquadDeliveryService(new StubDao());
        var reversed = assertThrows(BizException.class, () -> service.get(9, d(10), d(20)));   // start>end
        assertEquals("10001", reversed.getCode());
        var future = assertThrows(BizException.class, () -> service.get(9, d(5), d(-1)));       // end 在未来
        assertEquals("10001", future.getCode());
        var tooWide = assertThrows(BizException.class, () -> service.get(9, d(181), d(5)));     // 超 180 天
        assertEquals("10001", tooWide.getCode());
        var malformed = assertThrows(BizException.class, () -> service.get(9, "bad", d(5)));    // 非法格式
        assertEquals("10001", malformed.getCode());
    }

    @Test void listsAllActiveSquadsWithZeroRowsAndAppendsUnassignedOnlyWhenPresent() {
        var dao = new StubDao();
        dao.squads.add(squad(1, "前端缺陷交付小队"));
        dao.squads.add(squad(2, "数据洞察小队"));
        dao.counts.add(counts(1L, 3, 5));
        dao.counts.add(counts(null, 1, 2));
        var report = new SquadDeliveryService(dao).get(9, d(29), d(0));
        assertEquals(3, report.squads().size());
        assertEquals("前端缺陷交付小队", report.squads().get(0).getSquadName());
        assertEquals(3, report.squads().get(0).getCompleted());
        assertEquals(0, report.squads().get(1).getCompleted());          // 零值行保留
        assertNull(report.squads().get(0).getSquadNameKind());
        assertNull(report.squads().get(1).getSquadNameKind());
        assertNull(report.squads().get(2).getSquadId());                 // 未归属行殿后
        assertNull(report.squads().get(2).getSquadNameKind());
        assertEquals(1, report.squads().get(2).getCompleted());
        assertEquals("Asia/Shanghai", report.timezone());
    }

    @Test void unassignedRowAbsentWithoutUnassignedCounts() {
        var dao = new StubDao();
        dao.squads.add(squad(1, "A"));
        dao.counts.add(counts(1L, 2, 2));
        var report = new SquadDeliveryService(dao).get(9, null, null);  // 缺省近 30 天
        assertEquals(1, report.squads().size());
        assertEquals(d(29), report.startDate());
        assertEquals(d(0), report.endDate());
    }

    @Test void multipleSquadHitsKeepSeparateRows() {
        var dao = new StubDao();
        dao.squads.add(squad(1, "A")); dao.squads.add(squad(2, "B"));
        dao.counts.add(counts(1L, 1, 1));
        dao.counts.add(counts(2L, 1, 1));   // 同一工单双计由 SQL 产生，Service 原样分行
        var report = new SquadDeliveryService(dao).get(9, d(29), d(0));
        assertEquals(2, report.squads().size());
        assertEquals(1, report.squads().get(0).getCompleted());
        assertEquals(1, report.squads().get(1).getCompleted());
    }

    @Test void squadDisabledBetweenQueriesStillGetsRowWithCounts() {
        var dao = new StubDao();
        dao.squads.add(squad(1, "A"));
        dao.counts.add(counts(2L, 4, 6));
        var report = new SquadDeliveryService(dao).get(9, d(29), d(0));
        assertEquals(2, report.squads().size());
        var raced = report.squads().get(1);
        assertEquals(2L, raced.getSquadId());
        assertEquals("历史小队 #2", raced.getSquadName());
        assertEquals("HISTORICAL_SQUAD_FALLBACK", raced.getSquadNameKind());
        assertEquals(4, raced.getCompleted());
        assertEquals(6, raced.getTotal());
        assertEquals(4, raced.getRequirements());
    }

    @Test void historicalSquadFallbackKindIsSerializedOnlyForFallbackRows() throws Exception {
        var dao = new StubDao();
        dao.squads.add(squad(1, "A"));
        dao.counts.add(counts(1L, 1, 1));
        dao.counts.add(counts(null, 1, 2));
        dao.counts.add(counts(3L, 1, 1));
        var report = new SquadDeliveryService(dao).get(9, d(29), d(0));
        var json = new com.fasterxml.jackson.databind.ObjectMapper().valueToTree(report.squads());
        assertFalse(json.get(0).has("squadNameKind"));
        assertFalse(json.get(1).has("squadNameKind"));
        assertEquals("HISTORICAL_SQUAD_FALLBACK", json.get(2).path("squadNameKind").asText());
        assertEquals("历史小队 #3", report.squads().get(2).getSquadName());
    }
}
