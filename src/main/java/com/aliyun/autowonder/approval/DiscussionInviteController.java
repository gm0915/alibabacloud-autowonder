package com.aliyun.autowonder.approval;

import com.aliyun.autowonder.access.RequireWorkspaceAccess;
import com.aliyun.autowonder.access.WorkspaceAccessLevel;
import com.aliyun.autowonder.common.result.Result;
import com.aliyun.autowonder.context.AutoWonderContext;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import static com.aliyun.autowonder.approval.LocalDiscussionAgentService.*;

@RestController
@RequestMapping("/api/discussions/by-workitem/{workitemId}/local-agents/{client}")
@RequireWorkspaceAccess(value = WorkspaceAccessLevel.READ_WRITE, action = "管理工单讨论的临时访问",
        actionKey = "access.action.manage_local_agent")
public class DiscussionInviteController {
    private final LocalDiscussionAgentService agents;

    public DiscussionInviteController(LocalDiscussionAgentService agents) {
        this.agents = agents;
    }

    @PostMapping
    public ResponseEntity<Result<Invite>> issue(@PathVariable("workitemId") long workitemId,
                                                 @PathVariable("client") Client client) {
        var context = AutoWonderContext.get();
        var invite = agents.issue(context.getCurrentWorkspaceId(), workitemId, context.getUserId(), client);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(Result.ok(invite));
    }

    @DeleteMapping
    public Result<Boolean> revoke(@PathVariable("workitemId") long workitemId, @PathVariable("client") Client client) {
        var context = AutoWonderContext.get();
        agents.revoke(context.getCurrentWorkspaceId(), workitemId, context.getUserId(), client);
        return Result.ok(true);
    }
}
