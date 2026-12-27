package com.aliyun.autowonder.approval;

import com.aliyun.autowonder.access.WorkspaceDomain;
import com.aliyun.autowonder.access.WorkspaceDomainGuard;
import com.aliyun.autowonder.access.WorkspaceDomainReadOnlyException;
import com.aliyun.autowonder.artifact.ArtifactDO;
import com.aliyun.autowonder.artifact.ArtifactDao;
import com.aliyun.autowonder.artifact.ArtifactService;
import com.aliyun.autowonder.common.error.BizException;
import com.aliyun.autowonder.storage.ObjectStorage;
import com.aliyun.autowonder.storage.OssProperties;
import com.aliyun.autowonder.storage.StoredObject;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.web.multipart.MultipartFile;

import java.sql.Timestamp;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class DiscussionAttachmentServiceTest {

    private final DiscussionService discussions = mock(DiscussionService.class);
    private final ObjectStorage storage = mock(ObjectStorage.class);
    private final ArtifactDao artifactDao = mock(ArtifactDao.class);
    private final ArtifactService artifactService = mock(ArtifactService.class);
    private final WorkspaceDomainGuard domainGuard = mock(WorkspaceDomainGuard.class);
    private final DiscussionAttachmentService service;

    DiscussionAttachmentServiceTest() {
        OssProperties properties = new OssProperties();
        properties.setArtifactBucket("bucket-a");
        service = new DiscussionAttachmentService(discussions, storage, artifactDao, artifactService, properties, domainGuard);
    }

    private static DiscussionDao.DiscussionRow discussion() {
        return new DiscussionDao.DiscussionRow(10L, 1L, 100L, "key-a", "OPEN", 1L, null, null, 5L,
                new Timestamp(1L));
    }

    @BeforeEach
    void defaults() {
        when(discussions.requireWritable(1L, 5L, "key-a")).thenReturn(discussion());
        when(discussions.requireReadable(1L, 5L, "key-a")).thenReturn(discussion());
        when(storage.put(eq("bucket-a"), anyString(), any())).thenReturn(new StoredObject("oss://a.txt", "md5", 2));
        doAnswer(invocation -> {
            ArtifactDO artifact = invocation.getArgument(0);
            artifact.setId(77L);
            return null;
        }).when(artifactDao).insert(any());
    }

    @Test
    void uploadsWorkitemScopedArtifactAndSanitizesName() throws Exception {
        MultipartFile file = new MockMultipartFile("files", "../dir/a.txt", "text/plain", "hi".getBytes());

        List<DiscussionAttachmentService.AttachmentView> views =
                service.upload(1L, 5L, "key-a", new MultipartFile[] {file});

        assertEquals(1, views.size());
        assertEquals(77L, views.get(0).id());
        assertEquals("a.txt", views.get(0).name());
        assertEquals(2L, views.get(0).size());
        verify(storage).put(eq("bucket-a"), contains("/workitem/100/discussion/10/"), any());
    }

    @Test
    void discussionParticipationCannotBypassArtifactReadOnlyDomain() {
        doThrow(new WorkspaceDomainReadOnlyException(WorkspaceDomain.ARTIFACT, "upload", "access.action.upload_discussion_attachment"))
                .when(domainGuard).requireWritableDomains(eq(1L), eq(5L), anyString(),
                        eq("access.action.upload_discussion_attachment"), eq(WorkspaceDomain.ARTIFACT));
        assertThrows(WorkspaceDomainReadOnlyException.class, () -> service.upload(1L, 5L, "key-a",
                new MultipartFile[] {new MockMultipartFile("files", "a.txt", "text/plain", "hi".getBytes())}));
        verifyNoInteractions(storage, artifactDao);
        verify(discussions, never()).requireWritable(anyLong(), anyLong(), anyString());
    }

    @Test
    void uploadRejectsEmptyTooManyAndOversizedFiles() throws Exception {
        assertThrows(BizException.class, () -> service.upload(1L, 5L, "key-a", new MultipartFile[0]));

        MultipartFile[] tooMany = new MultipartFile[6];
        for (int i = 0; i < tooMany.length; i++) {
            tooMany[i] = new MockMultipartFile("files", "a" + i + ".txt", "text/plain", "x".getBytes());
        }
        assertThrows(BizException.class, () -> service.upload(1L, 5L, "key-a", tooMany));

        MultipartFile empty = mock(MultipartFile.class);
        when(empty.getBytes()).thenReturn(new byte[0]);
        when(empty.getOriginalFilename()).thenReturn("empty.txt");
        assertThrows(BizException.class, () -> service.upload(1L, 5L, "key-a", new MultipartFile[] {empty}));

        MultipartFile oversized = mock(MultipartFile.class);
        when(oversized.getBytes()).thenReturn(new byte[10 * 1024 * 1024 + 1]);
        when(oversized.getOriginalFilename()).thenReturn("big.bin");
        assertThrows(BizException.class, () -> service.upload(1L, 5L, "key-a", new MultipartFile[] {oversized}));
    }

    @Test
    void storageFailureMapsToStorageError() {
        when(storage.put(anyString(), anyString(), any())).thenThrow(new IllegalStateException("boom"));
        MultipartFile file = new MockMultipartFile("files", "a.txt", "text/plain", "hi".getBytes());

        assertThrows(BizException.class, () -> service.upload(1L, 5L, "key-a", new MultipartFile[] {file}));
    }

    @Test
    void insertFailureDeletesStoredObject() {
        doThrow(new IllegalStateException("db")).when(artifactDao).insert(any());
        MultipartFile file = new MockMultipartFile("files", "a.txt", "text/plain", "hi".getBytes());

        assertThrows(IllegalStateException.class, () -> service.upload(1L, 5L, "key-a", new MultipartFile[] {file}));
        verify(storage).delete("oss://a.txt");
    }

    @Test
    void uploadRejectsNullFilesAndNullEntries() throws Exception {
        assertThrows(BizException.class, () -> service.upload(1L, 5L, "key-a", null));
        assertThrows(BizException.class, () -> service.upload(1L, 5L, "key-a", new MultipartFile[] {null}));
    }

    @Test
    void uploadRejectsTotalPayloadOverLimit() throws Exception {
        MultipartFile[] files = new MultipartFile[3];
        for (int i = 0; i < files.length; i++) {
            MultipartFile file = mock(MultipartFile.class);
            when(file.getBytes()).thenReturn(new byte[7 * 1024 * 1024]);
            when(file.getOriginalFilename()).thenReturn("f" + i + ".bin");
            files[i] = file;
        }
        assertThrows(BizException.class, () -> service.upload(1L, 5L, "key-a", files));
    }

    @Test
    void sanitizeFallsBackForEmptyNamesAndTruncatesLongNames() throws Exception {
        MultipartFile dots = new MockMultipartFile("files", "..", "text/plain", "x".getBytes());
        MultipartFile noName = mock(MultipartFile.class);
        when(noName.getBytes()).thenReturn("x".getBytes());
        when(noName.getOriginalFilename()).thenReturn(null);
        String longName = "a".repeat(200) + ".txt";
        MultipartFile longFile = new MockMultipartFile("files", longName, "text/plain", "x".getBytes());

        List<DiscussionAttachmentService.AttachmentView> views = service.upload(1L, 5L, "key-a",
                new MultipartFile[] {dots, noName, longFile});

        assertEquals("attachment", views.get(0).name());
        assertEquals("attachment", views.get(1).name());
        assertEquals(180, views.get(2).name().length());
    }

    @Test
    void defaultBucketIsUsedWhenOssPropertiesDoNotSetArtifactBucket() throws Exception {
        OssProperties properties = new OssProperties();
        DiscussionAttachmentService defaultService =
                new DiscussionAttachmentService(discussions, storage, artifactDao, artifactService, properties, domainGuard);
        when(storage.put(eq("autowonder-artifact-daily"), anyString(), any()))
                .thenReturn(new StoredObject("oss://default", "md5", 2));
        MultipartFile file = new MockMultipartFile("files", "a.txt", "text/plain", "hi".getBytes());

        defaultService.upload(1L, 5L, "key-a", new MultipartFile[] {file});

        verify(storage).put(eq("autowonder-artifact-daily"), anyString(), any());
    }

    @Test
    void downloadLinkRejectsMissingArtifact() {
        when(artifactDao.findById(77L)).thenReturn(null);
        assertThrows(BizException.class, () -> service.downloadUrl(1L, 5L, "key-a", 77L));
    }

    @Test
    void downloadLinkRequiresMatchingWorkitemAndType() {
        ArtifactDO artifact = new ArtifactDO();
        artifact.setId(77L);
        artifact.setTenantId(1L);
        artifact.setWorkitemId(100L);
        artifact.setType(DiscussionAttachmentService.TYPE);
        when(artifactDao.findById(77L)).thenReturn(artifact);
        when(artifactService.getDownloadUrl(77L, 1L)).thenReturn("https://artifact/a");

        assertEquals("https://artifact/a", service.downloadUrl(1L, 5L, "key-a", 77L));

        artifact.setType("OTHER");
        assertThrows(BizException.class, () -> service.downloadUrl(1L, 5L, "key-a", 77L));

        artifact.setType(DiscussionAttachmentService.TYPE);
        artifact.setWorkitemId(999L);
        assertThrows(BizException.class, () -> service.downloadUrl(1L, 5L, "key-a", 77L));
    }
}
