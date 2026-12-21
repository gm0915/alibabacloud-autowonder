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

import java.sql.Timestamp;
import java.util.List;

@RestController
@RequestMapping("/api/discussions")
@RequireWorkspaceAccess(value = WorkspaceAccessLevel.READ_ONLY, action = "查看讨论", actionKey = "access.action.view_workitem_discussions")
public class DiscussionController {

    public record PostMessageRequest(String content, String kind, Long replyToId, String attachmentRefs,
            String clientMsgId, List<DiscussionService.Mention> mentions, String chiefAction) {}

    public record InviteParticipantRequest(long userId) {}

    public record ChiefRequest(String action, Long sourceMessageId, boolean explicitSummary) {}

    private final DiscussionService discussions;
    private final DiscussionAttachmentService attachments;
    private final DiscussionChiefService chief;
    private final ChiefHttpRequests chiefHttp;
    private final DiscussionFiles files;

    public DiscussionController(DiscussionService discussions, DiscussionAttachmentService attachments,
            DiscussionChiefService chief, ChiefHttpRequests chiefHttp, DiscussionFiles files) {
        this.files = files;
        this.discussions = discussions;
        this.attachments = attachments;
        this.chief = chief;
        this.chiefHttp = chiefHttp;
    }

    @GetMapping
    public Result<List<DiscussionDao.DiscussionSummary>> list(@RequestParam(value = "limit", defaultValue = "50") int limit) {
        return Result.ok(discussions.listMine(currentWorkspaceId(), currentUserId(), limit));
    }

    @PostMapping("/by-workitem/{workitemId}")
    @RequireWorkspaceAccess(value = WorkspaceAccessLevel.READ_WRITE, action = "发起讨论", actionKey = "access.action.start_workitem_discussion")
    public Result<DiscussionDao.DiscussionRow> ensure(@PathVariable("workitemId") long workitemId) {
        return Result.ok(discussions.ensure(currentWorkspaceId(), workitemId, currentUserId()));
    }

    @GetMapping("/{key}")
    public Result<DiscussionService.DiscussionView> get(@PathVariable("key") String key) {
        return Result.ok(discussions.view(currentWorkspaceId(), currentUserId(), key));
    }

    @PostMapping("/{key}/join")
    public Result<Boolean> join(@PathVariable("key") String key) {
        discussions.join(currentWorkspaceId(), currentUserId(), key);
        return Result.ok(true);
    }

    @GetMapping("/{key}/messages")
    public Result<List<DiscussionService.MessageView>> messages(@PathVariable("key") String key,
            @RequestParam(value = "beforeId", required = false) Long beforeId,
            @RequestParam(value = "size", defaultValue = "30") int size) {
        return Result.ok(discussions.messages(currentWorkspaceId(), currentUserId(), key, beforeId, size));
    }

    @PostMapping("/{key}/messages")
    @RequireWorkspaceAccess(value = WorkspaceAccessLevel.READ_WRITE, action = "发送讨论消息", actionKey = "access.action.send_discussion_message")
    public Result<DiscussionService.MessageView> post(@PathVariable("key") String key,
            @RequestBody PostMessageRequest request) {
        return Result.ok(discussions.post(currentWorkspaceId(), currentUserId(), key,
                new DiscussionService.PostCommand(request.content(), request.kind(), request.replyToId(),
                        request.attachmentRefs(), request.clientMsgId(), request.mentions(), request.chiefAction())));
    }

    @PostMapping("/{key}/attachments")
    @RequireWorkspaceAccess(value = WorkspaceAccessLevel.READ_WRITE, action = "上传讨论附件", actionKey = "access.action.upload_discussion_attachment")
    public Result<List<DiscussionAttachmentService.AttachmentView>> uploadAttachments(
            @PathVariable("key") String key,
            @org.springframework.web.bind.annotation.RequestParam("files") org.springframework.web.multipart.MultipartFile[] files)
            throws java.io.IOException {
        return Result.ok(attachments.upload(currentWorkspaceId(), currentUserId(), key, files));
    }

