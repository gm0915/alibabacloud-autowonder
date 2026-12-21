package com.aliyun.autowonder.sdlc;

import com.aliyun.autowonder.common.error.BizException;
import com.aliyun.autowonder.common.result.PageResult;
import com.aliyun.autowonder.context.AutoWonderContext;
import com.aliyun.autowonder.sdlc.dto.ImportSdlcRequest;
import com.aliyun.autowonder.sdlc.dto.RollbackRequest;
import com.aliyun.autowonder.sdlc.dto.SdlcExportVO;
import com.aliyun.autowonder.sdlc.dto.SdlcVO;
import com.aliyun.autowonder.sdlc.dto.SdlcVersionSummaryVO;
import com.aliyun.autowonder.sdlc.dto.SdlcVersionVO;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class SdlcControllerTest {

    static final long TENANT = 100L;
    static final long USER = 7L;

    SdlcService sdlcService;
    SdlcVersionService versionService;
    SdlcController controller;

    @BeforeEach
    void setUp() {
        sdlcService = mock(SdlcService.class);
        versionService = mock(SdlcVersionService.class);
        controller = new SdlcController(sdlcService, versionService);
        AutoWonderContext.get().setUserId(USER);
        AutoWonderContext.get().setCurrentWorkspaceId(TENANT);
    }

    @AfterEach
    void tearDown() {
        AutoWonderContext.destroy();
    }

    @Test
    void listVersionsDelegatesWithPagingAndWorkspaceScope() {
        SdlcVersionSummaryVO summary = new SdlcVersionSummaryVO();
        PageResult<SdlcVersionSummaryVO> page = new PageResult<>(List.of(summary), 1, 2, 10);
        when(versionService.list(9L, TENANT, 2, 10)).thenReturn(page);

        assertSame(page, controller.listVersions(9L, 2, 10).getData());
        verify(versionService).list(9L, TENANT, 2, 10);
    }

    @Test
    void getVersionDelegatesWithWorkspaceScope() {
        SdlcVersionVO detail = new SdlcVersionVO();
        when(versionService.get(9L, 3, TENANT)).thenReturn(detail);

        assertSame(detail, controller.getVersion(9L, 3).getData());
    }

    @Test
    void rollbackDelegatesVersionAndOperator() {
        SdlcVO rolledBack = new SdlcVO();
        rolledBack.setId(9L);
        when(sdlcService.rollback(9L, 3, TENANT, USER)).thenReturn(rolledBack);
        RollbackRequest request = new RollbackRequest();
        request.setVersionNo(3);

        assertSame(rolledBack, controller.rollback(9L, request).getData());
        verify(sdlcService).rollback(9L, 3, TENANT, USER);
    }

    @Test
    void diffVersionsDelegatesWithWorkspaceScope() {
        var diff = new com.aliyun.autowonder.sdlc.dto.SdlcVersionDiffVO();
        when(versionService.diff(9L, 1, 4, TENANT)).thenReturn(diff);

        assertSame(diff, controller.diffVersions(9L, 1, 4).getData());
        verify(versionService).diff(9L, 1, 4, TENANT);
    }

    @Test
    void diffVersionsRequiresBothVersionNumbers() {
        BizException missingBase = assertThrows(BizException.class, () -> controller.diffVersions(9L, null, 4));
        BizException missingTarget = assertThrows(BizException.class, () -> controller.diffVersions(9L, 1, null));

        assertEquals("10001", missingBase.getCode());
        assertEquals("10001", missingTarget.getCode());
        verify(versionService, never()).diff(anyLong(), anyInt(), anyInt(), anyLong());
    }

    @Test
    void exportDelegatesWithWorkspaceScope() {
        SdlcExportVO export = new SdlcExportVO();
        when(sdlcService.exportConfiguration(9L, TENANT)).thenReturn(export);

        assertSame(export, controller.exportConfiguration(9L).getData());
        verify(sdlcService).exportConfiguration(9L, TENANT);
    }

    @Test
    void importDelegatesPayloadOperatorAndWorkspace() {
        ImportSdlcRequest request = new ImportSdlcRequest();
        SdlcVO created = new SdlcVO();
        created.setId(55L);
        when(sdlcService.importSdlc(request, TENANT, USER)).thenReturn(created);

        assertSame(created, controller.importSdlc(request).getData());
        verify(sdlcService).importSdlc(request, TENANT, USER);
    }

    @Test
    void missingUserIsUnauthorized() {
        AutoWonderContext.get().setUserId(null);
        RollbackRequest request = new RollbackRequest();
        request.setVersionNo(3);

        BizException error = assertThrows(BizException.class, () -> controller.rollback(9L, request));

        assertEquals("10401", error.getCode());
    }

    @Test
    void missingWorkspaceIsRejected() {
        AutoWonderContext.get().setCurrentWorkspaceId(null);

        BizException error = assertThrows(BizException.class, () -> controller.getVersion(9L, 1));

        assertEquals("11001", error.getCode());
    }
}