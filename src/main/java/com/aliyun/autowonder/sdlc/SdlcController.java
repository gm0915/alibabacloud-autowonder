package com.aliyun.autowonder.sdlc;

import com.aliyun.autowonder.common.error.BizException;
import com.aliyun.autowonder.common.error.ErrorCode;
import com.aliyun.autowonder.common.result.Result;
import com.aliyun.autowonder.common.result.PageResult;
import com.aliyun.autowonder.context.AutoWonderContext;
import com.aliyun.autowonder.access.WorkspaceAccessLevel;
import com.aliyun.autowonder.access.RequireWorkspaceAccess;
import com.aliyun.autowonder.sdlc.dto.*;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/api/sdlcs")
@RequireWorkspaceAccess(value = WorkspaceAccessLevel.READ_ONLY, action = "查看SDLC流程", actionKey = "access.action.view_sdlc_workflows")
public class SdlcController {

    private final SdlcService sdlcService;
    private final SdlcVersionService sdlcVersionService;

    public SdlcController(SdlcService sdlcService, SdlcVersionService sdlcVersionService) {
        this.sdlcService = sdlcService;
        this.sdlcVersionService = sdlcVersionService;
    }

    @PostMapping
    @RequireWorkspaceAccess(value = WorkspaceAccessLevel.READ_WRITE, action = "创建SDLC流程", actionKey = "access.action.create_an_sdlc_workflow")
    public Result<SdlcVO> create(@RequestBody CreateSdlcRequest req) {
        return Result.ok(sdlcService.create(req, currentWorkspaceId(), currentUserId()));
    }

    @GetMapping("/{id}")
    public Result<SdlcVO> get(@PathVariable("id") Long id) {
        return Result.ok(sdlcService.get(id));
    }

    @GetMapping
    public Result<List<SdlcVO>> list(
            @RequestParam(value = "workType", required = false) String workType,
            @RequestParam(value = "status", required = false) String status,
            @RequestParam(value = "squadIds", required = false) List<Long> squadIds,
            @RequestParam(value = "page", defaultValue = "1") int page,
            @RequestParam(value = "size", defaultValue = "20") int size) {
        return Result.ok(sdlcService.list(currentWorkspaceId(), workType, status, squadIds, page, size));
    }

    // Keep the array endpoint for existing integrations and reference-data consumers.
    @GetMapping("/page")
    public Result<PageResult<SdlcVO>> listPage(
            @RequestParam(value = "workType", required = false) String workType,
            @RequestParam(value = "status", required = false) String status,
            @RequestParam(value = "squadIds", required = false) List<Long> squadIds,
            @RequestParam(value = "page", defaultValue = "1") int page,
            @RequestParam(value = "size", defaultValue = "20") int size) {
        return Result.ok(sdlcService.listPage(currentWorkspaceId(), workType, status, squadIds, page, size));
    }

    @PutMapping("/{id}")
    @RequireWorkspaceAccess(value = WorkspaceAccessLevel.READ_WRITE, action = "更新SDLC流程", actionKey = "access.action.update_an_sdlc_workflow")
    public Result<SdlcVO> update(@PathVariable("id") Long id, @RequestBody UpdateSdlcRequest req) {
        return Result.ok(sdlcService.update(id, req, currentWorkspaceId(), currentUserId()));
    }

    @DeleteMapping("/{id}")
    @RequireWorkspaceAccess(value = WorkspaceAccessLevel.READ_WRITE, action = "删除SDLC流程", actionKey = "access.action.delete_an_sdlc_workflow")
    public Result<Void> delete(@PathVariable("id") Long id) {
        sdlcService.delete(id, currentWorkspaceId(), currentUserId());
        return Result.ok(null);
    }

    @PostMapping("/{id}/steps")
    @RequireWorkspaceAccess(value = WorkspaceAccessLevel.READ_WRITE, action = "添加SDLC步骤", actionKey = "access.action.add_an_sdlc_step")
    public Result<StepVO> addStep(@PathVariable("id") Long id, @RequestBody CreateStepRequest req) {
        return Result.ok(sdlcService.addStep(id, req, currentWorkspaceId(), currentUserId()));
    }

    @PutMapping("/{id}/steps/{stepId}")
    @RequireWorkspaceAccess(value = WorkspaceAccessLevel.READ_WRITE, action = "更新SDLC步骤", actionKey = "access.action.update_an_sdlc_step")
    public Result<StepVO> updateStep(@PathVariable("id") Long id,
                                     @PathVariable("stepId") Long stepId,
                                     @RequestBody UpdateStepRequest req) {
        return Result.ok(sdlcService.updateStep(id, stepId, req, currentWorkspaceId(), currentUserId()));
    }

