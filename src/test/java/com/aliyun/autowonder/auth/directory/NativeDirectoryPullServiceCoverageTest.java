package com.aliyun.autowonder.auth.directory;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.AbstractList;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

class NativeDirectoryPullServiceCoverageTest {

    @Test
    void staticHelpersCoverEncodingLookupAndValidation() {
        assertEquals("2", NativeDirectoryPullService.rootParent("2", "1"));
        assertNull(NativeDirectoryPullService.rootParent(null, "1"));
        assertNull(NativeDirectoryPullService.rootParent("1", "1"));
        assertNull(NativeDirectoryPullService.rootParent("0", "1"));
        assertEquals("a+b%26c", NativeDirectoryPullService.enc("a b&c"));
        assertEquals("x", NativeDirectoryPullService.text("x"));
        assertNull(NativeDirectoryPullService.text(null));
        assertEquals("v", NativeDirectoryPullService.required(Map.of("k", "v"), "k"));
        assertEquals("5", NativeDirectoryPullService.required(Map.of("k", 5), "k"));
        List<Map<String, Object>> bad =
                List.<Map<String, Object>>of(
                        Map.of(), Map.of("k", ""), Map.of("k", "  "));
        for (Map<String, Object> map : bad) {
            assertThrows(
                    RuntimeException.class, () -> NativeDirectoryPullService.required(map, "k"));
        }
        assertTrue(NativeDirectoryPullService.map(null).isEmpty());
        assertTrue(NativeDirectoryPullService.map("x").isEmpty());
        assertEquals("v", NativeDirectoryPullService.map(Map.of("k", "v")).get("k"));
        assertEquals(
                List.of(Map.of("k", "v")),
                NativeDirectoryPullService.items(List.of(Map.of("k", "v"))));
        assertThrows(RuntimeException.class, () -> NativeDirectoryPullService.items("x"));
        assertThrows(
                RuntimeException.class, () -> NativeDirectoryPullService.items(List.of("x")));
        Map<String, Object> success = Map.of("errcode", 0);
        assertSame(success, NativeDirectoryPullService.checked(success, "errcode"));
    }

    @Test
    void checkedClassifiesEveryUpstreamCredentialAndPermissionCode() {
        for (String code : List.of("40014", "42001", "99991663", "99991664", "99991665")) {
            DirectoryUpstreamException failure =
                    assertThrows(
                            DirectoryUpstreamException.class,
                            () -> NativeDirectoryPullService.checked(Map.of("errcode", code), "errcode"));
            assertEquals("TOKEN_EXPIRED", failure.category());
        }
        for (String code : List.of("40001", "40013", "10003", "99991662")) {
            DirectoryUpstreamException failure =
                    assertThrows(
                            DirectoryUpstreamException.class,
                            () -> NativeDirectoryPullService.checked(Map.of("errcode", code), "errcode"));
            assertEquals("CREDENTIAL_REJECTED", failure.category());
        }
        for (String code : List.of("48002", "60011", "99991672")) {
            DirectoryUpstreamException failure =
                    assertThrows(
                            DirectoryUpstreamException.class,
                            () -> NativeDirectoryPullService.checked(Map.of("errcode", code), "errcode"));
            assertEquals("PERMISSION_DENIED", failure.category());
        }
        assertThrows(
                RuntimeException.class,
                () -> NativeDirectoryPullService.checked(Map.of("errcode", "1"), "errcode"));
        assertThrows(
                RuntimeException.class,
                () -> NativeDirectoryPullService.checked(Map.of(), "errcode"));
    }

