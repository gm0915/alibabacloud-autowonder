package com.aliyun.autowonder.squad;

import com.aliyun.autowonder.access.RequireWorkspaceAccess;
import com.aliyun.autowonder.access.WorkspaceAccessLevel;
import com.aliyun.autowonder.common.error.BizException;
import com.aliyun.autowonder.common.error.ErrorCode;
import com.aliyun.autowonder.common.result.Result;
import com.aliyun.autowonder.context.AutoWonderContext;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/squads/{id}/initial-plan")
@RequireWorkspaceAccess(value = WorkspaceAccessLevel.READ_WRITE,
        action = "生成小队数字员工草稿", actionKey = "access.action.plan_squad")
@RequiredArgsConstructor
public class InitialPlanController {
    private final InitialPlanService service;

    @GetMapping
    public Result<InitialPlanService.Receipt> read(@PathVariable("id") long id) {
        return Result.ok(service.read(id, currentWorkspaceId(), currentUserId()));
    }

    @PostMapping
    public Result<InitialPlanService.Receipt> complete(@PathVariable("id") long id,
                                                       @RequestBody InitialPlanService.Request request) {
        return Result.ok(service.complete(id, currentWorkspaceId(), currentUserId(), request));
    }

    private long currentWorkspaceId() {
        Long workspaceId = AutoWonderContext.get().getCurrentWorkspaceId();
        if (workspaceId == null) throw new BizException(ErrorCode.WORKSPACE_NOT_MEMBER);
        return workspaceId;
    }

    private long currentUserId() {
        Long userId = AutoWonderContext.get().getUserId();
        if (userId == null) throw new BizException(ErrorCode.UNAUTHORIZED);
        return userId;
    }
}
