package com.aliyun.autowonder.audit;

import com.aliyun.autowonder.agent.AgentDO;
import com.aliyun.autowonder.agent.AgentDao;
import com.aliyun.autowonder.audit.dto.AuditLogPageVO;
import com.aliyun.autowonder.audit.dto.AuditLogQuery;
import com.aliyun.autowonder.audit.dto.AuditLogVO;
import com.aliyun.autowonder.common.error.KeyedIllegalArgumentException;
import com.aliyun.autowonder.user.UserDO;
import com.aliyun.autowonder.user.UserDao;
import org.mockito.ArgumentCaptor;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class AuditLogServiceTest {

    private AuditLogDao auditLogDao;
    private UserDao userDao;
    private AgentDao agentDao;
    private AuditLogService service;

    @BeforeEach
    void setUp() {
        auditLogDao = mock(AuditLogDao.class);
        userDao = mock(UserDao.class);
        agentDao = mock(AgentDao.class);
        service = new AuditLogService(auditLogDao, userDao, agentDao);
    }

    @Test
    void actorTypeFiltersBothSearchAndCount() {
        AuditLogQuery query = new AuditLogQuery();
        query.setActorType("HUMAN");
        when(auditLogDao.search(1L, null, null, null, "HUMAN", null, null, null, null, null, null, 0, 21))
                .thenReturn(java.util.Collections.emptyList());
        service.searchPage(query, 1L, 1, 20, null);
        service.count(query, 1L);
        verify(auditLogDao).search(1L, null, null, null, "HUMAN", null, null, null, null, null, null, 0, 21);
        verify(auditLogDao).countSearch(1L, null, null, null, "HUMAN", null, null, null, null, null, null);
    }

    @Test
    void timeWindowInstantsConvertToShanghaiWallClockForSearchAndCount() {
        LocalDateTime start = LocalDateTime.of(2026, 10, 16, 0, 0);
        LocalDateTime end = LocalDateTime.of(2026, 10, 16, 23, 59, 59, 999_000_000);
        AuditLogQuery query = new AuditLogQuery();
        query.setStartTime("2026-10-15T16:00:00.000Z");
        query.setEndTime("2026-10-16T15:59:59.999Z");
        when(auditLogDao.search(1L, null, null, null, null, null, null, null, start, end, null, 0, 21))
                .thenReturn(java.util.Collections.emptyList());
        when(auditLogDao.countSearch(1L, null, null, null, null, null, null, null, start, end, null))
                .thenReturn(0);

        service.searchPage(query, 1L, 1, 20, null);
        service.count(query, 1L);

        verify(auditLogDao).search(1L, null, null, null, null, null, null, null, start, end, null, 0, 21);
        verify(auditLogDao).countSearch(1L, null, null, null, null, null, null, null, start, end, null);
    }

    @Test
    void timeWindowAcceptsOffsetsWallClockAndBlankInput() {
        assertEquals(LocalDateTime.of(2026, 10, 16, 0, 0),
                AuditLogService.toShanghaiWallClock("2026-10-16T00:00:00+08:00"));
        assertEquals(LocalDateTime.of(2026, 10, 16, 0, 0),
                AuditLogService.toShanghaiWallClock("2026-10-16T00:00:00"));
        assertNull(AuditLogService.toShanghaiWallClock(" "));
        assertNull(AuditLogService.toShanghaiWallClock("not-a-time"));
    }

    @Test
    void searchDelegatesWithPagination() {
        AuditLogDO log = new AuditLogDO();
        log.setId(1L);
        log.setActorId(10L);
        log.setModule("WORKITEM");
        log.setAction("CREATE");
        log.setGmtCreate(new Date());
        when(auditLogDao.search(1L, "WORKITEM", null, null, null, null, null, null, null, null, null, 0, 21))
                .thenReturn(List.of(log));

        AuditLogQuery query = new AuditLogQuery();
        query.setModule("WORKITEM");
        AuditLogPageVO page = service.searchPage(query, 1L, 1, 20, null);
        List<AuditLogVO> result = page.getList();

        assertEquals(1, result.size());
        assertEquals(1L, result.get(0).getId());
        assertEquals("WORKITEM", result.get(0).getModule());
    }

    @Test
    void searchPageBoundsClamped() {
        when(auditLogDao.search(eq(1L), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), eq(0), eq(101)))
                .thenReturn(List.of());

        AuditLogQuery query = new AuditLogQuery();
        service.searchPage(query, 1L, -1, 999, null);

        verify(auditLogDao).search(1L, null, null, null, null, null, null, null, null, null, null, 0, 101);
    }

    @Test
    void countDelegates() {
        when(auditLogDao.countSearch(1L, "AGENT", "DELETE", null, null, null, null, null, null, null, null))
                .thenReturn(5);

        AuditLogQuery query = new AuditLogQuery();
        query.setModule("AGENT");
        query.setAction("DELETE");
        int count = service.count(query, 1L);

        assertEquals(5, count);
    }

    @Test
    void searchWithKeyword() {
        AuditLogDO log = new AuditLogDO();
        log.setId(2L);
        log.setModule("AGENT");
        log.setAction("UPDATE");
        log.setDetailJson("{\"name\":\"alpha\"}");
        log.setGmtCreate(new Date());
        when(auditLogDao.search(1L, null, null, null, null, null, null, null, null, null, "alpha", 0, 21))
                .thenReturn(List.of(log));

        AuditLogQuery query = new AuditLogQuery();
        query.setKeyword("alpha");
        AuditLogPageVO page = service.searchPage(query, 1L, 1, 20, null);
        List<AuditLogVO> result = page.getList();

        assertEquals(1, result.size());
        assertEquals(2L, result.get(0).getId());
    }

    @Test
    void searchResolvesHumanAndAgentActorIdentity() {
        AuditLogDO humanLog = new AuditLogDO();
        humanLog.setId(10L);
        humanLog.setActorId(7L);
        humanLog.setModule("WORKITEM");
        humanLog.setAction("UPDATE_WORKITEM_STATUS");
        humanLog.setTargetType("workitem");
        humanLog.setDetailJson("{\"actorType\":\"HUMAN\"}");
        humanLog.setGmtCreate(new Date());

        AuditLogDO agentLog = new AuditLogDO();
        agentLog.setId(11L);
        agentLog.setActorId(7L);
        agentLog.setModule("WORKITEM");
        agentLog.setAction("CREATE_WORKITEM_COMMENT");
        agentLog.setTargetType("workitem");
        agentLog.setDetailJson("{\"actorType\":\"AGENT\"}");
        agentLog.setGmtCreate(new Date());

        UserDO user = new UserDO();
        user.setId(7L);
        user.setUsername("alice");
        user.setNickname("Alice");
        AgentDO agent = new AgentDO();
        agent.setId(7L);
        agent.setName("Auto Dev");
        when(userDao.findByIdIncludingDeleted(7L)).thenReturn(user);
        when(agentDao.findById(7L)).thenReturn(agent);
        when(auditLogDao.search(1L, null, null, null, null, null, "workitem", null, null, null, null, 0, 21))
                .thenReturn(List.of(humanLog, agentLog));

        AuditLogQuery query = new AuditLogQuery();
        query.setTargetType("workitem");
        AuditLogPageVO page = service.searchPage(query, 1L, 1, 20, null);
        List<AuditLogVO> result = page.getList();

        assertEquals(2, result.size());
        assertEquals("HUMAN", result.get(0).getActorType());
        assertEquals("Alice", result.get(0).getActorName());
        assertEquals("AGENT", result.get(1).getActorType());
        assertEquals("Auto Dev", result.get(1).getActorName());
    }

    @Test
    void countWithKeyword() {
        when(auditLogDao.countSearch(1L, null, null, null, null, null, null, null, null, null, "beta"))
                .thenReturn(3);

        AuditLogQuery query = new AuditLogQuery();
        query.setKeyword("beta");
        int count = service.count(query, 1L);
        assertEquals(3, count);
    }

    @Test
    void riskLevelFiltersSearchAndCountAndIsDerivedOnTheVo() {
        AuditLogDO log = new AuditLogDO();
        log.setId(3L);
        log.setModule("WORKITEM");
        log.setAction("DELETE");
        log.setRiskLevel("high");
        log.setGmtCreate(new Date());
        when(auditLogDao.search(1L, null, null, "high", null, null, null, null, null, null, null, 0, 21))
                .thenReturn(List.of(log));
        when(auditLogDao.countSearch(1L, null, null, "high", null, null, null, null, null, null, null))
                .thenReturn(1);

        AuditLogQuery query = new AuditLogQuery();
        query.setRiskLevel("high");
        AuditLogPageVO page = service.searchPage(query, 1L, 1, 20, null);
        List<AuditLogVO> result = page.getList();

        assertEquals("high", result.get(0).getRiskLevel());
        assertEquals(1, service.count(query, 1L));
    }

    @Test
    void recordPersistsActorTriggerAndEventDetails() {
        AuditLogRecord record = new AuditLogRecord();
        record.setTenantId(100L);
        record.setActorId(7L);
        record.setActorType("HUMAN");
        record.setModule("WORKITEM");
        record.setAction("CREATE_WORKITEM");
        record.setTargetType("workitem");
        record.setTargetId(42L);
        record.setTriggerType("ACTIVE");
        record.setTriggerSource("USER_CLICK");
        record.setEventType("http.post");
        record.detail("path", "/api/workitems").detail("status", 200);

        service.record(record);

        ArgumentCaptor<AuditLogDO> cap = ArgumentCaptor.forClass(AuditLogDO.class);
        verify(auditLogDao).insert(cap.capture());
        AuditLogDO saved = cap.getValue();
        assertEquals(100L, saved.getTenantId());
        assertEquals(7L, saved.getActorId());
        assertEquals("WORKITEM", saved.getModule());
        assertEquals("CREATE_WORKITEM", saved.getAction());
        assertEquals("workitem", saved.getTargetType());
        assertEquals(42L, saved.getTargetId());
        assertTrue(saved.getDetailJson().contains("\"actorType\":\"HUMAN\""));
        assertTrue(saved.getDetailJson().contains("\"triggerSource\":\"USER_CLICK\""));
        assertTrue(saved.getDetailJson().contains("\"eventType\":\"http.post\""));
    }

    @Test
    void recordIgnoresIncompleteEvents() {
        AuditLogRecord record = new AuditLogRecord();
        record.setTenantId(100L);
        record.setModule("WORKITEM");

        service.record(record);

        verify(auditLogDao, never()).insert(any());
    }

    @Test
    void recordRemainsBestEffortWhenPersistenceFails() {
        AuditLogRecord record = validRecord();
        doThrow(new IllegalStateException("audit database unavailable"))
                .when(auditLogDao).insert(any(AuditLogDO.class));

        assertDoesNotThrow(() -> service.record(record));
    }

    @Test
    void recordRequiredPropagatesPersistenceFailure() {
        AuditLogRecord record = validRecord();
        IllegalStateException failure = new IllegalStateException("audit database unavailable");
        doThrow(failure).when(auditLogDao).insert(any(AuditLogDO.class));

        IllegalStateException thrown = assertThrows(
                IllegalStateException.class, () -> service.recordRequired(record));

        assertSame(failure, thrown);
    }

    @Test
    void recordRequiredUsesSharedValidationAndSanitization() {
        AuditLogRecord incomplete = new AuditLogRecord();
        incomplete.setTenantId(100L);
        incomplete.setModule("ORG");
        assertThrows(IllegalStateException.class, () -> service.recordRequired(null));
        assertThrows(IllegalStateException.class, () -> service.recordRequired(incomplete));
        verify(auditLogDao, never()).insert(any());

        AuditLogRecord valid = validRecord();
        valid.detail("longText", "x".repeat(600));
        service.recordRequired(valid);

        ArgumentCaptor<AuditLogDO> captor = ArgumentCaptor.forClass(AuditLogDO.class);
        verify(auditLogDao).insert(captor.capture());
        String detailJson = captor.getValue().getDetailJson();
        assertTrue(detailJson.contains("\"longText\":\"" + "x".repeat(512) + "\""));
        assertFalse(detailJson.contains("x".repeat(513)));
    }

    @Test
    void recordClampsOverlongColumnValues() {
        AuditLogRecord record = new AuditLogRecord();
        record.setTenantId(100L);
        record.setActorId(7L);
        record.setModule("M".repeat(100));
        record.setAction("A".repeat(100));
        record.setTargetType("T".repeat(100));

        service.record(record);

        AuditLogDO saved = capturedInsert();
        assertEquals("M".repeat(64), saved.getModule());
        assertEquals("A".repeat(64), saved.getAction());
        assertEquals("T".repeat(64), saved.getTargetType());
    }

    @Test
    void recordRequiredClampsOverlongAction() {
        AuditLogRecord record = validRecord();
        record.setAction("CREATE_" + "A".repeat(100));

        service.recordRequired(record);

        AuditLogDO saved = capturedInsert();
        assertEquals(64, saved.getAction().length());
        assertTrue(saved.getAction().startsWith("CREATE_"));
    }

    @Test
    void recordKeepsValuesWithinColumnWidthUntouched() {
        AuditLogRecord record = validRecord();
        record.setAction("A".repeat(64));
        record.setTargetType(null);

        service.record(record);

        AuditLogDO saved = capturedInsert();
        assertEquals("A".repeat(64), saved.getAction());
        assertEquals("ORG", saved.getModule());
        assertNull(saved.getTargetType());
    }

    @Test
    void cursorModeUsesKeysetBoundsAndSignalsMore() {
        long cursorMillis = 1_760_000_000_000L;
        AuditLogDO first = logRow(4L, new Date(cursorMillis - 1000));
        AuditLogDO second = logRow(3L, new Date(cursorMillis - 2000));
        AuditLogDO extra = logRow(2L, new Date(cursorMillis - 3000));
        when(auditLogDao.searchByCursor(1L, null, null, null, null, null, null, null, null, null, null,
                new Date(cursorMillis), 9L, 3)).thenReturn(List.of(first, second, extra));

        AuditLogPageVO page = service.searchPage(new AuditLogQuery(), 1L, 1, 2, cursorMillis + ":9");

        assertEquals(2, page.getList().size());
        assertEquals(4L, page.getList().get(0).getId());
        assertTrue(page.isHasMore());
        assertEquals((cursorMillis - 2000) + ":3", page.getNextCursor());
    }

    @Test
    void cursorModeWithoutExtraRowEndsPagination() {
        long cursorMillis = 1_760_000_000_000L;
        when(auditLogDao.searchByCursor(1L, null, null, null, null, null, null, null, null, null, null,
                new Date(cursorMillis), 9L, 3)).thenReturn(List.of(
                logRow(4L, new Date(cursorMillis - 1000)),
                logRow(3L, new Date(cursorMillis - 2000))));

        AuditLogPageVO page = service.searchPage(new AuditLogQuery(), 1L, 1, 2, cursorMillis + ":9");

        assertEquals(2, page.getList().size());
        assertFalse(page.isHasMore());
        assertNull(page.getNextCursor());
    }

    @Test
    void offsetModeStillReturnsNextCursorForFollowUpPages() {
        when(auditLogDao.search(any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), eq(0), eq(21)))
                .thenReturn(rowsWithExtra(21, 1_760_000_000_000L));

        AuditLogPageVO page = service.searchPage(new AuditLogQuery(), 1L, 1, 20, null);

        assertEquals(20, page.getList().size());
        assertTrue(page.isHasMore());
        assertNotNull(page.getNextCursor());
    }

    @Test
    void invalidCursorIsRejected() {
        for (String cursor : new String[]{"bad", "123", "1:0", "-1:2", "1:2:3"}) {
            assertThrows(KeyedIllegalArgumentException.class,
                    () -> service.searchPage(new AuditLogQuery(), 1L, 1, 20, cursor), cursor);
        }
    }

    private static AuditLogDO logRow(long id, Date createdAt) {
        AuditLogDO logDO = new AuditLogDO();
        logDO.setId(id);
        logDO.setModule("WORKITEM");
        logDO.setAction("CREATE");
        logDO.setGmtCreate(createdAt);
        return logDO;
    }

    private static List<AuditLogDO> rowsWithExtra(int total, long newestMillis) {
        List<AuditLogDO> rows = new ArrayList<>(total);
        for (int index = 0; index < total; index++) {
            rows.add(logRow(1000L - index, new Date(newestMillis - index * 1000L)));
        }
        return rows;
    }

    private AuditLogDO capturedInsert() {
        ArgumentCaptor<AuditLogDO> captor = ArgumentCaptor.forClass(AuditLogDO.class);
        verify(auditLogDao).insert(captor.capture());
        return captor.getValue();
    }

    private static AuditLogRecord validRecord() {
        AuditLogRecord record = new AuditLogRecord();
        record.setTenantId(100L);
        record.setActorId(7L);
        record.setActorType("HUMAN");
        record.setModule("ORG");
        record.setAction("MEMBER_ACCESS_CHANGED");
        record.setTargetType("MEMBER");
        record.setTargetId(8L);
        record.setEventType("MEMBER_ACCESS_CHANGED");
        return record;
    }
}