    @Test
    void pullRejectsUnknownTypeAndRejectsOrRetriesUpstreamTokens() {
        var http = mock(DirectoryHttpClient.class);
        var unknown = new DirectorySourceDO();
        unknown.setId(1L);
        unknown.setSourceType("SCIM");
        assertThrows(
                RuntimeException.class,
                () -> new NativeDirectoryPullService(http).pull(unknown, Map.of(), "secret"));

        var wecom = new DirectorySourceDO();
        wecom.setId(2L);
        wecom.setSourceType("WECOM");
        wecom.setTenantScope("corp-a");
        var service = new NativeDirectoryPullService(http);
        when(http.request(anyString(), anyString(), any(), anyMap()))
                .thenReturn(Map.of("errcode", 40001));
        DirectoryUpstreamException rejected =
                assertThrows(
                        DirectoryUpstreamException.class,
                        () -> service.pull(wecom, Map.of(), "secret"));
        assertEquals("CREDENTIAL_REJECTED", rejected.category());
        verify(http, times(1)).request(anyString(), anyString(), any(), anyMap());

        reset(http);
        when(http.request(anyString(), anyString(), any(), anyMap()))
                .thenReturn(Map.of("errcode", 40014));
        DirectoryUpstreamException retried =
                assertThrows(
                        DirectoryUpstreamException.class,
                        () -> service.pull(wecom, Map.of(), "secret"));
        assertEquals("CREDENTIAL_REJECTED", retried.category());
        verify(http, times(2)).request(anyString(), anyString(), any(), anyMap());

        reset(http);
        when(http.request(anyString(), anyString(), any(), anyMap()))
                .thenReturn(Map.of("errcode", 48002));
        DirectoryUpstreamException denied =
                assertThrows(
                        DirectoryUpstreamException.class,
                        () -> service.pull(wecom, Map.of(), "secret"));
        assertEquals("PERMISSION_DENIED", denied.category());
    }

    @Test
    void wecomRetriesExpiredTokenAndConsumesDepartmentsUsersAndStatuses() {
        var http = mock(DirectoryHttpClient.class);
        AtomicInteger tokenCalls = new AtomicInteger();
        when(http.request(anyString(), anyString(), any(), anyMap()))
                .thenAnswer(
                        inv -> {
                            String method = inv.getArgument(0);
                            String url = inv.getArgument(1);
                            if (url.contains("gettoken")) {
                                return tokenCalls.incrementAndGet() == 1
                                        ? Map.of("errcode", 40014)
                                        : Map.of("errcode", 0, "access_token", "tok");
                            }
                            if (url.contains("department/list")) {
                                return Map.of(
                                        "errcode",
                                        0,
                                        "department",
                                        List.of(
                                                Map.of("id", 1, "name", "Root", "parentid", 1),
                                                Map.of("id", 2, "name", "Child", "parentid", 1)));
                            }
                            if (url.contains("department_id=1")) {
                                return Map.of(
                                        "errcode",
                                        0,
                                        "userlist",
                                        List.of(
                                                Map.of("userid", "u1", "name", "One", "status", "2"),
                                                Map.of("userid", "u2", "name", "Two", "status", "5"),
                                                Map.of("userid", "u3", "name", "Three", "status", "1")));
                            }
                            return Map.of("errcode", 0, "userlist", List.of());
                        });
        var source = new DirectorySourceDO();
        source.setId(3L);
        source.setSourceType("WECOM");
        source.setTenantScope("corp-a");
        var service = new NativeDirectoryPullService(http);
        var result = service.pull(source, Map.of("rootDepartmentId", "1"), "secret");
        assertEquals(2, tokenCalls.get());
        assertEquals(Set.of("u1", "u2", "u3"), result.users().keySet());
        assertEquals(2, result.objects().stream().filter(o -> "ORG".equals(o.getObjectType())).count());
        assertEquals(
                0,
                result.objects().stream()
                        .filter(o -> "u1".equals(o.getExternalId()))
                        .findFirst()
                        .orElseThrow()
                        .getActive());
        assertEquals(
                0,
                result.objects().stream()
                        .filter(o -> "u2".equals(o.getExternalId()))
                        .findFirst()
                        .orElseThrow()
                        .getActive());
        assertEquals(
                1,
                result.objects().stream()
                        .filter(o -> "u3".equals(o.getExternalId()))
                        .findFirst()
                        .orElseThrow()
                        .getActive());
        assertNull(
                result.objects().stream()
                        .filter(o -> "1".equals(o.getExternalId()))
                        .findFirst()
                        .orElseThrow()
                        .getParentExternalId());
        assertEquals(
                "1",
                result.objects().stream()
                        .filter(o -> "2".equals(o.getExternalId()))
                        .findFirst()
                        .orElseThrow()
                        .getParentExternalId());

        // A second pull reuses the cached token issued during the retry.
        service.pull(source, Map.of("rootDepartmentId", "1"), "secret");
        assertEquals(2, tokenCalls.get());
    }

