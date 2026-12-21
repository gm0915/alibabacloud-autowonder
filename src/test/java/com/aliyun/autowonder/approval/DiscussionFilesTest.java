package com.aliyun.autowonder.approval;

import com.aliyun.autowonder.access.WorkspaceDomainGuard;
import com.aliyun.autowonder.artifact.ArtifactDO;
import com.aliyun.autowonder.artifact.ArtifactDao;
import com.aliyun.autowonder.artifact.RequirementDocumentService;
import com.aliyun.autowonder.common.error.BizException;
import com.aliyun.autowonder.storage.ObjectStorage;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import java.nio.charset.StandardCharsets;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class DiscussionFilesTest {
    final DiscussionService discussions = mock(DiscussionService.class);
    final DiscussionDao dao = mock(DiscussionDao.class);
    final ArtifactDao artifacts = mock(ArtifactDao.class);
    final ObjectStorage storage = mock(ObjectStorage.class);
    final RequirementDocumentService documents = mock(RequirementDocumentService.class);
    final DiscussionAttachmentService uploads = mock(DiscussionAttachmentService.class);
    final WorkspaceDomainGuard guard = mock(WorkspaceDomainGuard.class);
    final DiscussionFiles files = new DiscussionFiles(discussions, dao, uploads, artifacts, storage, documents, guard);
    final DiscussionDao.DiscussionRow row = new DiscussionDao.DiscussionRow(10, 1, 100, "d", "OPEN", 1, null, null, 5, null);
    final byte[] body = "# 首页".getBytes(StandardCharsets.UTF_8);

    ArtifactDO artifact(long id) {
        var item = new ArtifactDO();
        item.setId(id);
        item.setTenantId(1L);
        item.setWorkitemId(100L);
        item.setType("DISCUSSION_ATTACHMENT");
        item.setName("spec.md");
        item.setSize((long) body.length);
        item.setMetaJson("{\"discussionId\":10}");
        item.setOssRef("ref" + id);
        return item;
    }

    @BeforeEach void setup() {
        when(discussions.requireReadable(1, 5, "d")).thenReturn(row);
        when(discussions.requireWritable(1, 5, "d")).thenReturn(row);
        var foreign = artifact(4);
        foreign.setMetaJson("{\"discussionId\":999}");
        var items = List.of(artifact(1), artifact(2), artifact(3), foreign);
        when(dao.visibleAttachmentRefs(eq(10L), anyBoolean())).thenReturn(List.of(
                "[1,4]", "[{\"id\":2,\"name\":\"ignore.md\"}]", "legacy"));
        when(artifacts.listByWorkitemAndType(1L, 100L, "DISCUSSION_ATTACHMENT")).thenReturn(items);
        when(artifacts.listDocumentsForUpdate(1L, "WORKITEM", 100L, "DISCUSSION_ATTACHMENT")).thenReturn(items);
        when(artifacts.findById(2L)).thenReturn(items.get(1));
        when(storage.get("ref2", body.length)).thenReturn(body);
    }

    @Test void onlyLatestPostedVersionIsVisibleAndReadable() {
        assertEquals(List.of(2L), files.list(1, 5, "d").stream().map(DiscussionFiles.File::id).toList());
        for (long id : new long[]{1, 3, 4, 55}) {
            assertThrows(BizException.class, () -> files.preview(1, 5, "d", id));
        }
        verifyNoInteractions(storage);
        assertEquals("# 首页", files.preview(1, 5, "d", 2).content());
        when(discussions.requireReadable(1, 5, "d")).thenThrow(new BizException(
                com.aliyun.autowonder.common.error.ErrorCode.NO_PERMISSION));
        assertThrows(BizException.class, () -> files.list(1, 5, "d"));
    }

    @Test void editAppendsAnImmutableRevisionAndRejectsStaleWrites() {
        assertThrows(BizException.class, () -> files.edit(1, 5, "d", 1, "old"));
        assertThrows(BizException.class, () -> files.edit(1, 5, "d", 2, ""));
        verifyNoInteractions(uploads);
        when(uploads.store(eq(1L), eq(5L), eq(row), eq("spec.md"), any()))
                .thenReturn(new DiscussionAttachmentService.AttachmentView(8, "spec.md", 12));
        assertEquals(8L, files.edit(1, 5, "d", 2, "# 修改"));
        verify(discussions).post(eq(1L), eq(5L), eq("d"), argThat(msg -> "[8]".equals(msg.attachmentRefs())));
        verifyNoInteractions(documents);
    }

    @Test void publishingChecksBothVersionsAndSkipsAnAlreadySyncedFile() {
        var doc = artifact(55);
        doc.setType("REQUIREMENT_DOC");
        doc.setName("requirements/spec.md");
        when(artifacts.listByWorkitemAndType(1L, 100L, "REQUIREMENT_DOC")).thenReturn(List.of(doc));
        assertThrows(BizException.class, () -> files.publish(1, 5, "d", 1, 55L));
        assertThrows(BizException.class, () -> files.publish(1, 5, "d", 2, null));
        verifyNoInteractions(documents);
        assertEquals("spec.md", files.publish(1, 5, "d", 2, 55L));
        doc.setMetaJson("{\"source\":\"DISCUSSION\",\"sourcePath\":\"discussion:2\"}");
        assertTrue(files.list(1, 5, "d").getFirst().synced());
        files.publish(1, 5, "d", 2, 55L);
        verify(documents, times(1)).syncDiscussionFile(100L, 1L, 5L, 2L, "spec.md", body, 55L);
    }

    @Test void onlyAnExplicitChiefCommandPublishesAndEditsIncludeActualBytes() {
        for (String text : List.of("@Chief /sync #file:2", "@Chief 请把spec.md同步到需求与设计")) {
            assertTrue(DiscussionFileTurn.prepare(files, row, 5, text, true).sync());
            assertFalse(DiscussionFileTurn.prepare(files, row, 5, text, false).sync());
        }
        assertFalse(DiscussionFileTurn.prepare(files, row, 5, "@Chief 不要把spec.md同步到需求与设计", true).sync());
        var edit = DiscussionFileTurn.prepare(files, row, 5, "@澄清员 更新 #file:2", false);
        assertTrue(edit.prompt().contains("# 首页"));
        assertEquals(2, edit.base().id());
        assertThrows(BizException.class, () -> DiscussionFileTurn.prepare(files, row, 5, "修改 #file:1", false));
        assertThrows(BizException.class, () -> DiscussionFileTurn.prepare(files, row, 5, "修改 #file:2 #file:4", false));
    }

    @Test void catalogToleratesMalformedRefsAndIgnoresNonArtifactIds() {
        when(dao.visibleAttachmentRefs(eq(10L), eq(false))).thenReturn(List.of(
                "not-json", "null", "[{\"id\":\"abc\"},{\"id\":0},{\"id\":2}]"));

        assertEquals(List.of(2L), files.list(1, 5, "d").stream().map(DiscussionFiles.File::id).toList());
    }

    @Test void previewRejectsOversizeNonMarkdownAndBinaryDrafts() {
        var big = artifact(6);
        big.setName("big.md");
        big.setSize(2L * 1024 * 1024);
        var text = artifact(7);
        text.setName("spec.txt");
        var live = List.of(artifact(2), big, text);
        when(dao.visibleAttachmentRefs(eq(10L), anyBoolean())).thenReturn(List.of("[2,6,7]"));
        when(artifacts.listByWorkitemAndType(1L, 100L, "DISCUSSION_ATTACHMENT")).thenReturn(live);
        when(artifacts.listDocumentsForUpdate(1L, "WORKITEM", 100L, "DISCUSSION_ATTACHMENT")).thenReturn(live);

        assertThrows(BizException.class, () -> files.preview(1, 5, "d", 6));
        assertThrows(BizException.class, () -> files.preview(1, 5, "d", 7));
        when(storage.get("ref2", body.length)).thenReturn(new byte[body.length]);
        assertThrows(BizException.class, () -> files.preview(1, 5, "d", 2));
    }

    @Test void previewRejectsMissingForeignOrTruncatedArtifacts() {
        when(artifacts.findById(2L)).thenReturn(null);
        assertThrows(BizException.class, () -> files.preview(1, 5, "d", 2));

        when(artifacts.findById(2L)).thenReturn(artifact(2));
        when(storage.get("ref2", body.length)).thenReturn(new byte[body.length + 1]);
        assertThrows(BizException.class, () -> files.preview(1, 5, "d", 2));

        when(storage.get("ref2", body.length)).thenReturn(null);
        assertThrows(BizException.class, () -> files.preview(1, 5, "d", 2));
    }

    @Test void editRejectsDraftsLargerThanTheMarkdownLimit() {
        assertThrows(BizException.class, () -> files.edit(1, 5, "d", 2, "x".repeat(1024 * 1024 + 1)));
        verifyNoInteractions(uploads);
    }

    @Test void attachSkipsExistingAttachmentsAndRequiresTheReplyRow() {
        var withFile = new DiscussionService.MessageView(9L, "CHIEF", 5L, "CHIEF_REPLY", "text", null, "[3]",
                "cid", 1L, false);
        assertSame(withFile, files.attach(row, 5, withFile, "notes.md", "x", null));
        verifyNoInteractions(uploads);

        var plain = new DiscussionService.MessageView(9L, "CHIEF", 5L, "CHIEF_REPLY", "text", null, null,
                "cid", 1L, false);
        when(uploads.store(eq(1L), eq(5L), eq(row), eq("notes.md"), any()))
                .thenReturn(new DiscussionAttachmentService.AttachmentView(8, "notes.md", 12));
        when(dao.attachReplyFile(10L, 9L, 8L)).thenReturn(0);
        assertThrows(BizException.class, () -> files.attach(row, 5, plain, "notes.md", "x", null));

        when(dao.attachReplyFile(10L, 9L, 8L)).thenReturn(1);
        var saved = new DiscussionDao.MessageRow(9L, 10L, "CHIEF", 5L, "CHIEF_REPLY", "text", null, "[8]", "cid",
                new java.sql.Timestamp(1), null);
        when(dao.findMessageInDiscussion(10L, 9L)).thenReturn(saved);
        files.attach(row, 5, plain, "notes.md", "x", null);
        verify(dao, org.mockito.Mockito.times(2)).attachReplyFile(10L, 9L, 8L);
        verify(discussions).toView(saved);
    }

    @Test void catalogDropsForeignAndMalformedArtifacts() {
        var foreignTenant = artifact(1);
        foreignTenant.setTenantId(2L);
        var foreignWorkitem = artifact(2);
        foreignWorkitem.setWorkitemId(999L);
        var foreignSource = artifact(3);
        foreignSource.setSourceType("DISPATCH");
        var foreignType = artifact(4);
        foreignType.setType("REQUIREMENT_DOC");
        var noMeta = artifact(5);
        noMeta.setMetaJson(null);
        var otherDiscussion = artifact(6);
        otherDiscussion.setMetaJson("{\"discussionId\":9}");
        var ok = artifact(7);
        when(dao.visibleAttachmentRefs(eq(10L), eq(false))).thenReturn(List.of("[1,2,3,4,5,6,7]"));
        when(artifacts.listByWorkitemAndType(1L, 100L, "DISCUSSION_ATTACHMENT")).thenReturn(List.of(
                foreignTenant, foreignWorkitem, foreignSource, foreignType, noMeta, otherDiscussion, ok));

        assertEquals(List.of(7L), files.list(1, 5, "d").stream().map(DiscussionFiles.File::id).toList());
    }

    @Test void catalogReturnsEmptyWithoutVisibleRefs() {
        when(dao.visibleAttachmentRefs(eq(10L), eq(false))).thenReturn(List.of());
        assertTrue(files.list(1, 5, "d").isEmpty());
    }

    @Test void markdownNamesAreCaseInsensitiveAndNullSafe() {
        assertFalse(DiscussionFiles.markdown(null));
        assertTrue(DiscussionFiles.markdown("SPEC.MD"));
        assertTrue(DiscussionFiles.markdown("a.markdown"));
        assertFalse(DiscussionFiles.markdown("a.txt"));
    }

    @Test void editRejectsDraftNamesWithPathSeparators() {
        var bad = artifact(8);
        bad.setName("dir/spec.md");
        when(dao.visibleAttachmentRefs(eq(10L), anyBoolean())).thenReturn(List.of("[8]"));
        when(artifacts.listByWorkitemAndType(1L, 100L, "DISCUSSION_ATTACHMENT")).thenReturn(List.of(bad));
        when(artifacts.listDocumentsForUpdate(1L, "WORKITEM", 100L, "DISCUSSION_ATTACHMENT")).thenReturn(List.of(bad));

        assertThrows(BizException.class, () -> files.edit(1, 5, "d", 8, "x"));
    }

    @Test void onlyDiscussionSourcedRequirementDocsCountAsSynced() {
        var noMeta = artifact(55);
        noMeta.setType("REQUIREMENT_DOC");
        noMeta.setName("requirements/spec.md");
        noMeta.setMetaJson(null);
        when(artifacts.listByWorkitemAndType(1L, 100L, "REQUIREMENT_DOC")).thenReturn(List.of(noMeta));
        assertFalse(files.list(1, 5, "d").getFirst().synced());

        var otherSource = artifact(55);
        otherSource.setType("REQUIREMENT_DOC");
        otherSource.setName("requirements/spec.md");
        otherSource.setMetaJson("{\"source\":\"UPLOAD\",\"sourcePath\":\"discussion:2\"}");
        when(artifacts.listByWorkitemAndType(1L, 100L, "REQUIREMENT_DOC")).thenReturn(List.of(otherSource));
        assertFalse(files.list(1, 5, "d").getFirst().synced());
    }
}
