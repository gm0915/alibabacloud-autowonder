package com.aliyun.autowonder.artifact;

import com.aliyun.autowonder.approval.ApprovalService;
import com.aliyun.autowonder.approval.DiscussionDao;
import com.aliyun.autowonder.context.AutoWonderContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class DiscussionArtifactAccessServiceTest {
    private final DiscussionDao discussions = mock(DiscussionDao.class);
    private final ApprovalService approvals = mock(ApprovalService.class);
    private final DiscussionArtifactAccessService service = new DiscussionArtifactAccessService(discussions, approvals);
    private final ArtifactDO artifact = new ArtifactDO();

    @BeforeEach void setup() {
        artifact.setId(5L); artifact.setTenantId(100L); artifact.setWorkitemId(3L);
        artifact.setType("DISCUSSION_ATTACHMENT");
        AutoWonderContext.get().setUserId(7L);
        AutoWonderContext.get().setCurrentWorkspaceId(100L);
    }
    @AfterEach void cleanup() { AutoWonderContext.destroy(); }

    private void member() {
        when(discussions.isWorkspaceMember(100L, 7L)).thenReturn(true);
        when(discussions.findByWorkitem(100L, 3L)).thenReturn(
                new DiscussionDao.DiscussionRow(9L,100L,3L,"key","OPEN",1L,null,null,7L,null));
        when(discussions.isParticipant(9L,7L)).thenReturn(true);
    }

    @Test void activeParticipantCanReadClosedHistoryToo() {
        member();
        assertTrue(service.canRead(artifact));
        when(discussions.findByWorkitem(100L,3L)).thenReturn(
                new DiscussionDao.DiscussionRow(9L,100L,3L,"key","CLOSED",2L,"DELIVERED",null,7L,null));
        assertTrue(service.canRead(artifact));
    }

    @Test void nonParticipantRemovedMemberAndForeignWorkspaceCannotRead() {
        member();
        when(discussions.isParticipant(9L,7L)).thenReturn(false);
        assertFalse(service.canRead(artifact));
        when(discussions.isParticipant(9L,7L)).thenReturn(true);
        when(discussions.isWorkspaceMember(100L,7L)).thenReturn(false);
        assertFalse(service.canRead(artifact));
        when(discussions.isWorkspaceMember(100L,7L)).thenReturn(true);
        AutoWonderContext.get().setCurrentWorkspaceId(200L);
        assertFalse(service.canRead(artifact));
    }

    @Test void dispatchCannotBorrowOwnersHumanMembership() {
        member();
        assertFalse(ArtifactReadActor.withDispatchActor(() -> service.canRead(artifact)));
        verifyNoInteractions(discussions);
        assertFalse(ArtifactReadActor.isDispatchActor());
        assertTrue(service.canRead(artifact));
    }

    @Test void onlyExactApprovedDispatchPermitMayRead() {
        when(approvals.canReadApprovedDiscussionArtifact(100L,3L,5L)).thenReturn(true);
        assertTrue(ArtifactReadActor.withDispatchActor(() -> service.canRead(artifact)));
        artifact.setId(6L);
        assertFalse(ArtifactReadActor.withDispatchActor(() -> service.canRead(artifact)));
        verifyNoInteractions(discussions);
    }

    @Test void markerRestoresNestedAndExceptionalCallsWithoutThreadLeak() {
        assertFalse(ArtifactReadActor.isDispatchActor());
        assertThrows(IllegalStateException.class, () -> ArtifactReadActor.withDispatchActor(() -> {
            assertTrue(ArtifactReadActor.withDispatchActor(ArtifactReadActor::isDispatchActor));
            assertTrue(ArtifactReadActor.isDispatchActor());
            throw new IllegalStateException("synthetic");
        }));
        assertFalse(ArtifactReadActor.isDispatchActor());
    }

    @Test void ordinaryArtifactRetainsExistingReadContract() {
        artifact.setType("DELIVERABLE");
        assertTrue(service.canRead(artifact));
        verifyNoInteractions(discussions,approvals);
    }
}