    @Test
    void wecomRejectsMissingDepartmentIdUserListShapeAndMissingUserId() {
        var missingDepartment = mock(DirectoryHttpClient.class);
        when(missingDepartment.request(anyString(), anyString(), any(), anyMap()))
                .thenAnswer(
                        inv -> {
                            String url = inv.getArgument(1);
                            if (url.contains("gettoken"))
                                return Map.of("errcode", 0, "access_token", "tok");
                            return Map.of(
                                    "errcode",
                                    0,
                                    "department",
                                    List.of(Map.of("name", "NoId")));
                        });
        assertThrows(
                RuntimeException.class,
                () ->
                        new NativeDirectoryPullService(missingDepartment)
                                .pull(wecomSource(4L), Map.of(), "secret"));

        var malformedDepartments = mock(DirectoryHttpClient.class);
        when(malformedDepartments.request(anyString(), anyString(), any(), anyMap()))
                .thenAnswer(
                        inv -> {
                            String url = inv.getArgument(1);
                            if (url.contains("gettoken"))
                                return Map.of("errcode", 0, "access_token", "tok");
                            return Map.of("errcode", 0, "department", "not-a-list");
                        });
        assertThrows(
                RuntimeException.class,
                () ->
                        new NativeDirectoryPullService(malformedDepartments)
                                .pull(wecomSource(5L), Map.of(), "secret"));

        var missingUser = mock(DirectoryHttpClient.class);
        when(missingUser.request(anyString(), anyString(), any(), anyMap()))
                .thenAnswer(
                        inv -> {
                            String url = inv.getArgument(1);
                            if (url.contains("gettoken"))
                                return Map.of("errcode", 0, "access_token", "tok");
                            if (url.contains("department/list"))
                                return Map.of(
                                        "errcode",
                                        0,
                                        "department",
                                        List.of(Map.of("id", 1, "name", "Root", "parentid", 0)));
                            return Map.of(
                                    "errcode", 0, "userlist", List.of(Map.of("name", "NoId")));
                        });
        assertThrows(
                RuntimeException.class,
                () ->
                        new NativeDirectoryPullService(missingUser)
                                .pull(wecomSource(6L), Map.of(), "secret"));
    }

