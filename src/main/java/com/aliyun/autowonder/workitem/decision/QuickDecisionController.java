package com.aliyun.autowonder.workitem.decision;

import com.aliyun.autowonder.access.RequireWorkspaceAccess;
import com.aliyun.autowonder.access.WorkspaceAccessLevel;
import com.aliyun.autowonder.auth.jwt.JwtService;
import com.aliyun.autowonder.common.error.BizException;
import com.aliyun.autowonder.common.error.ErrorCode;
import com.aliyun.autowonder.common.result.Result;
import com.aliyun.autowonder.context.AutoWonderContext;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/workitems/{id}/quick-decision")
@RequiredArgsConstructor
@RequireWorkspaceAccess(value=WorkspaceAccessLevel.READ_ONLY, action="查看执行等待", actionKey="access.action.view_execution_waits")
public class QuickDecisionController {
    private final QuickDecisionService service;
    private final JwtService jwt;

    @PostMapping("/prepare")
    public Object prepare(@PathVariable long id,
                          @RequestParam(name = "progress", defaultValue = "false") boolean progress,
                          @RequestParam(name = "peek", defaultValue = "false") boolean peek,
                          @RequestHeader("Authorization") String authorization) {
        long user = human(authorization);
        return Result.ok(service.card(AutoWonderContext.get().getCurrentWorkspaceId(), id, user, progress, peek));
    }

    @PostMapping("/act")
    @RequireWorkspaceAccess(value=WorkspaceAccessLevel.READ_WRITE, action="回答或批准执行请求", actionKey="access.action.answer_or_approve_an_execution_request")
    public Object act(@PathVariable long id, @RequestHeader("Authorization") String authorization,
                      @RequestBody QuickDecisionService.Command command) {
        long user = human(authorization);
        service.act(AutoWonderContext.get().getCurrentWorkspaceId(),id,user,command);
        return Result.ok(true);
    }

    private long human(String authorization) {
        if (!authorization.startsWith("Bearer ")) throw new BizException(ErrorCode.UNAUTHORIZED);
        var identity = jwt.parse(authorization.substring(7));
        if (identity.getJti()==null || identity.getJti().isBlank() || identity.getUserId()==null
                || !identity.getUserId().equals(AutoWonderContext.get().getUserId())) throw new BizException(ErrorCode.UNAUTHORIZED);
        return identity.getUserId();
    }
}
