package com.aliyun.autowonder.auth.directory;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.aliyun.autowonder.context.AutoWonderContext;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

class DirectoryAuditServiceMaskTest {
    private final DirectoryAuditDao dao = mock(DirectoryAuditDao.class);
    private final DirectoryAuditService service = new DirectoryAuditService(dao);

    @AfterEach
    void tearDown() {
        AutoWonderContext.destroy();
        DirectoryAuditService.run(null);
    }

    @Test
    void maskPreservesShapeWithoutRevealingContent() {
        assertNull(DirectoryAuditService.mask(null));
        assertEquals("", DirectoryAuditService.mask(""));
        assertEquals("a***", DirectoryAuditService.mask("a"));
        assertEquals("a***", DirectoryAuditService.mask("abcde"));
        assertEquals("a***ef", DirectoryAuditService.mask("abcdef"));
        assertEquals("x***yz", DirectoryAuditService.mask("xyz123yz"));
    }

    @Test
    void writePassesMaskedValuesRunIdAndOperator() {
        AutoWonderContext.get().setUserId(42L);
        DirectoryAuditService.run(9L);

        service.write(1L, 2L, 3L, "EVENT", "target", "abcdef", "", "category");

        verify(dao)
                .insert(
                        1L,
                        2L,
                        9L,
                        3L,
                        "EVENT",
                        "target",
                        "a***ef",
                        "",
                        "category",
                        42L);
    }

    @Test
    void writeMasksNullAndShortValuesAndNullRunWhenCleared() {
        AutoWonderContext.get().setUserId(7L);
        DirectoryAuditService.run(null);

        service.write(1L, null, 4L, "EVENT", null, null, "abcde", null);

        verify(dao).insert(1L, null, null, 4L, "EVENT", null, null, "a***", null, 7L);
    }

    @Test
    void listDelegatesToDao() {
        List<Map<String, Object>> rows = List.of(Map.of("event", "RUN_FINISHED"));
        when(dao.list(5L)).thenReturn(rows);

        assertSame(rows, service.list(5L));
        verify(dao).list(5L);
    }
}