    @GetMapping("/{key}/files")
    public Result<List<DiscussionFiles.File>> files(@PathVariable("key") String key) {
        return Result.ok(files.list(currentWorkspaceId(), currentUserId(), key));
    }

    @GetMapping("/{key}/files/{id}")
    public Result<DiscussionFiles.Edit> previewFile(@PathVariable("key") String key, @PathVariable("id") long id) {
        return Result.ok(files.preview(currentWorkspaceId(), currentUserId(), key, id));
    }

    @PostMapping("/{key}/files/{id}")
    @RequireWorkspaceAccess(value = WorkspaceAccessLevel.READ_WRITE, action = "上传讨论附件", actionKey = "access.action.upload_discussion_attachment")
    public Result<Long> editFile(@PathVariable("key") String key, @PathVariable("id") long id,
                                 @RequestBody DiscussionFiles.Edit edit) {
        return Result.ok(files.edit(currentWorkspaceId(), currentUserId(), key, id, edit.content()));
    }

    @PostMapping("/{key}/files/{id}/sync")
    @RequireWorkspaceAccess(value = WorkspaceAccessLevel.READ_WRITE, action = "上传需求文档", actionKey = "access.action.upload_requirement_documents")
    public Result<String> syncFile(@PathVariable("key") String key, @PathVariable("id") long id,
                                   @RequestBody DiscussionFiles.Publish request) {
        return Result.ok(files.publish(currentWorkspaceId(), currentUserId(), key, id, request.documentId()));
    }

    @GetMapping("/{key}/attachments/{artifactId}/link")
    public Result<String> attachmentLink(@PathVariable("key") String key,
            @PathVariable("artifactId") long artifactId) {
        return Result.ok(attachments.downloadUrl(currentWorkspaceId(), currentUserId(), key, artifactId));
    }

    @PostMapping("/{key}/messages/{messageId}/revoke")
    @RequireWorkspaceAccess(value = WorkspaceAccessLevel.READ_WRITE, action = "撤回讨论消息", actionKey = "access.action.revoke_discussion_message")
    public Result<Boolean> revoke(@PathVariable("key") String key, @PathVariable("messageId") long messageId) {
        discussions.revoke(currentWorkspaceId(), currentUserId(), key, messageId);
        return Result.ok(true);
    }

    @PostMapping("/{key}/participants")
    @RequireWorkspaceAccess(value = WorkspaceAccessLevel.READ_WRITE, action = "邀请讨论参与者", actionKey = "access.action.invite_discussion_participant")
    public Result<List<DiscussionDao.ParticipantRow>> inviteParticipant(@PathVariable("key") String key,
            @RequestBody InviteParticipantRequest request) {
        return Result.ok(discussions.inviteParticipant(currentWorkspaceId(), currentUserId(), key, request.userId()));
    }

    @org.springframework.web.bind.annotation.DeleteMapping("/{key}/participants/{userId}")
    @RequireWorkspaceAccess(value = WorkspaceAccessLevel.READ_WRITE, action = "移除讨论参与者", actionKey = "access.action.remove_discussion_participant")
    public Result<List<DiscussionDao.ParticipantRow>> removeParticipant(@PathVariable("key") String key,
            @PathVariable("userId") long userId) {
        return Result.ok(discussions.removeParticipant(currentWorkspaceId(), currentUserId(), key, userId));
    }

    @PostMapping("/{key}/messages/{messageId}/agents/{agentId}/reply")
    @RequireWorkspaceAccess(value = WorkspaceAccessLevel.READ_WRITE, action = "讨论内数字人回复", actionKey = "access.action.discussion_agent_reply")
    public WebAsyncTask<Result<DiscussionService.MessageView>> agentReply(@PathVariable("key") String key,
            @PathVariable("messageId") long messageId, @PathVariable("agentId") long agentId) {
        long workspaceId = currentWorkspaceId();
        long actorId = currentUserId();
        return chiefHttp.defer(() -> chief.replyAsAgent(workspaceId, actorId, key, messageId, agentId));
    }

