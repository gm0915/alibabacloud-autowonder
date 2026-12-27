package com.aliyun.autowonder.sdlc;

import com.aliyun.autowonder.common.error.BizException;
import com.aliyun.autowonder.sdlc.dto.SdlcVO;
import com.aliyun.autowonder.sdlc.dto.SdlcVersionNoRow;
import com.aliyun.autowonder.user.UserDO;
import com.aliyun.autowonder.user.UserDao;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.DuplicateKeyException;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class SdlcVersionServiceTest {

    static final long TENANT = 100L;
    static final long SDLC = 9L;
    static final long USER = 7L;

    SdlcVersionDao versionDao;
    SdlcDao sdlcDao;
    UserDao userDao;
    SdlcVersionService service;

    @BeforeEach
    void setUp() {
        versionDao = mock(SdlcVersionDao.class);
        sdlcDao = mock(SdlcDao.class);
        userDao = mock(UserDao.class);
        service = new SdlcVersionService(versionDao, sdlcDao, userDao);
        when(sdlcDao.findById(SDLC)).thenReturn(sdlc(SDLC));
    }

    private SdlcDO sdlc(long id) {
        SdlcDO s = new SdlcDO();
        s.setId(id);
        s.setTenantId(TENANT);
        s.setName("flow");
        s.setStatus("ENABLED");
        s.setVersion(0);
        return s;
    }

    private SdlcStepDO step(int order, String name) {
        SdlcStepDO step = new SdlcStepDO();
        step.setId((long) order);
        step.setSdlcId(SDLC);
        step.setStepOrder(order);
        step.setName(name);
        step.setKind("analysis");
        step.setInstructionMd("instruction-" + order);
        step.setRequired(Boolean.TRUE);
        step.setTimeoutSeconds(600);
        step.setRetryBudget(1);
        return step;
    }

    private SdlcVersionDO version(int versionNo, String hash) {
        SdlcVersionDO row = new SdlcVersionDO();
        row.setId(1000L + versionNo);
        row.setTenantId(TENANT);
        row.setSdlcId(SDLC);
        row.setVersionNo(versionNo);
        row.setContentHash(hash);
        row.setChangeType("UPDATE_STEP");
        row.setStatusAtCapture("ENABLED");
        return row;
    }

    @Test
    void recordInsertsFirstVersionAsNumberOne() {
        SdlcDO s = sdlc(SDLC);
        when(versionDao.findLatest(TENANT, SDLC)).thenReturn(null);

        service.record(s, List.of(step(1, "analysis")), "CREATE", "创建流程", TENANT, USER);

        ArgumentCaptor<SdlcVersionDO> captor = ArgumentCaptor.forClass(SdlcVersionDO.class);
        verify(versionDao).insert(captor.capture());
        SdlcVersionDO inserted = captor.getValue();
        assertEquals(1, inserted.getVersionNo());
        assertEquals("CREATE", inserted.getChangeType());
        assertEquals("创建流程", inserted.getChangeSummary());
        assertEquals("ENABLED", inserted.getStatusAtCapture());
        assertEquals(Long.valueOf(USER), inserted.getCreatorId());
        assertEquals(64, inserted.getContentHash().length());
        assertTrue(inserted.getConfigurationJson().contains("\"steps\""));
        assertTrue(inserted.getConfigurationJson().contains("\"analysis\""));
    }

    @Test
    void recordSkipsWhenSnapshotHashIsUnchanged() {
        SdlcDO s = sdlc(SDLC);
        List<SdlcStepDO> steps = List.of(step(1, "analysis"));
        String hash = SdlcConfigurationSnapshot.of(s, steps).hash();
        when(versionDao.findLatest(TENANT, SDLC)).thenReturn(version(3, hash));

        service.record(s, steps, "UPDATE_STEP", "修改步骤", TENANT, USER);

        verify(versionDao, never()).insert(any(SdlcVersionDO.class));
    }

    @Test
    void forcedRecordStillWritesAVersionWithUnchangedContent() {
        SdlcDO s = sdlc(SDLC);
        List<SdlcStepDO> steps = List.of(step(1, "analysis"));
        String hash = SdlcConfigurationSnapshot.of(s, steps).hash();
        when(versionDao.findLatest(TENANT, SDLC)).thenReturn(version(3, hash));

        service.record(s, steps, "ROLLBACK", "回退到 v2", TENANT, USER, true);

        ArgumentCaptor<SdlcVersionDO> captor = ArgumentCaptor.forClass(SdlcVersionDO.class);
        verify(versionDao).insert(captor.capture());
        assertEquals(4, captor.getValue().getVersionNo());
        assertEquals("ROLLBACK", captor.getValue().getChangeType());
    }

    @Test
    void recordRetriesWithRecalculatedNumberOnDuplicateKey() {
        SdlcDO s = sdlc(SDLC);
        when(versionDao.findLatest(TENANT, SDLC)).thenReturn(null, version(5, "other"));
        doThrow(new DuplicateKeyException("uk_sdlc_version"))
                .doReturn(0)
                .when(versionDao).insert(any(SdlcVersionDO.class));

        service.record(s, List.of(), "CREATE", "创建流程", TENANT, USER);

        ArgumentCaptor<SdlcVersionDO> captor = ArgumentCaptor.forClass(SdlcVersionDO.class);
        verify(versionDao, times(2)).insert(captor.capture());
        assertEquals(1, captor.getAllValues().get(0).getVersionNo());
        assertEquals(6, captor.getAllValues().get(1).getVersionNo());
    }

    @Test
    void recordSurfacesConflictAfterThreeDuplicateAttempts() {
        SdlcDO s = sdlc(SDLC);
        when(versionDao.findLatest(TENANT, SDLC)).thenReturn(null);
        doThrow(new DuplicateKeyException("uk_sdlc_version"))
                .when(versionDao).insert(any(SdlcVersionDO.class));

        BizException error = assertThrows(BizException.class,
                () -> service.record(s, List.of(), "CREATE", "创建流程", TENANT, USER));

        assertEquals("16013", error.getCode());
        verify(versionDao, times(3)).insert(any(SdlcVersionDO.class));
    }

    @Test
    void ensureBaselineSkipsWhenTheFlowAlreadyHasVersions() {
        when(versionDao.count(TENANT, SDLC)).thenReturn(2L);

        service.ensureBaseline(sdlc(SDLC), List.of(step(1, "analysis")), TENANT, USER);

        verify(versionDao, never()).insert(any(SdlcVersionDO.class));
        verify(versionDao, never()).findLatest(anyLong(), anyLong());
    }

    @Test
    void ensureBaselineRecordsThePreChangeConfigurationOnce() {
        when(versionDao.count(TENANT, SDLC)).thenReturn(0L);
        when(versionDao.findLatest(TENANT, SDLC)).thenReturn(null);

        service.ensureBaseline(sdlc(SDLC), List.of(step(1, "analysis")), TENANT, USER);

        ArgumentCaptor<SdlcVersionDO> captor = ArgumentCaptor.forClass(SdlcVersionDO.class);
        verify(versionDao).insert(captor.capture());
        assertEquals("BASELINE", captor.getValue().getChangeType());
        assertEquals("版本记录启用时的初始配置", captor.getValue().getChangeSummary());
        assertEquals(1, captor.getValue().getVersionNo());
    }

    @Test
    void listMapsCreatorNamesIncludingDeletedUsersAndMarksCurrentVersion() {
        SdlcVersionDO latest = version(7, "h7");
        latest.setCreatorId(5L);
        SdlcVersionDO older = version(6, "h6");
        older.setCreatorId(8L);
        when(versionDao.listPage(TENANT, SDLC, 0, 10)).thenReturn(List.of(latest, older));
        when(versionDao.count(TENANT, SDLC)).thenReturn(2L);
        when(versionDao.maxVersionNo(TENANT, SDLC)).thenReturn(7);
        UserDO nicknamed = new UserDO();
        nicknamed.setId(5L);
        nicknamed.setNickname("Nick");
        nicknamed.setUsername("nick-login");
        UserDO deleted = new UserDO();
        deleted.setId(8L);
        deleted.setUsername("bob");
        when(userDao.listByIdsIncludingDeleted(anyCollection())).thenReturn(List.of(nicknamed, deleted));

        var result = service.list(SDLC, TENANT, 1, 10);

        assertEquals(2, result.getTotal());
        assertEquals(1, result.getPageNum());
        assertEquals(10, result.getPageSize());
        assertTrue(result.getList().get(0).isCurrent());
        assertEquals("Nick", result.getList().get(0).getCreatorName());
        assertFalse(result.getList().get(1).isCurrent());
        assertEquals("bob", result.getList().get(1).getCreatorName());
    }

    @Test
    void listRejectsUnknownOrForeignFlowInsteadOfReturningEmptyPage() {
        when(sdlcDao.findById(999L)).thenReturn(null);

        BizException error = assertThrows(BizException.class, () -> service.list(999L, TENANT, 1, 10));

        assertEquals("16001", error.getCode());
        verify(versionDao, never()).listPage(anyLong(), anyLong(), anyInt(), anyInt());
        verify(versionDao, never()).count(anyLong(), anyLong());
    }

    @Test
    void listNormalizesPageAndCapsSize() {
        when(versionDao.listPage(anyLong(), anyLong(), anyInt(), anyInt())).thenReturn(List.of());
        when(versionDao.count(TENANT, SDLC)).thenReturn(0L);
        when(versionDao.maxVersionNo(TENANT, SDLC)).thenReturn(null);

        var first = service.list(SDLC, TENANT, 0, 0);
        assertEquals(1, first.getPageNum());
        assertEquals(10, first.getPageSize());
        verify(versionDao).listPage(TENANT, SDLC, 0, 10);

        var capped = service.list(SDLC, TENANT, 3, 1000);
        assertEquals(50, capped.getPageSize());
        verify(versionDao).listPage(TENANT, SDLC, 100, 50);
    }

    @Test
    void listSkipsUserLookupWhenNoRowHasACreator() {
        SdlcVersionDO row = version(3, "h3");
        row.setCreatorId(null);
        when(versionDao.listPage(TENANT, SDLC, 0, 10)).thenReturn(List.of(row));
        when(versionDao.count(TENANT, SDLC)).thenReturn(1L);
        when(versionDao.maxVersionNo(TENANT, SDLC)).thenReturn(3);

        var result = service.list(SDLC, TENANT, 1, 10);

        assertTrue(result.getList().get(0).isCurrent());
        assertNull(result.getList().get(0).getCreatorName());
        verify(userDao, never()).listByIdsIncludingDeleted(anyCollection());
    }

    @Test
    void getParsesStoredConfigurationAndResolvesDeletedCreator() {
        SdlcDO s = sdlc(SDLC);
        SdlcVersionDO row = version(4, "h4");
        row.setConfigurationJson(SdlcConfigurationSnapshot.of(s, List.of(step(1, "analysis"))).toJson());
        row.setCreatorId(8L);
        when(versionDao.findBySdlcAndNo(TENANT, SDLC, 4)).thenReturn(row);
        UserDO deleted = new UserDO();
        deleted.setId(8L);
        deleted.setNickname("历史昵称");
        when(userDao.findByIdIncludingDeleted(8L)).thenReturn(deleted);
        when(versionDao.maxVersionNo(TENANT, SDLC)).thenReturn(5);

        var detail = service.get(SDLC, 4, TENANT);

        assertEquals(4, detail.getVersionNo());
        assertFalse(detail.getCurrent());
        assertEquals("历史昵称", detail.getCreatorName());
        assertEquals("flow", detail.getConfiguration().getName());
        assertEquals(1, detail.getConfiguration().getSteps().size());
        assertEquals("analysis", detail.getConfiguration().getSteps().get(0).getName());
    }

    @Test
    void getMarksLatestVersionAsCurrent() {
        SdlcDO s = sdlc(SDLC);
        SdlcVersionDO row = version(5, "h5");
        row.setConfigurationJson(SdlcConfigurationSnapshot.of(s, List.of(step(1, "analysis"))).toJson());
        when(versionDao.findBySdlcAndNo(TENANT, SDLC, 5)).thenReturn(row);
        when(versionDao.maxVersionNo(TENANT, SDLC)).thenReturn(5);

        var detail = service.get(SDLC, 5, TENANT);

        assertTrue(detail.getCurrent());
    }

    @Test
    void getWithoutAnyLatestVersionRowIsNotCurrent() {
        SdlcDO s = sdlc(SDLC);
        SdlcVersionDO row = version(1, "h1");
        row.setConfigurationJson(SdlcConfigurationSnapshot.of(s, List.of(step(1, "analysis"))).toJson());
        when(versionDao.findBySdlcAndNo(TENANT, SDLC, 1)).thenReturn(row);
        when(versionDao.maxVersionNo(TENANT, SDLC)).thenReturn(null);

        var detail = service.get(SDLC, 1, TENANT);

        assertFalse(detail.getCurrent());
    }

    @Test
    void getThrowsVersionNotFound() {
        when(versionDao.findBySdlcAndNo(TENANT, SDLC, 99)).thenReturn(null);

        BizException error = assertThrows(BizException.class, () -> service.get(SDLC, 99, TENANT));

        assertEquals("16016", error.getCode());
    }

    @Test
    void getWrapsCorruptSnapshotAsSystemError() {
        SdlcVersionDO row = version(4, "h4");
        row.setConfigurationJson("{not-json");
        when(versionDao.findBySdlcAndNo(TENANT, SDLC, 4)).thenReturn(row);

        BizException error = assertThrows(BizException.class, () -> service.get(SDLC, 4, TENANT));

        assertEquals("10000", error.getCode());
    }

    @Test
    void latestVersionNoAndDeleteDelegateToDao() {
        when(versionDao.maxVersionNo(TENANT, SDLC)).thenReturn(6);

        assertEquals(6, service.latestVersionNo(SDLC, TENANT));

        service.deleteForSdlc(SDLC, TENANT);
        verify(versionDao).softDeleteBySdlc(TENANT, SDLC);
    }

    @Test
    void fillContentVersionNosBatchesOneAggregateQuery() {
        SdlcVO first = new SdlcVO();
        first.setId(1L);
        SdlcVO second = new SdlcVO();
        second.setId(2L);
        SdlcVersionNoRow row = new SdlcVersionNoRow();
        row.setSdlcId(1L);
        row.setVersionNo(3);
        when(versionDao.listLatestVersionNos(eq(TENANT), anyCollection())).thenReturn(List.of(row));

        service.fillContentVersionNos(List.of(first, second), TENANT);

        assertEquals(3, first.getContentVersionNo());
        assertNull(second.getContentVersionNo());
        verify(versionDao, times(1)).listLatestVersionNos(eq(TENANT), anyCollection());
    }

    @Test
    void fillContentVersionNosSkipsEmptyPage() {
        service.fillContentVersionNos(List.of(), TENANT);

        verify(versionDao, never()).listLatestVersionNos(anyLong(), anyCollection());
    }

    @Test
    void recordPersistsManualSourceByDefault() {
        when(versionDao.findLatest(TENANT, SDLC)).thenReturn(null);

        service.record(sdlc(SDLC), List.of(), "UPDATE_INFO", "更新", TENANT, USER);

        ArgumentCaptor<SdlcVersionDO> captor = ArgumentCaptor.forClass(SdlcVersionDO.class);
        verify(versionDao).insert(captor.capture());
        assertEquals(SdlcVersionService.SOURCE_MANUAL, captor.getValue().getChangeSource());
        assertNull(captor.getValue().getParentSdlcId());
        assertNull(captor.getValue().getParentVersionNo());
    }

    @Test
    void recordPersistsAiSourceAndParentVersion() {
        when(versionDao.findLatest(TENANT, SDLC)).thenReturn(null);

        service.record(sdlc(SDLC), List.of(), "CREATE", "创建流程（AI 生成）", TENANT, USER,
                false, SdlcVersionService.SOURCE_AI_GEN, 42L, 7);

        ArgumentCaptor<SdlcVersionDO> captor = ArgumentCaptor.forClass(SdlcVersionDO.class);
        verify(versionDao).insert(captor.capture());
        assertEquals(SdlcVersionService.SOURCE_AI_GEN, captor.getValue().getChangeSource());
        assertEquals(Long.valueOf(42L), captor.getValue().getParentSdlcId());
        assertEquals(Integer.valueOf(7), captor.getValue().getParentVersionNo());
    }

    @Test
    void listAndGetExposeChangeSourceAndParent() {
        SdlcVersionDO row = version(3, "h3");
        row.setChangeSource(SdlcVersionService.SOURCE_AI_GEN);
        row.setParentSdlcId(42L);
        row.setParentVersionNo(7);
        row.setConfigurationJson(configurationJson(snapshot("flow", stepSnap(1, "plan", "PLAN", "do plan"))));
        when(versionDao.listPage(TENANT, SDLC, 0, 10)).thenReturn(List.of(row));
        when(versionDao.count(TENANT, SDLC)).thenReturn(1L);
        when(versionDao.maxVersionNo(TENANT, SDLC)).thenReturn(3);
        when(versionDao.findBySdlcAndNo(TENANT, SDLC, 3)).thenReturn(row);

        var page = service.list(SDLC, TENANT, 1, 10);
        assertEquals(SdlcVersionService.SOURCE_AI_GEN, page.getList().get(0).getChangeSource());
        assertEquals(Long.valueOf(42L), page.getList().get(0).getParentSdlcId());
        assertEquals(Integer.valueOf(7), page.getList().get(0).getParentVersionNo());

        var detail = service.get(SDLC, 3, TENANT);
        assertEquals(SdlcVersionService.SOURCE_AI_GEN, detail.getChangeSource());
        assertEquals(Long.valueOf(42L), detail.getParentSdlcId());
        assertEquals(Integer.valueOf(7), detail.getParentVersionNo());
    }

    @Test
    void diffMarksAddedRemovedChangedAndReorderedSteps() {
        SdlcConfigurationSnapshot base = snapshot("flow",
                stepSnap(1, "plan", "PLAN", "old plan"),
                stepSnap(2, "code", "CODE", "do code"),
                stepSnap(3, "test", "TEST", "do test"));
        SdlcConfigurationSnapshot target = snapshot("flow",
                stepSnap(1, "code", "CODE", "do code"),
                stepSnap(2, "plan", "PLAN", "new plan"),
                stepSnap(4, "review", "REVIEW", "do review"));
        when(versionDao.findBySdlcAndNo(TENANT, SDLC, 1)).thenReturn(versionWith(1, base));
        when(versionDao.findBySdlcAndNo(TENANT, SDLC, 4)).thenReturn(versionWith(4, target));

        var diff = service.diff(SDLC, 1, 4, TENANT);

        assertEquals(1, diff.getAddedCount());
        assertEquals(1, diff.getRemovedCount());
        assertEquals(2, diff.getChangedCount());
        assertEquals(0, diff.getUnchangedCount());
        assertFalse(diff.isIdentical());
        var plan = diff.getSteps().stream().filter(s -> "plan".equals(s.getName())).findFirst().orElseThrow();
        assertEquals("CHANGED", plan.getStatus());
        assertTrue(plan.isOrderChanged());
        assertTrue(plan.getChanges().stream().anyMatch(c -> "instructionMd".equals(c.getField())
                && "old plan".equals(c.getBaseValue()) && "new plan".equals(c.getTargetValue())));
        var code = diff.getSteps().stream().filter(s -> "code".equals(s.getName())).findFirst().orElseThrow();
        assertEquals("CHANGED", code.getStatus());
        assertTrue(code.isOrderChanged());
        var review = diff.getSteps().stream().filter(s -> "review".equals(s.getName())).findFirst().orElseThrow();
        assertEquals("ADDED", review.getStatus());
        var test = diff.getSteps().stream().filter(s -> "test".equals(s.getName())).findFirst().orElseThrow();
        assertEquals("REMOVED", test.getStatus());
    }

    @Test
    void diffReportsIdenticalSnapshots() {
        SdlcConfigurationSnapshot snapshot = snapshot("flow", stepSnap(1, "plan", "PLAN", "do plan"));
        when(versionDao.findBySdlcAndNo(TENANT, SDLC, 1)).thenReturn(versionWith(1, snapshot));
        when(versionDao.findBySdlcAndNo(TENANT, SDLC, 2)).thenReturn(versionWith(2, snapshot));

        var diff = service.diff(SDLC, 1, 2, TENANT);

        assertTrue(diff.isIdentical());
        assertTrue(diff.getMetaChanges().isEmpty());
        assertEquals(1, diff.getUnchangedCount());
        assertEquals(0, diff.getChangedCount());
    }

    @Test
    void diffReportsMetaInformationChanges() {
        SdlcConfigurationSnapshot base = snapshot("old", stepSnap(1, "plan", "PLAN", "do plan"));
        SdlcConfigurationSnapshot target = snapshot("new", stepSnap(1, "plan", "PLAN", "do plan"));
        target.setWorkType("BUG");
        target.setStageTimingEnabled(true);
        target.setStatus("ENABLED");
        when(versionDao.findBySdlcAndNo(TENANT, SDLC, 1)).thenReturn(versionWith(1, base));
        when(versionDao.findBySdlcAndNo(TENANT, SDLC, 2)).thenReturn(versionWith(2, target));

        var diff = service.diff(SDLC, 1, 2, TENANT);

        var fields = diff.getMetaChanges().stream().map(f -> f.getField()).toList();
        assertTrue(fields.containsAll(List.of("name", "workType", "stageTimingEnabled", "status")));
        assertFalse(diff.isIdentical());
    }

    @Test
    void diffPairsStepsByNameWhenTheCodeChanged() {
        SdlcConfigurationSnapshot base = snapshot("flow", stepSnap(1, "plan", "OLD_CODE", "do plan"));
        SdlcConfigurationSnapshot target = snapshot("flow", stepSnap(1, "plan", "NEW_CODE", "do plan"));
        when(versionDao.findBySdlcAndNo(TENANT, SDLC, 1)).thenReturn(versionWith(1, base));
        when(versionDao.findBySdlcAndNo(TENANT, SDLC, 2)).thenReturn(versionWith(2, target));

        var diff = service.diff(SDLC, 1, 2, TENANT);

        assertEquals(0, diff.getAddedCount());
        assertEquals(0, diff.getRemovedCount());
        var plan = diff.getSteps().get(0);
        assertEquals("CHANGED", plan.getStatus());
        assertTrue(plan.getChanges().stream().anyMatch(c -> "code".equals(c.getField())));
    }

    @Test
    void diffRejectsMissingVersions() {
        when(versionDao.findBySdlcAndNo(TENANT, SDLC, 1))
                .thenReturn(versionWith(1, snapshot("flow", stepSnap(1, "plan", "PLAN", "do plan"))));
        when(versionDao.findBySdlcAndNo(TENANT, SDLC, 9)).thenReturn(null);

        BizException error = assertThrows(BizException.class, () -> service.diff(SDLC, 1, 9, TENANT));

        assertEquals("16016", error.getCode());
    }

    @Test
    void recordTreatsMissingOrBlankSourceAsManual() {
        when(versionDao.findLatest(TENANT, SDLC)).thenReturn(null);

        service.record(sdlc(SDLC), List.of(), "UPDATE_INFO", "a", TENANT, USER, false, null, null, null);
        service.record(sdlc(SDLC), List.of(), "UPDATE_INFO", "b", TENANT, USER, false, "  ", null, null);

        ArgumentCaptor<SdlcVersionDO> captor = ArgumentCaptor.forClass(SdlcVersionDO.class);
        verify(versionDao, times(2)).insert(captor.capture());
        assertEquals(SdlcVersionService.SOURCE_MANUAL, captor.getAllValues().get(0).getChangeSource());
        assertEquals(SdlcVersionService.SOURCE_MANUAL, captor.getAllValues().get(1).getChangeSource());
    }

    @Test
    void listMarksRowsNotCurrentWhenNoLatestVersionExists() {
        SdlcVersionDO row = version(1, "h1");
        when(versionDao.listPage(TENANT, SDLC, 0, 10)).thenReturn(List.of(row));
        when(versionDao.count(TENANT, SDLC)).thenReturn(1L);
        when(versionDao.maxVersionNo(TENANT, SDLC)).thenReturn(null);

        var result = service.list(SDLC, TENANT, 1, 10);

        assertFalse(result.getList().get(0).isCurrent());
    }

    @Test
    void diffWrapsCorruptStoredSnapshotAsSystemError() {
        when(versionDao.findBySdlcAndNo(TENANT, SDLC, 1))
                .thenReturn(versionWith(1, snapshot("flow", stepSnap(1, "plan", "PLAN", "do plan"))));
        SdlcVersionDO corrupt = version(2, "h2");
        corrupt.setConfigurationJson("{not-json");
        when(versionDao.findBySdlcAndNo(TENANT, SDLC, 2)).thenReturn(corrupt);

        BizException error = assertThrows(BizException.class, () -> service.diff(SDLC, 1, 2, TENANT));

        assertEquals("10000", error.getCode());
    }

    @Test
    void diffHandlesDuplicateNamesAndStepsWithoutCodes() {
        SdlcConfigurationSnapshot base = snapshot("flow",
                stepSnap(1, "plan", null, "first"),
                stepSnap(2, "plan", "  ", "second"),
                stepSnap(3, "gone", null, "removed"));
        SdlcConfigurationSnapshot target = snapshot("flow",
                stepSnap(1, "plan", null, "first"));
        when(versionDao.findBySdlcAndNo(TENANT, SDLC, 1)).thenReturn(versionWith(1, base));
        when(versionDao.findBySdlcAndNo(TENANT, SDLC, 2)).thenReturn(versionWith(2, target));

        var diff = service.diff(SDLC, 1, 2, TENANT);

        assertEquals(0, diff.getAddedCount());
        assertEquals(2, diff.getRemovedCount());
        assertEquals(1, diff.getUnchangedCount());
        assertFalse(diff.isIdentical());
    }

    @Test
    void diffWithOnlyAnAddedStepIsNotIdentical() {
        SdlcConfigurationSnapshot base = snapshot("flow");
        SdlcConfigurationSnapshot target = snapshot("flow", stepSnap(1, "plan", "PLAN", "do plan"));
        when(versionDao.findBySdlcAndNo(TENANT, SDLC, 1)).thenReturn(versionWith(1, base));
        when(versionDao.findBySdlcAndNo(TENANT, SDLC, 2)).thenReturn(versionWith(2, target));

        var diff = service.diff(SDLC, 1, 2, TENANT);

        assertTrue(diff.getMetaChanges().isEmpty());
        assertEquals(1, diff.getAddedCount());
        assertFalse(diff.isIdentical());
    }

    private SdlcConfigurationSnapshot snapshot(String name, SdlcConfigurationSnapshot.Step... steps) {
        SdlcConfigurationSnapshot snapshot = new SdlcConfigurationSnapshot();
        snapshot.setName(name);
        snapshot.setDescription("desc");
        snapshot.setWorkType("REQ");
        snapshot.setStatus("DRAFT");
        snapshot.setSteps(new java.util.ArrayList<>(List.of(steps)));
        return snapshot;
    }

    private SdlcConfigurationSnapshot.Step stepSnap(int order, String name, String code, String instruction) {
        SdlcConfigurationSnapshot.Step step = new SdlcConfigurationSnapshot.Step();
        step.setStepOrder(order);
        step.setName(name);
        step.setKind("analysis");
        step.setCode(code);
        step.setInstructionMd(instruction);
        step.setRequired(Boolean.TRUE);
        return step;
    }

    private String configurationJson(SdlcConfigurationSnapshot snapshot) {
        return snapshot.toJson();
    }

    private SdlcVersionDO versionWith(int versionNo, SdlcConfigurationSnapshot snapshot) {
        SdlcVersionDO row = version(versionNo, "h" + versionNo);
        row.setConfigurationJson(snapshot.toJson());
        return row;
    }
}