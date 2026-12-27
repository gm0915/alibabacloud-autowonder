package com.aliyun.autowonder.dispatch.autopilot;

import com.aliyun.autowonder.access.RequireWorkspaceAccess;
import com.aliyun.autowonder.access.WorkspaceAccessLevel;
import com.aliyun.autowonder.common.result.Result;
import com.aliyun.autowonder.context.AutoWonderContext;
import com.aliyun.autowonder.dispatch.autopilot.AutopilotModels.*;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

/**
 * Workspace-level Slot Autopilot REST API.
 *
 * <p>Placed under {@code com.aliyun.autowonder.dispatch.autopilot} so write operations naturally
 * respect the {@code DISPATCH} workspace domain access policy.
 */
@RestController
@RequestMapping("/api/autopilot")
@RequiredArgsConstructor
@RequireWorkspaceAccess(value = WorkspaceAccessLevel.READ_ONLY, action = "查看自动调度", actionKey = "access.action.view_autopilot")
public class AutopilotController {

    private final AutopilotService service;

    @GetMapping("/snapshot")
    public Result<SnapshotVO> snapshot() {
        long workspaceId = AutoWonderContext.get().getCurrentWorkspaceId();
        long userId = AutoWonderContext.get().getUserId();
        return Result.ok(service.getSnapshot(workspaceId, userId));
    }

    @PutMapping("/config")
    @RequireWorkspaceAccess(value = WorkspaceAccessLevel.READ_WRITE, action = "管理自动调度与人工拍板", actionKey = "access.action.manage_autopilot")
    public Result<SnapshotVO> updateConfig(@RequestBody UpdateConfigRequest req) {
        long workspaceId = AutoWonderContext.get().getCurrentWorkspaceId();
        long userId = AutoWonderContext.get().getUserId();
        return Result.ok(service.updateConfig(workspaceId, userId, req));
    }

    @PostMapping("/workitems/{workitemId}/apply")
    @RequireWorkspaceAccess(value = WorkspaceAccessLevel.READ_WRITE, action = "管理自动调度与人工拍板", actionKey = "access.action.manage_autopilot")
    public Result<SnapshotVO> applyOption(@PathVariable long workitemId, @RequestBody ApplyOptionRequest req) {
        long workspaceId = AutoWonderContext.get().getCurrentWorkspaceId();
        long userId = AutoWonderContext.get().getUserId();
        return Result.ok(service.manualApply(workspaceId, workitemId, userId, req));
    }

    @PostMapping("/workitems/{workitemId}/human-resolved")
    @RequireWorkspaceAccess(value = WorkspaceAccessLevel.READ_WRITE, action = "管理自动调度与人工拍板", actionKey = "access.action.manage_autopilot")
    public Result<SnapshotVO> humanResolved(@PathVariable long workitemId, @RequestBody HumanResolvedRequest req) {
        long workspaceId = AutoWonderContext.get().getCurrentWorkspaceId();
        long userId = AutoWonderContext.get().getUserId();
        return Result.ok(service.markHumanResolved(workspaceId, workitemId, userId, req));
    }

    @PostMapping("/workitems/{workitemId}/custom-instruct")
    @RequireWorkspaceAccess(value = WorkspaceAccessLevel.READ_WRITE, action = "管理自动调度与人工拍板", actionKey = "access.action.manage_autopilot")
    public Result<SnapshotVO> customInstruct(@PathVariable long workitemId, @RequestBody CustomInstructRequest req) {
        long workspaceId = AutoWonderContext.get().getCurrentWorkspaceId();
        long userId = AutoWonderContext.get().getUserId();
        return Result.ok(service.manualCustomInstruct(workspaceId, workitemId, userId, req));
    }

    @PostMapping("/workitems/{workitemId}/start")
    @RequireWorkspaceAccess(value = WorkspaceAccessLevel.READ_WRITE, action = "管理自动调度与人工拍板", actionKey = "access.action.manage_autopilot")
    public Result<SnapshotVO> startWorkitem(
            @PathVariable long workitemId,
            @RequestBody(required = false) StartWorkitemRequest req) {
        long workspaceId = AutoWonderContext.get().getCurrentWorkspaceId();
        long userId = AutoWonderContext.get().getUserId();
        return Result.ok(service.manualStart(workspaceId, workitemId, userId, req));
    }

    @PostMapping("/workitems/{workitemId}/prepare")
    @RequireWorkspaceAccess(value = WorkspaceAccessLevel.READ_WRITE, action = "管理自动调度与人工拍板", actionKey = "access.action.manage_autopilot")
    public Result<SnapshotVO> prepareCard(
            @PathVariable long workitemId,
            @RequestParam(name = "refresh", defaultValue = "false") boolean refresh) {
        long workspaceId = AutoWonderContext.get().getCurrentWorkspaceId();
        long userId = AutoWonderContext.get().getUserId();
        return Result.ok(service.manualPrepareCard(workspaceId, workitemId, userId, refresh));
    }

    @PostMapping("/recheck-decisions")
    @RequireWorkspaceAccess(value = WorkspaceAccessLevel.READ_WRITE, action = "管理自动调度与人工拍板", actionKey = "access.action.manage_autopilot")
    public Result<SnapshotVO> recheckDecisions(
            @RequestParam(name = "limit", defaultValue = "30") int limit) {
        long workspaceId = AutoWonderContext.get().getCurrentWorkspaceId();
        long userId = AutoWonderContext.get().getUserId();
        return Result.ok(service.recheckHumanDecisions(workspaceId, userId, limit));
    }

    @PutMapping("/workitems/{workitemId}/mute")
    @RequireWorkspaceAccess(value = WorkspaceAccessLevel.READ_WRITE, action = "管理自动调度与人工拍板", actionKey = "access.action.manage_autopilot")
    public Result<SnapshotVO> setMute(@PathVariable long workitemId, @RequestBody MuteRequest req) {
        long workspaceId = AutoWonderContext.get().getCurrentWorkspaceId();
        long userId = AutoWonderContext.get().getUserId();
        return Result.ok(service.setMute(workspaceId, workitemId, userId, req));
    }

    @PostMapping("/workitems/{workitemId}/reset-guard")
    @RequireWorkspaceAccess(value = WorkspaceAccessLevel.READ_WRITE, action = "管理自动调度与人工拍板", actionKey = "access.action.manage_autopilot")
    public Result<SnapshotVO> resetGuard(@PathVariable long workitemId) {
        long workspaceId = AutoWonderContext.get().getCurrentWorkspaceId();
        long userId = AutoWonderContext.get().getUserId();
        return Result.ok(service.resetGuard(workspaceId, workitemId, userId));
    }

    @PostMapping("/workitems/{workitemId}/pin")
    @RequireWorkspaceAccess(value = WorkspaceAccessLevel.READ_WRITE, action = "管理自动调度与人工拍板", actionKey = "access.action.manage_autopilot")
    public Result<SnapshotVO> pinWorkitem(@PathVariable long workitemId, @RequestBody PinRequest req) {
        long workspaceId = AutoWonderContext.get().getCurrentWorkspaceId();
        long userId = AutoWonderContext.get().getUserId();
        return Result.ok(service.togglePin(workspaceId, workitemId, userId, req != null && req.pinned()));
    }
}
