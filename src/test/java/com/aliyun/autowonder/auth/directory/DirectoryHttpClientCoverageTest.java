package com.aliyun.autowonder.auth.directory;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Map;

class DirectoryHttpClientCoverageTest {

    @Test
    void rejectsNonWhitelistedHostsSchemesUserInfoAndPortsBeforeAnyRequest() {
        var client = new DirectoryHttpClient();
        for (String url :
                new String[] {
                    "http://oapi.dingtalk.com/topapi/v2/department/get",
                    "https://evil.example.test/topapi/v2/department/get",
                    "https://user@oapi.dingtalk.com/topapi/v2/department/get",
                    "https://oapi.dingtalk.com:8443/topapi/v2/department/get",
                    "ftp://qyapi.weixin.qq.com/cgi-bin/gettoken"
                }) {
            assertThrows(
                    RuntimeException.class,
                    () -> client.request("GET", url, null, Map.of()),
                    "expected rejection for " + url);
        }
    }

    @Test
    void returnsCachedPageWithoutTouchingTheNetwork() {
        var pages = mock(DirectoryPageStore.class);
        var client = new DirectoryHttpClient();
        ReflectionTestUtils.setField(client, "pages", pages);
        when(pages.cached(anyString()))
                .thenReturn("{\"errcode\":0,\"result\":{\"name\":\"cached\"}}");
        Map<String, Object> result =
                client.request(
                        "GET",
                        "https://oapi.dingtalk.com/topapi/v2/department/get?access_token=abc",
                        null,
                        Map.of());
        assertEquals(0, ((Number) result.get("errcode")).intValue());
        verify(pages).cached(anyString());
        verify(pages, never()).save(anyString(), anyString());

        Map<String, Object> post =
                client.request(
                        "POST",
                        "https://open.feishu.cn/open-apis/contact/v3/users/find_by_department?department_id=0",
                        Map.of("page_size", 50),
                        Map.of("Authorization", "Bearer token"));
        assertEquals(0, ((Number) post.get("errcode")).intValue());
        verify(pages, times(2)).cached(anyString());
    }

    @Test
    void tokenAcquisitionRequestsAreNeverServedFromCache() {
        var pages = mock(DirectoryPageStore.class);
        var client = new DirectoryHttpClient();
        ReflectionTestUtils.setField(client, "pages", pages);
        when(pages.cached(anyString())).thenReturn("{\"access_token\":\"should-not-be-used\"}");
        // An invalid header name fails request construction deterministically before any network
        // I/O.
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        client.request(
                                "GET",
                                "https://qyapi.weixin.qq.com/cgi-bin/gettoken?corpid=c&corpsecret=s",
                                null,
                                Map.of("Bad Header", "example")));
        verify(pages, never()).cached(anyString());
    }

    @Test
    void retryAfterParsesSecondsHttpDatesAndFallsBackToDefault() {
        assertEquals(1, DirectoryHttpClient.retryAfter("0"));
        assertEquals(1, DirectoryHttpClient.retryAfter("-5"));
        assertEquals(7200, DirectoryHttpClient.retryAfter("7200"));
        assertEquals(1, DirectoryHttpClient.retryAfter("Wed, 21 Oct 2015 07:28:00 GMT"));
        assertEquals(60, DirectoryHttpClient.retryAfter("not-a-date"));
        assertEquals(60, DirectoryHttpClient.retryAfter("99999999999999999999999"));
        assertEquals(60, DirectoryHttpClient.retryAfter(null));
    }
}