    @PostMapping("/{key}/chief")
    @RequireWorkspaceAccess(value = WorkspaceAccessLevel.READ_WRITE, action = "讨论内 Chief 任务", actionKey = "access.action.discussion_chief_task")
    public WebAsyncTask<Result<java.util.Map<String, Object>>> chief(@PathVariable("key") String key,
            @RequestBody ChiefRequest request) {
        long workspaceId = currentWorkspaceId();
        long actorId = currentUserId();
        return chiefHttp.defer(() -> chief.ask(workspaceId, actorId, key, request.action(),
                request.sourceMessageId(), request.explicitSummary()));
    }

    @GetMapping("/{key}/summaries")
    public Result<List<DiscussionService.MessageView>> summaries(@PathVariable("key") String key) {
        return Result.ok(chief.summaries(currentWorkspaceId(), currentUserId(), key));
    }

    @GetMapping("/{key}/proposals")
    public Result<List<java.util.Map<String, Object>>> proposals(@PathVariable("key") String key) {
        return Result.ok(chief.proposals(currentWorkspaceId(), currentUserId(), key));
    }

    @PostMapping("/{key}/proposals/{messageId}/adopt")
    @RequireWorkspaceAccess(value = WorkspaceAccessLevel.READ_WRITE, action = "采用讨论上下文提案", actionKey = "access.action.adopt_discussion_proposal")
    public Result<java.util.Map<String, Object>> adoptProposal(@PathVariable("key") String key,
            @PathVariable("messageId") long messageId) {
        return Result.ok(chief.adopt(currentWorkspaceId(), currentUserId(), key, messageId));
    }

    @GetMapping("/{key}/messages/{messageId}")
    public Result<DiscussionService.MessageView> message(@PathVariable("key") String key,
            @PathVariable("messageId") long messageId) {
        return Result.ok(discussions.message(currentWorkspaceId(), currentUserId(), key, messageId));
    }

    @GetMapping("/{key}/messages/{messageId}/context")
    public Result<DiscussionService.MessageContext> context(@PathVariable("key") String key,
            @PathVariable("messageId") long messageId,
            @RequestParam(value = "limit", defaultValue = "15") int limit) {
        return Result.ok(discussions.context(currentWorkspaceId(), currentUserId(), key, messageId, limit));
    }

    /** Cross-discussion search is limited to discussions the caller participates in. */
    @GetMapping("/search")
    public Result<DiscussionService.CrossSearchResult> searchMine(
            @RequestParam("q") String keyword,
            @RequestParam(value = "senderId", required = false) Long senderId,
            @RequestParam(value = "from", required = false) Long fromMillis,
            @RequestParam(value = "to", required = false) Long toMillis,
            @RequestParam(value = "cursor", required = false) Long cursor,
            @RequestParam(value = "size", defaultValue = "20") int size) {
        return Result.ok(discussions.searchMine(currentWorkspaceId(), currentUserId(), keyword, senderId,
                fromMillis == null ? null : new Timestamp(fromMillis),
                toMillis == null ? null : new Timestamp(toMillis), cursor, size));
    }

    @GetMapping("/{key}/search")
    public Result<DiscussionService.SearchResult> search(@PathVariable("key") String key,
            @RequestParam("q") String keyword,
            @RequestParam(value = "senderId", required = false) Long senderId,
            @RequestParam(value = "from", required = false) Long fromMillis,
            @RequestParam(value = "to", required = false) Long toMillis,
            @RequestParam(value = "cursor", required = false) Long cursor,
            @RequestParam(value = "size", defaultValue = "20") int size) {
        return Result.ok(discussions.search(currentWorkspaceId(), currentUserId(), key, keyword, senderId,
                fromMillis == null ? null : new Timestamp(fromMillis),
                toMillis == null ? null : new Timestamp(toMillis), cursor, size));
    }

    @PostMapping("/{key}/reopen")
    @RequireWorkspaceAccess(value = WorkspaceAccessLevel.READ_WRITE, action = "重新打开讨论", actionKey = "access.action.reopen_workitem_discussion")
    public Result<DiscussionDao.DiscussionRow> reopen(@PathVariable("key") String key) {
        return Result.ok(discussions.reopen(currentWorkspaceId(), currentUserId(), key));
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
