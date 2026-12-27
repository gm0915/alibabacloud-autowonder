package com.aliyun.autowonder.approval;

import com.aliyun.autowonder.access.RequireWorkspaceAccess;
import com.aliyun.autowonder.access.WorkspaceAccessLevel;
import com.aliyun.autowonder.common.error.BizException;
import com.aliyun.autowonder.common.error.ErrorCode;
import com.aliyun.autowonder.common.result.Result;
import com.aliyun.autowonder.context.AutoWonderContext;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.context.request.async.WebAsyncTask;

import java.util.Map;

@RestController
@RequestMapping("/api/workitem-approval")
@RequireWorkspaceAccess(value = WorkspaceAccessLevel.READ_ONLY, action = "查看执行审批", actionKey = "access.action.view_execution_approval")
public class ApprovalController {

    public record RevokeRequest(String reason) {}

    private final ApprovalService approvals;
    private final ChiefClassificationService chiefClassification;
    private final ChiefHttpRequests chiefHttp;

    public ApprovalController(ApprovalService approvals, ChiefClassificationService chiefClassification,
                              ChiefHttpRequests chiefHttp) {
        this.approvals = approvals;
        this.chiefClassification = chiefClassification;
        this.chiefHttp = chiefHttp;
    }

    @GetMapping("/policy")
    public Result<ApprovalService.PolicyView> policy() {
        return Result.ok(approvals.currentPolicy(currentWorkspaceId()).orElse(null));
    }

    @PostMapping("/policy/validate")
    @RequireWorkspaceAccess(value = WorkspaceAccessLevel.READ_ONLY, action = "预检执行审批规则", actionKey = "access.action.validate_execution_approval_policy")
    public Result<ApprovalService.PolicyValidation> validatePolicy(
            @RequestBody ApprovalService.PublishPolicyRequest request) {
        return Result.ok(approvals.validatePolicyDraft(currentWorkspaceId(), request));
    }

    @PostMapping("/policy/publish")
    @RequireWorkspaceAccess(value = WorkspaceAccessLevel.ADMIN, action = "发布执行审批规则", actionKey = "access.action.publish_execution_approval_policy")
    public Result<ApprovalService.PolicyView> publish(@RequestBody ApprovalService.PublishPolicyRequest request) {
        return Result.ok(approvals.publish(currentWorkspaceId(), currentUserId(), request));
    }

    /** Triggers the server-side Chief classification task; the request carries no classification body. */
    @PostMapping("/classify")
    @RequireWorkspaceAccess(value = WorkspaceAccessLevel.READ_WRITE, action = "触发 Chief 模块分类", actionKey = "access.action.classify_execution_approval")
    public WebAsyncTask<Result<ApprovalService.ClassificationView>> classify(@RequestParam("workitemId") long workitemId) {
        long workspaceId = currentWorkspaceId();
        long actorId = currentUserId();
        return chiefHttp.defer(() -> chiefClassification.classify(workspaceId, workitemId, actorId));
    }

    @GetMapping("/overview")
    public Result<Map<String, Object>> overview(@RequestParam("workitemId") long workitemId) {
        return Result.ok(approvals.overview(currentWorkspaceId(), workitemId, currentUserId()));
    }

    @PostMapping("/spec/freeze")
    @RequireWorkspaceAccess(value = WorkspaceAccessLevel.READ_WRITE, action = "冻结执行版本", actionKey = "access.action.freeze_execution_spec")
    public Result<ApprovalService.SpecView> freeze(@RequestParam("workitemId") long workitemId) {
        return Result.ok(approvals.freezeExecutionSpec(currentWorkspaceId(), workitemId, currentUserId()));
    }

    @PostMapping("/rounds")
    @RequireWorkspaceAccess(value = WorkspaceAccessLevel.READ_WRITE, action = "提交执行审批", actionKey = "access.action.open_approval_round")
    public Result<Map<String, Object>> openRound(@RequestParam("workitemId") long workitemId) {
        return Result.ok(approvals.openRound(currentWorkspaceId(), workitemId, currentUserId()));
    }

    @PostMapping("/rounds/{roundId}/votes")
    @RequireWorkspaceAccess(value = WorkspaceAccessLevel.READ_WRITE, action = "执行审批投票", actionKey = "access.action.vote_execution_approval")
    public Result<Map<String, Object>> vote(@PathVariable("roundId") long roundId,
            @RequestBody ApprovalService.VoteCommand command) {
        return Result.ok(approvals.vote(currentWorkspaceId(), roundId, currentUserId(), command));
    }

    @PostMapping("/grants/{grantId}/revoke")
    @RequireWorkspaceAccess(value = WorkspaceAccessLevel.READ_WRITE, action = "撤回执行批准", actionKey = "access.action.revoke_execution_grant")
    public Result<Map<String, Object>> revoke(@PathVariable("grantId") long grantId,
            @RequestBody(required = false) RevokeRequest request) {
        return Result.ok(approvals.revokeGrant(currentWorkspaceId(), grantId, currentUserId(),
                request == null || request.reason() == null ? "manual" : request.reason()));
    }

    private long currentUserId() {
        Long userId = AutoWonderContext.get().getUserId();
        if (userId == null) {
            throw new BizException(ErrorCode.UNAUTHORIZED);
        }
        return userId;
    }

    private long currentWorkspaceId() {
        Long workspaceId = AutoWonderContext.get().getCurrentWorkspaceId();
        if (workspaceId == null) {
            throw new BizException(ErrorCode.WORKSPACE_NOT_MEMBER);
        }
        return workspaceId;
    }
}
