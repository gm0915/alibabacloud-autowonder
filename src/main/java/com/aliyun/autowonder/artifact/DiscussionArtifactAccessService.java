package com.aliyun.autowonder.artifact;

import com.aliyun.autowonder.approval.ApprovalService;
import com.aliyun.autowonder.approval.DiscussionAttachmentService;
import com.aliyun.autowonder.approval.DiscussionDao;
import com.aliyun.autowonder.common.error.BizException;
import com.aliyun.autowonder.common.error.ErrorCode;
import com.aliyun.autowonder.context.AutoWonderContext;
import org.springframework.stereotype.Service;
import org.springframework.context.annotation.Lazy;

import java.util.Objects;

/** Central read boundary for discussion-private attachments, including generic artifact APIs. */
@Service
public class DiscussionArtifactAccessService {
    private final DiscussionDao discussions;
    private final ApprovalService approvals;

    public DiscussionArtifactAccessService(DiscussionDao discussions, @Lazy ApprovalService approvals) {
        this.discussions = discussions;
        this.approvals = approvals;
    }

    public static boolean isDiscussionAttachment(ArtifactDO artifact) {
        return artifact != null && DiscussionAttachmentService.TYPE.equals(artifact.getType());
    }

    public boolean canRead(ArtifactDO artifact) {
        if (!isDiscussionAttachment(artifact)) {
            return true;
        }
        Long tenantId = artifact.getTenantId(), workitemId = artifact.getWorkitemId(), artifactId = artifact.getId();
        if (tenantId == null || workitemId == null || artifactId == null) {
            return false;
        }
        if (approvals.canReadApprovedDiscussionArtifact(tenantId, workitemId, artifactId)) {
            return true;
        }
        if (ArtifactReadActor.isDispatchActor()) {
            return false;
        }
        AutoWonderContext context = AutoWonderContext.get();
        Long userId = context.getUserId();
        if (userId == null || !Objects.equals(tenantId, context.getCurrentWorkspaceId())
                || !discussions.isWorkspaceMember(tenantId, userId)) {
            return false;
        }
        DiscussionDao.DiscussionRow discussion = discussions.findByWorkitem(tenantId, workitemId);
        return discussion != null && discussions.isParticipant(discussion.id(), userId);
    }

    public void requireRead(ArtifactDO artifact) {
        if (!canRead(artifact)) {
            // Same response as a nonexistent artifact: do not expose private names or ownership.
            throw new BizException(ErrorCode.ARTIFACT_NOT_FOUND);
        }
    }
}
