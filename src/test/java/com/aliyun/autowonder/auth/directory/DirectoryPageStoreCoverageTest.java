package com.aliyun.autowonder.auth.directory;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.Date;
import java.util.Map;

class DirectoryPageStoreCoverageTest {

    @Test
    void beginReusesOnlyUnexpiredReadingSessionForSameVersion() {
        var dao = mock(DirectoryPageDao.class);
        var writes = mock(DirectoryWriteDao.class);
        var store = new DirectoryPageStore(dao, writes);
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
                                "existing"));
        assertEquals("existing", store.begin(1L, 2L));
        verify(writes).lockSource(1L);
        verify(dao, never()).clear(anyString());
        verify(dao, never()).start(anyLong(), anyLong(), anyString());
    }

    @Test
    void beginReplacesExpiredOrDifferentVersionOrCompletedSessions() {
        for (String scenario : new String[] {"expired", "version", "completed"}) {
            var dao = mock(DirectoryPageDao.class);
            var writes = mock(DirectoryWriteDao.class);
            var store = new DirectoryPageStore(dao, writes);
            Date expiry =
                    scenario.equals("expired")
                            ? new Date(System.currentTimeMillis() - 1000)
                            : new Date(System.currentTimeMillis() + 60000);
            when(dao.session(1L))
                    .thenReturn(
                            Map.of(
                                    "status",
                                    scenario.equals("completed") ? "COMPLETE" : "READING",
                                    "config_version",
                                    scenario.equals("version") ? 1L : 2L,
                                    "expires_at",
                                    expiry,
                                    "generation",
                                    "old-" + scenario));
            var generation = ArgumentCaptor.forClass(String.class);
            String result = store.begin(1L, 2L);
            assertNotEquals("old-" + scenario, result);
            verify(dao).clear("old-" + scenario);
            verify(dao).start(eq(1L), eq(2L), generation.capture());
            assertEquals(result, generation.getValue());
        }
    }

    @Test
    void beginStartsFreshGenerationWhenNoSessionExists() {
        var dao = mock(DirectoryPageDao.class);
        var store = new DirectoryPageStore(dao, mock(DirectoryWriteDao.class));
        when(dao.session(1L)).thenReturn(null);
        String generation = store.begin(1L, 3L);
        assertNotNull(generation);
        verify(dao, never()).clear(anyString());
        verify(dao).start(1L, 3L, generation);
    }

    @Test
    void cachedReadsOnlyFromActiveThreadScope() {
        var dao = mock(DirectoryPageDao.class);
        var store = new DirectoryPageStore(dao, mock(DirectoryWriteDao.class));
        assertNull(store.cached("page-key"));
        verifyNoInteractions(dao);
        DirectoryPageStore.activate(1L, "gen-1");
        try {
            when(dao.page("gen-1", DirectoryConfigurationService.digest("page-key")))
                    .thenReturn("{\"rows\":[]}");
            assertEquals("{\"rows\":[]}", store.cached("page-key"));
        } finally {
            DirectoryPageStore.clearContext();
        }
    }

    @Test
    void saveSkipsWithoutScopeAndEnforcesByteAccounting() {
        var dao = mock(DirectoryPageDao.class);
        var store = new DirectoryPageStore(dao, mock(DirectoryWriteDao.class));
        store.save("page", "body");
        verifyNoInteractions(dao);

        DirectoryPageStore.activate(1L, "gen-2");
        try {
            // Duplicate page save does not increment bytes again.
            when(dao.save("gen-2", DirectoryConfigurationService.digest("page"), "body"))
                    .thenReturn(0);
            store.save("page", "body");
            verify(dao, never()).increment(anyString(), anyInt());

            // Newly inserted page increments by UTF-8 byte length.
            when(dao.save("gen-2", DirectoryConfigurationService.digest("page"), "body"))
                    .thenReturn(1);
            when(dao.increment("gen-2", 4)).thenReturn(1);
            store.save("page", "body");
            verify(dao).increment("gen-2", 4);

            // An increment of zero means the staging cap or status changed concurrently.
            when(dao.increment("gen-2", 4)).thenReturn(0);
            assertThrows(RuntimeException.class, () -> store.save("page", "body"));
        } finally {
            DirectoryPageStore.clearContext();
        }
    }

    @Test
    void completeDiscardAndCompleteCurrentFollowThreadScope() {
        var dao = mock(DirectoryPageDao.class);
        var writes = mock(DirectoryWriteDao.class);
        var store = new DirectoryPageStore(dao, writes);
        store.discardCurrent();
        store.completeCurrent();
        verifyNoInteractions(dao, writes);

        DirectoryPageStore.activate(7L, "gen-7");
        try {
            store.discardCurrent();
            verify(dao).clear("gen-7");
            store.completeCurrent();
            verify(writes).lockSource(7L);
            verify(dao).complete(7L, "gen-7");
            verify(dao, times(2)).clear("gen-7");
        } finally {
            DirectoryPageStore.clearContext();
        }

        store.complete(9L, "gen-9");
        verify(writes).lockSource(9L);
        verify(dao).complete(9L, "gen-9");
        verify(dao).clear("gen-9");
    }

    @Test
    void requestKeyRedactsSecretsCaseInsensitivelyAndIncludesBody() {
        String key =
                DirectoryPageStore.requestKey(
                        "GET",
                        "https://qyapi.weixin.qq.com/cgi-bin/gettoken?Access_Token=secret-a&appsecret=secret-b&corpsecret=secret-c&x=1",
                        null);
        assertTrue(key.startsWith("GET:"));
        assertTrue(key.endsWith(":"));
        assertFalse(key.contains("secret-a"));
        assertFalse(key.contains("secret-b"));
        assertFalse(key.contains("secret-c"));
        assertTrue(key.contains("Access_Token=REDACTED"));
        assertTrue(key.contains("appsecret=REDACTED"));
        assertTrue(key.contains("corpsecret=REDACTED"));
        assertTrue(key.contains("x=1"));

        String post =
                DirectoryPageStore.requestKey(
                        "POST", "https://oapi.dingtalk.com/topapi/v2/department/get", Map.of("a", 1));
        assertTrue(post.contains("{\"a\":1}"));
    }
}
