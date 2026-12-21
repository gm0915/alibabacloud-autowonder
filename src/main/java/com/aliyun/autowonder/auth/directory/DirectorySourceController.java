package com.aliyun.autowonder.auth.directory;

import com.aliyun.autowonder.access.SystemAdminService;
import com.aliyun.autowonder.auth.directory.dto.DirectorySnapshotVO;
import com.aliyun.autowonder.auth.directory.dto.DirectorySourceVO;
import com.aliyun.autowonder.auth.directory.dto.UpdateDirectorySourceRequest;
import com.aliyun.autowonder.common.result.Result;
import com.aliyun.autowonder.context.AutoWonderContext;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 平台管理「企业目录」面：来源列表、脱敏详情、按来源的启停/关联写入与快照预览。 全局平台能力，不走 {@code @RequireWorkspaceAccess}，每个接口先执行 {@link
 * SystemAdminService} 校验；凭据摘要等敏感字段不进入任何响应。
 */
@RestController
@RequestMapping("/api/platform/directory")
public class DirectorySourceController {

    private static final String ADMIN_ACTION = "查看企业目录";

    private final DirectorySourceService directorySourceService;
    private final DirectorySnapshotService directorySnapshotService;
    private final SystemAdminService systemAdminService;

    public DirectorySourceController(
            DirectorySourceService directorySourceService,
            DirectorySnapshotService directorySnapshotService,
            SystemAdminService systemAdminService) {
        this.directorySourceService = directorySourceService;
        this.directorySnapshotService = directorySnapshotService;
        this.systemAdminService = systemAdminService;
    }

    @GetMapping("/sources")
    public Result<Map<String, Object>> sources() {
        requireAdmin(ADMIN_ACTION);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("items", directorySourceService.listSourceDetails());
        return Result.ok(body);
    }

    @GetMapping("/sources/{id}")
    public Result<DirectorySourceVO> source(@PathVariable("id") Long id) {
        requireAdmin("查看企业目录来源");
        return Result.ok(directorySourceService.getSource(id));
    }

    @PutMapping("/sources/{id}")
    public Result<DirectorySourceVO> updateSource(
            @PathVariable("id") Long id,
            @RequestBody(required = false) UpdateDirectorySourceRequest request) {
        requireAdmin("更新企业目录来源");
        return Result.ok(directorySourceService.updateSource(id, request));
    }

    @GetMapping("/sources/{id}/snapshot")
    public Result<DirectorySnapshotVO> snapshot(@PathVariable("id") Long id) {
        requireAdmin(ADMIN_ACTION);
        return Result.ok(directorySnapshotService.snapshot(id));
    }

    private void requireAdmin(String action) {
        systemAdminService.requireSystemAdmin(AutoWonderContext.get().getUserId(), action);
    }
}