    @DeleteMapping("/{id}/steps/{stepId}")
    @RequireWorkspaceAccess(value = WorkspaceAccessLevel.READ_WRITE, action = "删除SDLC步骤", actionKey = "access.action.delete_an_sdlc_step")
    public Result<Void> deleteStep(@PathVariable("id") Long id, @PathVariable("stepId") Long stepId) {
        sdlcService.deleteStep(id, stepId, currentWorkspaceId(), currentUserId());
        return Result.ok(null);
    }

    @PutMapping("/{id}/steps/reorder")
    @RequireWorkspaceAccess(value = WorkspaceAccessLevel.READ_WRITE, action = "重排SDLC步骤", actionKey = "access.action.reorder_sdlc_steps")
    public Result<Void> reorder(@PathVariable("id") Long id, @RequestBody ReorderRequest req) {
        sdlcService.reorderSteps(id, req, currentWorkspaceId(), currentUserId());
        return Result.ok(null);
    }

    @PostMapping("/{id}/enable")
    @RequireWorkspaceAccess(value = WorkspaceAccessLevel.READ_WRITE, action = "启用SDLC流程", actionKey = "access.action.enable_an_sdlc_workflow")
    public Result<SdlcVO> enable(@PathVariable("id") Long id,
                                 @RequestParam(value = "statusTemplateId", required = false) Long statusTemplateId) {
        return Result.ok(sdlcService.enable(id, statusTemplateId, currentWorkspaceId(), currentUserId()));
    }

    @PostMapping("/{id}/disable")
    @RequireWorkspaceAccess(value = WorkspaceAccessLevel.READ_WRITE, action = "停用SDLC流程", actionKey = "access.action.disable_an_sdlc_workflow")
    public Result<Void> disable(@PathVariable("id") Long id) {
        sdlcService.disable(id, currentWorkspaceId(), currentUserId());
        return Result.ok(null);
    }

    @GetMapping("/{id}/versions")
    public Result<PageResult<SdlcVersionSummaryVO>> listVersions(
            @PathVariable("id") Long id,
            @RequestParam(value = "page", defaultValue = "1") int page,
            @RequestParam(value = "size", defaultValue = "10") int size) {
        return Result.ok(sdlcVersionService.list(id, currentWorkspaceId(), page, size));
    }

    @GetMapping("/{id}/versions/{versionNo}")
    public Result<SdlcVersionVO> getVersion(@PathVariable("id") Long id,
                                            @PathVariable("versionNo") int versionNo) {
        return Result.ok(sdlcVersionService.get(id, versionNo, currentWorkspaceId()));
    }

    @GetMapping("/{id}/versions/diff")
    public Result<SdlcVersionDiffVO> diffVersions(@PathVariable("id") Long id,
                                                  @RequestParam(value = "base", required = false) Integer base,
                                                  @RequestParam(value = "target", required = false) Integer target) {
        if (base == null || target == null) {
            throw BizException.keyed(ErrorCode.PARAM_INVALID, "sdlc.diff.params_required",
                    null, "base and target version numbers are required");
        }
        return Result.ok(sdlcVersionService.diff(id, base, target, currentWorkspaceId()));
    }

    /** 导出为可移植 JSON；读取操作沿用类级 READ_ONLY 权限。 */
    @GetMapping("/{id}/export")
    public Result<SdlcExportVO> exportConfiguration(@PathVariable("id") Long id) {
        return Result.ok(sdlcService.exportConfiguration(id, currentWorkspaceId()));
    }

    @PostMapping("/import")
    @RequireWorkspaceAccess(value = WorkspaceAccessLevel.READ_WRITE, action = "导入SDLC流程", actionKey = "access.action.import_an_sdlc_workflow")
    public Result<SdlcVO> importSdlc(@RequestBody ImportSdlcRequest req) {
        return Result.ok(sdlcService.importSdlc(req, currentWorkspaceId(), currentUserId()));
    }

    @PostMapping("/{id}/rollback")
    @RequireWorkspaceAccess(value = WorkspaceAccessLevel.READ_WRITE, action = "回退SDLC流程", actionKey = "access.action.rollback_an_sdlc_workflow")
    public Result<SdlcVO> rollback(@PathVariable("id") Long id, @RequestBody RollbackRequest req) {
        return Result.ok(sdlcService.rollback(id, req.getVersionNo(), currentWorkspaceId(), currentUserId()));
    }

    private long currentUserId() {
        Long uid = AutoWonderContext.get().getUserId();
        if (uid == null) {
            throw new BizException(ErrorCode.UNAUTHORIZED);
        }
        return uid;
    }

    private long currentWorkspaceId() {
        Long workspaceId = AutoWonderContext.get().getCurrentWorkspaceId();
        if (workspaceId == null) {
            throw new BizException(ErrorCode.WORKSPACE_NOT_MEMBER);
        }
        return workspaceId;
    }
}
