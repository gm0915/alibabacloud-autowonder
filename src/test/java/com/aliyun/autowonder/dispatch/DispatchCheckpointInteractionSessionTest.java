package com.aliyun.autowonder.dispatch;

import com.aliyun.autowonder.storage.ObjectStorage;
import com.aliyun.autowonder.storage.OssProperties;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class DispatchCheckpointInteractionSessionTest {
    @Test
    void newQcaCommentsStartAnExplicitFreshSessionWithoutImportingRetiredNativeState() {
        for (String mode : List.of("SIDE_INTERACTION", "CANONICAL_INTERACTION")) {
            for (String key : List.of("guidance:123", "scheduled-run-guidance:123")) {
                Fixture fixture = new Fixture("qca");
                DispatchDO comment = fixture.interaction(mode, key);

                var descriptor = fixture.service.descriptor(comment);

                assertEquals("SIDE_INTERACTION", descriptor.mode());
                assertEquals("FRESH", descriptor.sessionBehavior());
                assertEquals(55L, descriptor.sourceDispatchId());
                assertEquals("qca", descriptor.provider());
                assertNull(descriptor.providerSessionId());
                assertNull(descriptor.checkpointDownloadUrl());
                assertNull(descriptor.checkpointSha256());
                assertTrue(descriptor.checkpointCandidates().isEmpty());
                assertFalse(descriptor.checkpointRequired());
                verify(fixture.storage, never()).presignGet(anyString(), anyInt());
            }
        }
    }

    @Test
    void explicitQcaContinuationKeepsOriginalSessionAndCheckpoint() {
        for (String key : List.of("continue:55", "retry:55", "guidance:123:restore:55")) {
            Fixture fixture = new Fixture("qca");

            var descriptor = fixture.service.descriptor(fixture.interaction("CANONICAL_INTERACTION", key));

            assertEquals("CANONICAL", descriptor.sessionBehavior());
            assertEquals("original-session", descriptor.providerSessionId());
            assertEquals(1, descriptor.checkpointCandidates().size());
            assertEquals("trusted-download", descriptor.checkpointDownloadUrl());
        }
    }

    @Test
    void qcaCommentReworkStartsFreshFormalSessionWithoutRetiredSessionOrCheckpoint() {
        Fixture fixture = new Fixture("qca", "bucket/original-checkpoint.lightweight.tar.gz");
        DispatchDO rework = fixture.interaction("COMMENT_REWORK", "interaction-rework:28291");

        var descriptor = fixture.service.descriptor(rework);

        assertEquals("COMMENT_REWORK", descriptor.mode());
        assertNull(descriptor.sessionBehavior());
        assertEquals(55L, descriptor.sourceDispatchId());
        assertEquals("qca", descriptor.provider());
        assertNull(descriptor.providerSessionId());
        assertNull(descriptor.checkpointDownloadUrl());
        assertNull(descriptor.checkpointSha256());
        assertNull(descriptor.checkpointSeq());
        assertTrue(descriptor.checkpointCandidates().isEmpty());
        assertFalse(descriptor.checkpointRequired());
        assertFalse(fixture.service.requiresLightweightReader(rework));
        assertThrows(DispatchCheckpointService.CheckpointNotRestorableException.class,
                () -> fixture.service.refreshDownloadLink(rework, 7L));
        verify(fixture.storage, never()).presignGet(anyString(), anyInt());
    }

    @Test
    void reusableLocalProviderCommentReworkKeepsOriginalSessionAndCheckpoint() {
        Fixture fixture = new Fixture("codex");
        DispatchDO rework = fixture.interaction("COMMENT_REWORK", "interaction-rework:28291");

        var descriptor = fixture.service.descriptor(rework);

        assertEquals("COMMENT_REWORK", descriptor.mode());
        assertNull(descriptor.sessionBehavior());
        assertEquals("original-session", descriptor.providerSessionId());
        assertEquals(1, descriptor.checkpointCandidates().size());
        assertEquals("trusted-download", descriptor.checkpointDownloadUrl());
    }

    @Test
    void reusableLocalProviderCommentKeepsItsOriginalCanonicalSession() {
        Fixture fixture = new Fixture("codex");

        var descriptor = fixture.service.descriptor(fixture.interaction("CANONICAL_INTERACTION", "guidance:123"));

        assertEquals("CANONICAL", descriptor.sessionBehavior());
        assertEquals("original-session", descriptor.providerSessionId());
        assertEquals(1, descriptor.checkpointCandidates().size());
    }

    private static final class Fixture {
        final ObjectStorage storage = mock(ObjectStorage.class);
        final DispatchCheckpointService service;

        Fixture(String provider) {
            this(provider, "bucket/original-checkpoint");
        }

        Fixture(String provider, String ossRef) {
            DispatchCheckpointDao checkpoints = mock(DispatchCheckpointDao.class);
            service = new DispatchCheckpointService(checkpoints, mock(DispatchRuntimeEventDao.class),
                    mock(DispatchDao.class), storage, new OssProperties());
            DispatchCheckpointDO checkpoint = new DispatchCheckpointDO();
            checkpoint.setDispatchId(55L);
            checkpoint.setCheckpointSeq(7L);
            checkpoint.setOssRef(ossRef);
            checkpoint.setSha256("a".repeat(64));
            checkpoint.setProvider(provider);
            checkpoint.setProviderSessionId("original-session");
            when(checkpoints.listLatestByDispatch(100L, 55L, 2)).thenReturn(List.of(checkpoint));
            when(storage.exists(ossRef)).thenReturn(true);
            when(storage.presignGet(anyString(), anyInt())).thenReturn("trusted-download");
        }

        DispatchDO interaction(String mode, String key) {
            DispatchDO dispatch = new DispatchDO();
            dispatch.setId(77L);
            dispatch.setTenantId(100L);
            dispatch.setWorkitemId(200L);
            dispatch.setAgentId(40019L);
            dispatch.setSourceType(ExecutionSourceType.WORKITEM.name());
            dispatch.setResumeFromDispatchId(55L);
            dispatch.setResumeMode(mode);
            dispatch.setIdempotencyKey(key);
            return dispatch;
        }
    }
}
