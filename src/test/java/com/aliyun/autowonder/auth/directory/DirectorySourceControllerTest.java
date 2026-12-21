package com.aliyun.autowonder.auth.directory;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.aliyun.autowonder.access.SystemAdminService;
import com.aliyun.autowonder.auth.directory.dto.DirectorySnapshotVO;
import com.aliyun.autowonder.auth.directory.dto.DirectorySourceVO;
import com.aliyun.autowonder.auth.directory.dto.UpdateDirectorySourceRequest;
import com.aliyun.autowonder.common.result.Result;
import com.aliyun.autowonder.context.AutoWonderContext;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;

import java.util.List;
import java.util.Map;

/**
 * Every directory route is platform-admin gated before any read or write happens; the source list
 * is wrapped under the {@code items} key the console expects.
 */
class DirectorySourceControllerTest {

    private static final long ADMIN_ID = 10000L;
    private static final String ADMIN_ACTION = "查看企业目录";

    private final DirectorySourceService directorySourceService =
            mock(DirectorySourceService.class);
    private final DirectorySnapshotService directorySnapshotService =
            mock(DirectorySnapshotService.class);
    private final SystemAdminService systemAdminService = mock(SystemAdminService.class);
    private final DirectorySourceController controller =
            new DirectorySourceController(
                    directorySourceService, directorySnapshotService, systemAdminService);

    @AfterEach
    void cleanup() {
        AutoWonderContext.destroy();
    }

    @Test
    void sourcesAreGatedAndWrappedUnderItems() {
        AutoWonderContext.get().setUserId(ADMIN_ID);
        DirectorySourceVO item = new DirectorySourceVO();
        item.setId(7L);
        item.setName("Feishu Corp");
        when(directorySourceService.listSourceDetails()).thenReturn(List.of(item));

        Result<Map<String, Object>> result = controller.sources();

        InOrder order = inOrder(systemAdminService, directorySourceService);
        order.verify(systemAdminService).requireSystemAdmin(ADMIN_ID, ADMIN_ACTION);
        order.verify(directorySourceService).listSourceDetails();
        assertEquals(List.of(item), result.getData().get("items"));
    }

    @Test
    void sourceDetailIsGatedAndDelegates() {
        AutoWonderContext.get().setUserId(ADMIN_ID);
        DirectorySourceVO vo = new DirectorySourceVO();
        when(directorySourceService.getSource(7L)).thenReturn(vo);

        Result<DirectorySourceVO> result = controller.source(7L);

        InOrder order = inOrder(systemAdminService, directorySourceService);
        order.verify(systemAdminService).requireSystemAdmin(ADMIN_ID, "查看企业目录来源");
        order.verify(directorySourceService).getSource(7L);
        assertSame(vo, result.getData());
    }

    @Test
    void sourceUpdateIsGatedAndDelegates() {
        AutoWonderContext.get().setUserId(ADMIN_ID);
        DirectorySourceVO vo = new DirectorySourceVO();
        UpdateDirectorySourceRequest request = new UpdateDirectorySourceRequest();
        request.setEnabled(0);
        when(directorySourceService.updateSource(7L, request)).thenReturn(vo);

        Result<DirectorySourceVO> result = controller.updateSource(7L, request);

        InOrder order = inOrder(systemAdminService, directorySourceService);
        order.verify(systemAdminService).requireSystemAdmin(ADMIN_ID, "更新企业目录来源");
        order.verify(directorySourceService).updateSource(7L, request);
        assertSame(vo, result.getData());
    }

    @Test
    void snapshotIsGatedAndDelegates() {
        AutoWonderContext.get().setUserId(ADMIN_ID);
        DirectorySnapshotVO snapshot = new DirectorySnapshotVO();
        when(directorySnapshotService.snapshot(7L)).thenReturn(snapshot);

        Result<DirectorySnapshotVO> result = controller.snapshot(7L);

        InOrder order = inOrder(systemAdminService, directorySnapshotService);
        order.verify(systemAdminService).requireSystemAdmin(ADMIN_ID, ADMIN_ACTION);
        order.verify(directorySnapshotService).snapshot(7L);
        assertSame(snapshot, result.getData());
    }
}
