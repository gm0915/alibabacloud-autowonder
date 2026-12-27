package com.aliyun.autowonder.approval;

import com.aliyun.autowonder.artifact.RequirementDocumentService;
import com.aliyun.autowonder.artifact.dto.ArtifactVO;
import com.aliyun.autowonder.clarification.ClarificationDao;
import com.aliyun.autowonder.clarification.ClarificationDO;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class DiscussionSpecTest {

    private static final long TENANT = 1L;
    private static final long WORKITEM = 100L;

    private final ClarificationDao clarifications = mock(ClarificationDao.class);
    private final RequirementDocumentService documents = mock(RequirementDocumentService.class);
    private final DiscussionSpec spec = new DiscussionSpec(clarifications, documents);
    private final DiscussionDao.DiscussionRow row =
            new DiscussionDao.DiscussionRow(1L, TENANT, WORKITEM, "key", "OPEN", 1L, null, null, 5L, null);

    private static ArtifactVO artifact(long id, String name, Long size) {
        var item = new ArtifactVO();
        item.setId(id);
        item.setName(name);
        item.setSize(size);
        return item;
    }

    @Test
    void snapshotKeepsMatchingClarificationAndSpecDocumentsOnly() {
        var clarification = new ClarificationDO();
        clarification.setTenantId(TENANT);
        clarification.setContentMd("澄清正文");
        when(clarifications.findByWorkitem(WORKITEM)).thenReturn(clarification);
        when(documents.list(WORKITEM, TENANT)).thenReturn(List.of(
                artifact(2L, "spec.md", 10L),
                artifact(5L, "/dir/SPEC.MD", 20L),
                artifact(3L, "需求规格.txt", 5L),
                artifact(7L, "clarification.markdown", 1L),
                artifact(4L, "notes.md", 5L),
                artifact(8L, "spec.pdf", 5L),
                artifact(6L, null, 5L)));

        var snapshot = spec.snapshot(row);

        assertEquals("澄清正文", snapshot.clarification());
        assertEquals(List.of(7L, 5L, 3L, 2L), snapshot.documents().stream().map(DiscussionSpec.Document::id).toList());
    }

    @Test
    void snapshotDropsClarificationWrittenByAnotherWorkspace() {
        var clarification = new ClarificationDO();
        clarification.setTenantId(2L);
        clarification.setContentMd("别人的澄清");
        when(clarifications.findByWorkitem(WORKITEM)).thenReturn(clarification);
        when(documents.list(WORKITEM, TENANT)).thenReturn(List.of());

        assertNull(spec.snapshot(row).clarification());
    }

    @Test
    void renderReadsSmallMarkdownAndMarksOversizeOrUnknownFiles() {
        when(documents.readDocument(WORKITEM, 2L, TENANT)).thenReturn(
                new RequirementDocumentService.DocumentContent("spec.md", "hello".getBytes(StandardCharsets.UTF_8), "text/markdown"));
        when(documents.readDocument(WORKITEM, 5L, TENANT)).thenReturn(
                new RequirementDocumentService.DocumentContent("later.md", "world".getBytes(StandardCharsets.UTF_8), "text/markdown"));
        var snapshot = new DiscussionSpec.Snapshot("澄清", List.of(
                new DiscussionSpec.Document(2L, "spec.md", 10L),
                new DiscussionSpec.Document(3L, "big.md", 2L * 1024 * 1024),
                new DiscussionSpec.Document(4L, "unknown.md", null),
                new DiscussionSpec.Document(5L, "later.md", 5L)));

        String rendered = spec.render(row, snapshot);

        assertTrue(rendered.contains("\"clarification\""));
        assertTrue(rendered.contains("\"text\":\"hello\""));
        assertTrue(rendered.contains("\"text\":\"world\""));
        assertTrue(rendered.contains("notRead"));
        assertTrue(rendered.contains("big.md"));
        assertTrue(rendered.contains("unknown.md"));
    }

    @Test
    void renderOmitsBlankClarificationAndStopsAfterBudgetIsExhausted() {
        String longText = "x".repeat(13_000);
        when(documents.readDocument(WORKITEM, 2L, TENANT)).thenReturn(
                new RequirementDocumentService.DocumentContent("spec.md", longText.getBytes(StandardCharsets.UTF_8), "text/markdown"));
        var snapshot = new DiscussionSpec.Snapshot("   ", List.of(
                new DiscussionSpec.Document(2L, "spec.md", 13_000L),
                new DiscussionSpec.Document(3L, "next.md", 10L)));

        String rendered = spec.render(row, snapshot);

        assertFalse(rendered.contains("\"clarification\""));
        assertTrue(rendered.contains("spec.md"));
        assertTrue(rendered.contains("next.md"));
        assertTrue(rendered.contains("…"));
    }
}