    @Test
    void dingConsumesMultiplePagesAndRejectsBadCursorsAndMissingIds() {
        var http = mock(DirectoryHttpClient.class);
        when(http.request(anyString(), anyString(), any(), anyMap()))
                .thenAnswer(
                        inv -> {
                            String method = inv.getArgument(0);
                            String url = inv.getArgument(1);
                            Map<?, ?> body = inv.getArgument(2);
                            if (url.contains("gettoken"))
                                return Map.of("errcode", 0, "access_token", "tok");
                            if (url.contains("department/get"))
                                return Map.of(
                                        "errcode",
                                        0,
                                        "result",
                                        Map.of(
                                                "dept_id",
                                                body.get("dept_id"),
                                                "name",
                                                "Root",
                                                "parent_id",
                                                body.get("dept_id")));
                            if (url.contains("department/listsub"))
                                return Map.of("errcode", 0, "result", List.of());
                            long cursor = ((Number) body.get("cursor")).longValue();
                            if (cursor == 0)
                                return Map.of(
                                        "errcode",
                                        0,
                                        "result",
                                        Map.of(
                                                "list",
                                                List.of(
                                                        Map.of("userid", "u1", "name", "One"),
                                                        Map.of("userid", "u1", "name", "Dup")),
                                                "has_more",
                                                true,
                                                "next_cursor",
                                                7));
                            return Map.of(
                                    "errcode",
                                    0,
                                    "result",
                                    Map.of(
                                            "list",
                                            List.of(Map.of("userid", "u2", "name", "Two")),
                                            "has_more",
                                            false));
                        });
        var source = new DirectorySourceDO();
        source.setId(7L);
        source.setSourceType("DINGTALK");
        source.setTenantScope("corp-a");
        var result =
                new NativeDirectoryPullService(http)
                        .pull(source, Map.of("rootDepartmentId", "1", "appId", "app"), "secret");
        assertEquals(Set.of("u1", "u2"), result.users().keySet());
        assertEquals(
                2, result.objects().stream().filter(o -> "USER".equals(o.getObjectType())).count());
        assertEquals(
                List.of("u1", "u2"),
                result.objects().stream()
                        .filter(o -> "USER".equals(o.getObjectType()))
                        .map(DirectoryObjectDO::getExternalId)
                        .toList());
        assertNull(
                result.objects().stream()
                        .filter(o -> "ORG".equals(o.getObjectType()))
                        .findFirst()
                        .orElseThrow()
                        .getParentExternalId());

        // non-numeric next_cursor is rejected
        var badNext = mock(DirectoryHttpClient.class);
        when(badNext.request(anyString(), anyString(), any(), anyMap()))
                .thenAnswer(
                        inv -> {
                            String url = inv.getArgument(1);
                            if (url.contains("gettoken"))
                                return Map.of("errcode", 0, "access_token", "tok");
                            if (url.contains("department/get"))
                                return Map.of(
                                        "errcode", 0, "result", Map.of("name", "Root"));
                            if (url.contains("department/listsub"))
                                return Map.of("errcode", 0, "result", List.of());
                            return Map.of(
                                    "errcode",
                                    0,
                                    "result",
                                    Map.of(
                                            "list",
                                            List.of(),
                                            "has_more",
                                            true,
                                            "next_cursor",
                                            "not-a-number"));
                        });
        assertThrows(
                RuntimeException.class,
                () ->
                        new NativeDirectoryPullService(badNext)
                                .pull(source, Map.of("appId", "app"), "secret"));

        // repeating cursor 0 is rejected as a loop
        var loopCursor = mock(DirectoryHttpClient.class);
        when(loopCursor.request(anyString(), anyString(), any(), anyMap()))
                .thenAnswer(
                        inv -> {
                            String url = inv.getArgument(1);
                            if (url.contains("gettoken"))
                                return Map.of("errcode", 0, "access_token", "tok");
                            if (url.contains("department/get"))
                                return Map.of("errcode", 0, "result", Map.of("name", "Root"));
                            if (url.contains("department/listsub"))
                                return Map.of("errcode", 0, "result", List.of());
                            return Map.of(
                                    "errcode",
                                    0,
                                    "result",
                                    Map.of(
                                            "list",
                                            List.of(),
                                            "has_more",
                                            true,
                                            "next_cursor",
                                            0));
                        });
        assertThrows(
                RuntimeException.class,
                () ->
                        new NativeDirectoryPullService(loopCursor)
                                .pull(source, Map.of("appId", "app"), "secret"));

        // child without dept_id and user without userid are rejected
        var missingChild = mock(DirectoryHttpClient.class);
        when(missingChild.request(anyString(), anyString(), any(), anyMap()))
                .thenAnswer(
                        inv -> {
                            String url = inv.getArgument(1);
                            if (url.contains("gettoken"))
                                return Map.of("errcode", 0, "access_token", "tok");
                            if (url.contains("department/get"))
                                return Map.of("errcode", 0, "result", Map.of("name", "Root"));
                            if (url.contains("department/listsub"))
                                return Map.of(
                                        "errcode",
                                        0,
                                        "result",
                                        List.of(Map.of("name", "NoId")));
                            return Map.of(
                                    "errcode",
                                    0,
                                    "result",
                                    Map.of("list", List.of(), "has_more", false));
                        });
        assertThrows(
                RuntimeException.class,
                () ->
                        new NativeDirectoryPullService(missingChild)
                                .pull(source, Map.of("appId", "app"), "secret"));

        var missingUser = mock(DirectoryHttpClient.class);
        when(missingUser.request(anyString(), anyString(), any(), anyMap()))
                .thenAnswer(
                        inv -> {
                            String url = inv.getArgument(1);
                            if (url.contains("gettoken"))
                                return Map.of("errcode", 0, "access_token", "tok");
                            if (url.contains("department/get"))
                                return Map.of("errcode", 0, "result", Map.of("name", "Root"));
                            if (url.contains("department/listsub"))
                                return Map.of("errcode", 0, "result", List.of());
                            return Map.of(
                                    "errcode",
                                    0,
                                    "result",
                                    Map.of(
                                            "list",
                                            List.of(Map.of("name", "NoId")),
                                            "has_more",
                                            false));
                        });
        assertThrows(
                RuntimeException.class,
                () ->
                        new NativeDirectoryPullService(missingUser)
                                .pull(source, Map.of("appId", "app"), "secret"));
    }

