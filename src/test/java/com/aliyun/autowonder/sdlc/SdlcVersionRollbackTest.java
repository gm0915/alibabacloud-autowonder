package com.aliyun.autowonder.sdlc;

import com.aliyun.autowonder.agent.AgentDao;
import com.aliyun.autowonder.agent.AgentVersionDao;
import com.aliyun.autowonder.common.error.BizException;
import com.aliyun.autowonder.sdlc.dto.SdlcVO;
import com.aliyun.autowonder.statemachine.StatusNodeDao;
import com.aliyun.autowonder.user.UserDao;
import com.aliyun.autowonder.workitem.WorkitemDao;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class SdlcVersionRollbackTest {

    static final long TENANT = 100L;
    static final long SDLC = 9L;
    static final long USER = 7L;

    SdlcDao sdlcDao;
    SdlcStepDao stepDao;
    SdlcVersionDao versionDao;
    UserDao userDao;
    SdlcService service;
    SdlcDO current;
    List<SdlcStepDO> liveSteps;
    List<SdlcStepDO> insertedSteps;
    AtomicLong stepIds;

    @BeforeEach
    void setUp() {
        sdlcDao = mock(SdlcDao.class);
        stepDao = mock(SdlcStepDao.class);
        versionDao = mock(SdlcVersionDao.class);
        userDao = mock(UserDao.class);
        SdlcVersionService versionService = new SdlcVersionService(versionDao, sdlcDao, userDao);
        service = new SdlcService(sdlcDao, stepDao, mock(StatusNodeDao.class), mock(WorkitemDao.class),
                mock(AgentVersionDao.class), mock(AgentDao.class), versionService);

        current = new SdlcDO();
        current.setId(SDLC);
        current.setTenantId(TENANT);
        current.setName("current");
        current.setDescription("current desc");
        current.setWorkType("REQ");
        current.setStatus("ENABLED");
        current.setEntryStepId(55L);
        current.setVersion(3);
        liveSteps = new ArrayList<>();
        insertedSteps = new ArrayList<>();
        stepIds = new AtomicLong(900L);

        when(sdlcDao.findByIdForUpdate(SDLC, TENANT)).thenReturn(current);
        when(sdlcDao.findById(SDLC)).thenReturn(current);
        when(stepDao.listBySdlcForUpdate(SDLC, TENANT)).thenAnswer(call -> liveSteps);
        when(stepDao.listBySdlc(SDLC)).thenAnswer(call -> insertedSteps);
        when(stepDao.softDelete(anyLong(), anyLong(), anyLong(), anyInt(), anyLong())).thenReturn(1);
        when(stepDao.minNegativeOrderForUpdate(SDLC, TENANT)).thenReturn(null);
        when(stepDao.negativeOrdersForUpdate(anyLong(), anyLong(), anyLong(), anyInt())).thenReturn(List.of());
        doAnswer(call -> {
            SdlcStepDO inserted = call.getArgument(0);
            inserted.setId(stepIds.getAndIncrement());
            insertedSteps.add(inserted);
            return null;
        }).when(stepDao).insert(any(SdlcStepDO.class));
        when(versionDao.findLatest(TENANT, SDLC)).thenReturn(null);
    }

    private SdlcVersionDO targetVersion(int versionNo, SdlcConfigurationSnapshot snapshot) {
        SdlcVersionDO row = new SdlcVersionDO();
        row.setId(5000L + versionNo);
        row.setTenantId(TENANT);
        row.setSdlcId(SDLC);
        row.setVersionNo(versionNo);
        row.setChangeType("UPDATE_STEP");
        row.setStatusAtCapture("DISABLED");
        row.setConfigurationJson(snapshot.toJson());
        return row;
    }

    private SdlcConfigurationSnapshot snapshot(String name, String status, SdlcConfigurationSnapshot.Step... steps) {
        SdlcConfigurationSnapshot snapshot = new SdlcConfigurationSnapshot();
        snapshot.setName(name);
        snapshot.setDescription("snapshot desc");
        snapshot.setWorkType("TASK");
        snapshot.setStageTimingEnabled(true);
        snapshot.setStatus(status);
        snapshot.setSteps(new ArrayList<>(List.of(steps)));
        return snapshot;
    }

    private SdlcConfigurationSnapshot.Step snapshotStep(int order, String name) {
        SdlcConfigurationSnapshot.Step step = new SdlcConfigurationSnapshot.Step();
        step.setStepOrder(order);
        step.setName(name);
        step.setKind("analysis");
        step.setInstructionMd("do " + name);
        step.setChecklistJson("[\"done\"]");
        step.setGatePolicyJson("{\"evidenceRequired\":true}");
        step.setRequired(null);
        step.setTimeoutSeconds(300);
        step.setRetryBudget(2);
        step.setCode("CODE_" + order);
        step.setHandlerType("AGENT");
        step.setHandlerRoleRef("AW_FS_DEV");
        step.setStatusOnEnterCode("IN_PROGRESS");
        step.setOnSuccess("{\"action\":\"NEXT_STEP\"}");
        step.setOnFail("{\"action\":\"STOP\"}");
        return step;
    }

    private SdlcStepDO liveStep(long id, int order, String name) {
        SdlcStepDO step = new SdlcStepDO();
        step.setId(id);
        step.setTenantId(TENANT);
        step.setSdlcId(SDLC);
        step.setStepOrder(order);
        step.setName(name);
        return step;
    }

    private void stubUpdateSuccess() {
        when(sdlcDao.updateContentAndEntry(eq(SDLC), eq(TENANT), any(), any(), any(), anyBoolean(),
                any(), anyInt(), eq(USER))).thenAnswer(call -> {
                    current.setName(call.getArgument(2));
                    current.setDescription(call.getArgument(3));
                    current.setWorkType(call.getArgument(4));
                    current.setStageTimingEnabled(call.getArgument(5));
                    current.setEntryStepId(call.getArgument(6));
                    current.setVersion(current.getVersion() + 1);
                    return 1;
                });
    }

    @Test
    void rollbackRestoresInfoStepsAndEntryWhileKeepingStatus() {
        stubUpdateSuccess();
        liveSteps.add(liveStep(10L, 1, "old-one"));
        liveSteps.add(liveStep(11L, 2, "old-two"));
        SdlcConfigurationSnapshot snapshot = snapshot("restored", "DISABLED",
                snapshotStep(2, "code"), snapshotStep(1, "plan"));
        when(versionDao.findBySdlcAndNo(TENANT, SDLC, 2)).thenReturn(targetVersion(2, snapshot));

        SdlcVO result = service.rollback(SDLC, 2, TENANT, USER);

        assertEquals("restored", result.getName());
        assertEquals("ENABLED", current.getStatus());
        assertEquals(2, insertedSteps.size());
        assertEquals(1, insertedSteps.get(0).getStepOrder());
        assertEquals("plan", insertedSteps.get(0).getName());
        assertEquals(2, insertedSteps.get(1).getStepOrder());
        SdlcStepDO first = insertedSteps.get(0);
        assertEquals(Long.valueOf(TENANT), first.getTenantId());
        assertEquals(Long.valueOf(USER), first.getCreatorId());
        assertEquals(Boolean.TRUE, first.getRequired());
        assertEquals("do plan", first.getInstructionMd());
        assertEquals("[\"done\"]", first.getChecklistJson());
        assertEquals("{\"evidenceRequired\":true}", first.getGatePolicyJson());
        assertEquals(Integer.valueOf(300), first.getTimeoutSeconds());
        assertEquals("CODE_1", first.getCode());
        assertEquals("AW_FS_DEV", first.getHandlerRoleRef());
        assertEquals(Long.valueOf(first.getId()), current.getEntryStepId());

        verify(stepDao).softDelete(10L, TENANT, SDLC, -1, USER);
        verify(stepDao).softDelete(11L, TENANT, SDLC, -2, USER);

        ArgumentCaptor<String> name = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<Boolean> timing = ArgumentCaptor.forClass(Boolean.class);
        ArgumentCaptor<Long> entry = ArgumentCaptor.forClass(Long.class);
        verify(sdlcDao).updateContentAndEntry(eq(SDLC), eq(TENANT), name.capture(), eq("snapshot desc"),
                eq("TASK"), timing.capture(), entry.capture(), eq(3), eq(USER));
        assertEquals("restored", name.getValue());
        assertEquals(Boolean.TRUE, timing.getValue());
        assertEquals(first.getId(), entry.getValue());

        ArgumentCaptor<SdlcVersionDO> version = ArgumentCaptor.forClass(SdlcVersionDO.class);
        verify(versionDao).insert(version.capture());
        assertEquals("ROLLBACK", version.getValue().getChangeType());
        assertEquals("回退到 v2", version.getValue().getChangeSummary());
        assertEquals("ENABLED", version.getValue().getStatusAtCapture());
        assertEquals(1, version.getValue().getVersionNo());
    }

    @Test
    void rollbackKeepsOriginalEntryStepWhenFlowIsNotEnabled() {
        stubUpdateSuccess();
        current.setStatus("DISABLED");
        current.setEntryStepId(55L);
        when(versionDao.findBySdlcAndNo(TENANT, SDLC, 3)).thenReturn(targetVersion(3, snapshot("empty", "DISABLED")));

        SdlcVO result = service.rollback(SDLC, 3, TENANT, USER);

        assertEquals("empty", result.getName());
        assertTrue(insertedSteps.isEmpty());
        assertEquals(Long.valueOf(55L), current.getEntryStepId());
        verify(stepDao, never()).softDelete(anyLong(), anyLong(), anyLong(), anyInt(), anyLong());

        ArgumentCaptor<SdlcVersionDO> version = ArgumentCaptor.forClass(SdlcVersionDO.class);
        verify(versionDao).insert(version.capture());
        assertEquals("DISABLED", version.getValue().getStatusAtCapture());
    }

    @Test
    void rollbackRejectsEmptySnapshotForEnabledFlowWithoutWrites() {
        when(versionDao.findBySdlcAndNo(TENANT, SDLC, 4)).thenReturn(targetVersion(4, snapshot("empty", "DISABLED")));

        BizException error = assertThrows(BizException.class, () -> service.rollback(SDLC, 4, TENANT, USER));

        assertEquals("16017", error.getCode());
        verify(stepDao, never()).softDelete(anyLong(), anyLong(), anyLong(), anyInt(), anyLong());
        verify(stepDao, never()).insert(any(SdlcStepDO.class));
        verify(sdlcDao, never()).updateContentAndEntry(anyLong(), anyLong(), any(), any(), any(),
                anyBoolean(), any(), anyInt(), anyLong());
        verify(versionDao, never()).insert(any(SdlcVersionDO.class));
    }

    @Test
    void rollbackRejectsUnknownVersion() {
        when(versionDao.findBySdlcAndNo(TENANT, SDLC, 99)).thenReturn(null);

        BizException error = assertThrows(BizException.class, () -> service.rollback(SDLC, 99, TENANT, USER));

        assertEquals("16016", error.getCode());
    }

    @Test
    void rollbackRejectsUnknownFlow() {
        when(sdlcDao.findByIdForUpdate(SDLC, TENANT)).thenReturn(null);

        BizException error = assertThrows(BizException.class, () -> service.rollback(SDLC, 1, TENANT, USER));

        assertEquals("16001", error.getCode());
        verify(versionDao, never()).findBySdlcAndNo(anyLong(), anyLong(), anyInt());
    }

    @Test
    void rollbackSurfacesOptimisticLockConflict() {
        liveSteps.add(liveStep(10L, 1, "old"));
        SdlcConfigurationSnapshot snapshot = snapshot("target", "ENABLED", snapshotStep(1, "plan"));
        when(versionDao.findBySdlcAndNo(TENANT, SDLC, 2)).thenReturn(targetVersion(2, snapshot));
        when(sdlcDao.updateContentAndEntry(anyLong(), anyLong(), any(), any(), any(), anyBoolean(),
                any(), anyInt(), anyLong())).thenReturn(0);

        BizException error = assertThrows(BizException.class, () -> service.rollback(SDLC, 2, TENANT, USER));

        assertEquals("16013", error.getCode());
        verify(versionDao, never()).insert(any(SdlcVersionDO.class));
    }

    @Test
    void rollbackRequiresVersionNumber() {
        BizException error = assertThrows(BizException.class, () -> service.rollback(SDLC, null, TENANT, USER));

        assertEquals("10001", error.getCode());
        verifyNoInteractions(sdlcDao, stepDao, versionDao);
    }

    @Test
    void rollbackWrapsCorruptSnapshotAsSystemError() {
        SdlcVersionDO row = targetVersion(2, snapshot("x", "ENABLED"));
        row.setConfigurationJson("{broken");
        when(versionDao.findBySdlcAndNo(TENANT, SDLC, 2)).thenReturn(row);

        BizException error = assertThrows(BizException.class, () -> service.rollback(SDLC, 2, TENANT, USER));

        assertEquals("10000", error.getCode());
    }

    @Test
    void deletingFlowAlsoSoftDeletesItsVersions() {
        when(sdlcDao.softDelete(SDLC, TENANT, 3, USER)).thenReturn(1);

        service.delete(SDLC, TENANT, USER);

        verify(versionDao).softDeleteBySdlc(TENANT, SDLC);
    }
}