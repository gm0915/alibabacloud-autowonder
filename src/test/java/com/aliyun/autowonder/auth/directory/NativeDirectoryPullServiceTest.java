package com.aliyun.autowonder.auth.directory;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;

class NativeDirectoryPullServiceTest {
    @Test
    void dingConsumesAllPagesAndRetainsEmptyDepartments() {
        DirectoryHttpClient http = mock(DirectoryHttpClient.class);
        when(http.request(eq("GET"), contains("gettoken"), isNull(), anyMap()))
                .thenReturn(Map.of("errcode", 0, "access_token", "test-token"));
        when(http.request(eq("POST"), contains("department/get"), anyMap(), anyMap()))
                .thenReturn(
                        Map.of(
                                "errcode",
                                0,
                                "result",
                                Map.of("dept_id", 1, "name", "Root", "parent_id", 0)));
        when(http.request(eq("POST"), contains("department/listsub"), anyMap(), anyMap()))
                .thenReturn(Map.of("errcode", 0, "result", List.of()));
        when(http.request(eq("POST"), contains("user/list"), anyMap(), anyMap()))
                .thenAnswer(
                        call -> {
                            Map<?, ?> body = call.getArgument(2);
                            long cursor = ((Number) body.get("cursor")).longValue();
                            return Map.of(
                                    "errcode",
                                    0,
                                    "result",
                                    cursor == 0
                                            ? Map.of(
                                                    "list",
                                                    List.of(
                                                            Map.of(
                                                                    "userid",
                                                                    "u1",
                                                                    "name",
                                                                    "One",
                                                                    "dept_id_list",
                                                                    List.of(1))),
                                                    "has_more",
                                                    true,
                                                    "next_cursor",
                                                    5)
                                            : Map.of(
                                                    "list",
                                                    List.of(
                                                            Map.of(
                                                                    "userid",
                                                                    "u2",
                                                                    "name",
                                                                    "Two",
                                                                    "dept_id_list",
                                                                    List.of(1))),
                                                    "has_more",
                                                    false));
                        });
        var source = new DirectorySourceDO();
        source.setSourceType("DINGTALK");
        source.setTenantScope("corp-a");
        var result =
                new NativeDirectoryPullService(http)
                        .pull(source, Map.of("appId", "test-app"), "test-secret");
        assertEquals(Set.of("u1", "u2"), result.users().keySet());
        assertEquals(
                1, result.objects().stream().filter(o -> "ORG".equals(o.getObjectType())).count());
        assertNull(result.objects().getFirst().getParentExternalId());
    }

    @Test
    void wecomUnactivatedEmployeeIsNotMistakenForDeparture() {
        var http = mock(DirectoryHttpClient.class);
        when(http.request(eq("GET"), contains("gettoken"), isNull(), anyMap()))
                .thenReturn(Map.of("errcode", 0, "access_token", "test-token"));
        when(http.request(eq("GET"), contains("department/list"), isNull(), anyMap()))
                .thenReturn(
                        Map.of(
                                "errcode",
                                0,
                                "department",
                                List.of(Map.of("id", 1, "name", "Root", "parentid", 0))));
        when(http.request(eq("GET"), contains("user/list"), isNull(), anyMap()))
                .thenReturn(
                        Map.of(
                                "errcode",
                                0,
                                "userlist",
                                List.of(
                                        Map.of("userid", "new", "name", "New", "status", 4),
                                        Map.of("userid", "left", "name", "Left", "status", 5))));
        var source = new DirectorySourceDO();
        source.setSourceType("WECOM");
        source.setTenantScope("corp-a");
        var result = new NativeDirectoryPullService(http).pull(source, Map.of(), "test-secret");
        assertEquals(
                1,
                result.objects().stream()
                        .filter(o -> "new".equals(o.getExternalId()))
                        .findFirst()
                        .orElseThrow()
                        .getActive());
        assertEquals(
                0,
                result.objects().stream()
                        .filter(o -> "left".equals(o.getExternalId()))
                        .findFirst()
                        .orElseThrow()
                        .getActive());
    }

    @Test
    void upstreamPermissionFailureNeverReturnsPartialSnapshot() {
        var http = mock(DirectoryHttpClient.class);
        when(http.request(anyString(), anyString(), any(), anyMap()))
                .thenReturn(Map.of("errcode", 40014));
        var source = new DirectorySourceDO();
        source.setSourceType("WECOM");
        source.setTenantScope("corp-a");
        assertThrows(
                RuntimeException.class,
                () -> new NativeDirectoryPullService(http).pull(source, Map.of(), "test-secret"));
    }
}