    @Test
    void feishuConsumesPagesCachesTokenAndMapsResignedAndFrozenStatuses() {
        var http = mock(DirectoryHttpClient.class);
        AtomicInteger tokenCalls = new AtomicInteger();
        when(http.request(anyString(), anyString(), any(), anyMap()))
                .thenAnswer(
                        inv -> {
                            String url = inv.getArgument(1);
                            if (url.contains("tenant_access_token")) {
                                tokenCalls.incrementAndGet();
                                return Map.of(
                                        "code", 0, "tenant_access_token", "tenant-token");
                            }
                            if (url.contains("/children")) {
                                if (url.contains("/departments/0/children"))
                                    return Map.of(
                                            "code",
                                            0,
                                            "data",
                                            Map.of(
                                                    "items",
                                                    List.of(Map.of("department_id", "d1")),
                                                    "has_more",
                                                    false));
                                return Map.of(
                                        "code", 0, "data", Map.of("items", List.of(), "has_more", false));
                            }
                            if (url.contains("find_by_department")) {
                                if (url.contains("department_id=0")) {
                                    if (url.contains("page_token=p2"))
                                        return Map.of(
                                                "code",
                                                0,
                                                "data",
                                                Map.of(
                                                        "items",
                                                        List.of(
                                                                Map.of(
                                                                        "user_id",
                                                                        "u3",
                                                                        "name",
                                                                        "Three")),
                                                        "has_more",
                                                        false));
                                    return Map.of(
                                            "code",
                                            0,
                                            "data",
                                            Map.of(
                                                    "items",
                                                    List.of(
                                                            Map.of(
                                                                    "user_id",
                                                                    "u1",
                                                                    "name",
                                                                    "One",
                                                                    "status",
                                                                    Map.of("is_resigned", true)),
                                                            Map.of(
                                                                    "user_id",
                                                                    "u2",
                                                                    "name",
                                                                    "Two",
                                                                    "status",
                                                                    Map.of("is_frozen", true)),
                                                            Map.of(
                                                                    "user_id",
                                                                    "u3",
                                                                    "name",
                                                                    "Three",
                                                                    "status",
                                                                    Map.of())),
                                                    "has_more",
                                                    true,
                                                    "page_token",
                                                    "p2"));
                                }
                                return Map.of(
                                        "code", 0, "data", Map.of("items", List.of(), "has_more", false));
                            }
                            if (url.contains("/departments/0?"))
                                return Map.of(
                                        "code",
                                        0,
                                        "data",
                                        Map.of(
                                                "department",
                                                Map.of(
                                                        "name",
                                                        "Root",
                                                        "parent_department_id",
                                                        "ignored")));
                            if (url.contains("/departments/d1?"))
                                return Map.of(
                                        "code",
                                        0,
                                        "data",
                                        Map.of(
                                                "department",
                                                Map.of(
                                                        "name",
                                                        "Child",
                                                        "parent_department_id",
                                                        "0")));
                            throw new IllegalStateException("unexpected url " + url);
                        });
        var source = new DirectorySourceDO();
        source.setId(8L);
        source.setSourceType("FEISHU");
        source.setTenantScope("tenant-a");
        var service = new NativeDirectoryPullService(http);
        var result =
                service.pull(
                        source,
                        Map.of("appId", "app-id", "rootDepartmentId", "0"),
                        "secret");
        assertEquals(1, tokenCalls.get());
        assertEquals(Set.of("u1", "u2", "u3"), result.users().keySet());
        assertEquals(2, result.objects().stream().filter(o -> "ORG".equals(o.getObjectType())).count());
        assertEquals(
                0,
                result.objects().stream()
                        .filter(o -> "u1".equals(o.getExternalId()))
                        .findFirst()
                        .orElseThrow()
                        .getActive());
        assertEquals(
                0,
                result.objects().stream()
                        .filter(o -> "u2".equals(o.getExternalId()))
                        .findFirst()
                        .orElseThrow()
                        .getActive());
        assertEquals(
                1,
                result.objects().stream()
                        .filter(o -> "u3".equals(o.getExternalId()))
                        .findFirst()
                        .orElseThrow()
                        .getActive());
        assertNull(
                result.objects().stream()
                        .filter(o -> "0".equals(o.getExternalId()))
                        .findFirst()
                        .orElseThrow()
                        .getParentExternalId());
        assertEquals(
                "0",
                result.objects().stream()
                        .filter(o -> "d1".equals(o.getExternalId()))
                        .findFirst()
                        .orElseThrow()
                        .getParentExternalId());

        service.pull(source, Map.of("appId", "app-id", "rootDepartmentId", "0"), "secret");
        assertEquals(1, tokenCalls.get());
    }

