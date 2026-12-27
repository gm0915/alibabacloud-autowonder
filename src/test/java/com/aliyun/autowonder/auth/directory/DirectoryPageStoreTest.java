package com.aliyun.autowonder.auth.directory;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import org.junit.jupiter.api.Test;

import java.util.*;

class DirectoryPageStoreTest {
    @Test
    void reusesOnlyCurrentUnexpiredVersionAndNeverKeepsTokenInRequestKey() {
        var dao = mock(DirectoryPageDao.class);
        var store = new DirectoryPageStore(dao, mock(DirectoryWriteDao.class));
        when(dao.session(1L))
                .thenReturn(
                        Map.of(
                                "status",
                                "READING",
                                "config_version",
                                2L,
                                "expires_at",
                                new Date(System.currentTimeMillis() + 60000),
                                "generation",
                                "resume-generation"));
        assertEquals("resume-generation", store.begin(1L, 2L));
        assertNotEquals("resume-generation", store.begin(1L, 3L));
        String key =
                DirectoryPageStore.requestKey(
                        "GET",
                        "https://qyapi.weixin.qq.com/cgi-bin/user/list?access_token=PRIVATE_TOKEN&department_id=1",
                        null);
        assertFalse(key.contains("PRIVATE_TOKEN"));
        assertTrue(key.contains("department_id=1"));
    }

    @Test
    void savesAnActualPageOnceAndClearsThreadContext() {
        var dao = mock(DirectoryPageDao.class);
        var store = new DirectoryPageStore(dao, mock(DirectoryWriteDao.class));
        DirectoryPageStore.activate(1L, "generation");
        try {
            when(dao.save(anyString(), anyString(), anyString())).thenReturn(1);
            when(dao.increment(anyString(), anyInt())).thenReturn(1);
            store.save("page-1", "{\"rows\":[]}");
            verify(dao).save(eq("generation"), anyString(), eq("{\"rows\":[]}"));
        } finally {
            DirectoryPageStore.clearContext();
        }
        assertNull(store.cached("page-1"));
    }
}
