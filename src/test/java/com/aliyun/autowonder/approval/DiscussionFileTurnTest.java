package com.aliyun.autowonder.approval;

import com.aliyun.autowonder.common.error.BizException;
import com.aliyun.autowonder.common.error.ErrorCode;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class DiscussionFileTurnTest {

    private final DiscussionFiles files = mock(DiscussionFiles.class);
    private final DiscussionDao.DiscussionRow row =
            new DiscussionDao.DiscussionRow(10L, 1L, 100L, "d", "OPEN", 1L, null, null, 5L, null);

    private static DiscussionFiles.File draft(long id, String name) {
        return new DiscussionFiles.File(id, name, 10L, name.endsWith(".md"), null, false);
    }

    @Test
    void returnsNullWhenThereIsNoTextOrFileIntent() {
        assertNull(DiscussionFileTurn.prepare(files, row, 5, null, false));
        assertNull(DiscussionFileTurn.prepare(files, row, 5, "hello there", false));
        verifyNoInteractions(files);
    }

    @Test
    void ambiguousOrUnknownFileReferencesAreStale() {
        when(files.list(1, 5, "d")).thenReturn(List.of(draft(1L, "a.md"), draft(2L, "b.md")));

        assertThrows(BizException.class, () -> DiscussionFileTurn.prepare(files, row, 5, "修改 a.md b.md", false));
        assertThrows(BizException.class, () -> DiscussionFileTurn.prepare(files, row, 5, "修改 #file:9", false));
        assertThrows(BizException.class, () -> DiscussionFileTurn.prepare(files, row, 5, "修改 #file:1 #file:2", false));
    }

    @Test
    void singleMarkdownDraftIsSelectedForChangeRequests() {
        var spec = draft(1L, "spec.md");
        when(files.list(1, 5, "d")).thenReturn(List.of(spec));
        when(files.readMarkdown(row, spec)).thenReturn("# body");

        var turn = DiscussionFileTurn.prepare(files, row, 5, "请修改文档", false);

        assertEquals(1L, turn.base().id());
        assertTrue(turn.prompt().contains("# body"));
    }

    @Test
    void oversizeMarkdownSurfacesTheLimitError() {
        var spec = draft(1L, "spec.md");
        when(files.list(1, 5, "d")).thenReturn(List.of(spec));
        when(files.readMarkdown(row, spec)).thenThrow(
                BizException.keyed(ErrorCode.PARAM_INVALID, "discussion.error.file_too_long", null, "x"));

        assertThrows(BizException.class, () -> DiscussionFileTurn.prepare(files, row, 5, "修改 #file:1", false));
    }
}