    @Test
    void feishuRejectsUnsupportedIdTypesAndLoopingOrMissingPageTokens() {
        var http = mock(DirectoryHttpClient.class);
        when(http.request(anyString(), anyString(), any(), anyMap()))
                .thenAnswer(
                        inv -> {
                            String url = inv.getArgument(1);
                            if (url.contains("tenant_access_token"))
                                return Map.of("code", 0, "tenant_access_token", "tenant-token");
                            return Map.of("code", 0, "data", Map.of());
                        });
        var source = new DirectorySourceDO();
        source.setId(9L);
        source.setSourceType("FEISHU");
        source.setTenantScope("tenant-a");
        var service = new NativeDirectoryPullService(http);
        assertThrows(
                RuntimeException.class,
                () ->
                        service.pull(
                                source,
                                Map.of("appId", "app", "userIdType", "open_id"),
                                "secret"));
        assertThrows(
                RuntimeException.class,
                () ->
                        service.pull(
                                source,
                                Map.of("appId", "app", "departmentIdType", "open_department_id"),
                                "secret"));

        var looping = mock(DirectoryHttpClient.class);
        when(looping.request(anyString(), anyString(), any(), anyMap()))
                .thenAnswer(
                        inv -> {
                            String url = inv.getArgument(1);
                            if (url.contains("tenant_access_token"))
                                return Map.of("code", 0, "tenant_access_token", "tenant-token");
                            if (url.contains("/children"))
                                return Map.of(
                                        "code",
                                        0,
                                        "data",
                                        Map.of(
                                                "items",
                                                List.of(),
                                                "has_more",
                                                true,
                                                "page_token",
                                                "dup"));
                            return Map.of(
                                    "code",
                                    0,
                                    "data",
                                    Map.of(
                                            "department",
                                            Map.of("name", "Root"),
                                            "items",
                                            List.of(),
                                            "has_more",
                                            false));
                        });
        assertThrows(
                RuntimeException.class,
                () ->
                        new NativeDirectoryPullService(looping)
                                .pull(source, Map.of("appId", "app"), "secret"));

        var missingToken = mock(DirectoryHttpClient.class);
        when(missingToken.request(anyString(), anyString(), any(), anyMap()))
                .thenAnswer(
                        inv -> {
                            String url = inv.getArgument(1);
                            if (url.contains("tenant_access_token"))
                                return Map.of("code", 0, "tenant_access_token", "tenant-token");
                            if (url.contains("/children"))
                                return Map.of(
                                        "code",
                                        0,
                                        "data",
                                        Map.of("items", List.of(), "has_more", true));
                            return Map.of(
                                    "code",
                                    0,
                                    "data",
                                    Map.of("department", Map.of("name", "Root")));
                        });
        assertThrows(
                RuntimeException.class,
                () ->
                        new NativeDirectoryPullService(missingToken)
                                .pull(source, Map.of("appId", "app"), "secret"));
    }

    @Test
    void limitRejectsOversizedObjectCountOrDepartmentSet() {
        var service = new NativeDirectoryPullService(mock(DirectoryHttpClient.class));
        var hugeObjects =
                new AbstractList<DirectoryObjectDO>() {
                    @Override
                    public DirectoryObjectDO get(int index) {
                        return null;
                    }

                    @Override
                    public int size() {
                        return 200001;
                    }
                };
        var oversized = new DirectoryPullResult(hugeObjects, new ArrayList<>(), new java.util.LinkedHashMap<>());
        assertThrows(
                RuntimeException.class,
                () -> ReflectionTestUtils.invokeMethod(service, "limit", oversized, Set.of()));

        var small = new DirectoryPullResult();
        Set<String> departments = new HashSet<>();
        for (int i = 0; i < 20001; i++) departments.add("d" + i);
        assertThrows(
                RuntimeException.class,
                () -> ReflectionTestUtils.invokeMethod(service, "limit", small, departments));

        assertDoesNotThrow(
                () -> ReflectionTestUtils.invokeMethod(service, "limit", small, Set.of("d1")));
    }

    private static DirectorySourceDO wecomSource(long id) {
        var source = new DirectorySourceDO();
        source.setId(id);
        source.setSourceType("WECOM");
        source.setTenantScope("corp-a");
        return source;
    }
}
