package com.aliyun.autowonder.mcp;

import com.aliyun.autowonder.auth.filter.AuthFilter;
import com.aliyun.autowonder.common.error.BizException;
import com.aliyun.autowonder.common.error.ErrorCode;
import com.aliyun.autowonder.mcp.dto.McpToolVO;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class WorkitemReaderMcpTest {
    private static final String URL = "/api/mcp/views/workitems";
    private static final String STATUS = "autowonder.get_workitem";
    private static final String COMMENTS = "autowonder.list_workitem_comments";
    private static final String WRITE = "autowonder.add_workitem_comment";
    private static final String EDIT = "autowonder.update_workitem";
    private static final String RETRY = "autowonder.retry_workitem_execution";
    private static final String PROJECTS = "autowonder.list_projects";
    private static final String ITEMS = "autowonder.list_workitems";
    private static final String START = "autowonder.start_workitem_delivery";
    private static final String QUICK_DECISION_GET = "autowonder.get_workitem_quick_decision";
    private static final String QUICK_DECISION_APPLY = "autowonder.apply_workitem_quick_decision";
    private final McpAccessTokenService tokens = mock(McpAccessTokenService.class);
    private final McpToolService tools = mock(McpToolService.class, CALLS_REAL_METHODS);
    private final McpAccessTokenService.Principal reader = new McpAccessTokenService.Principal(
            null, 7L, 1L, null, McpAccessTokenService.CredentialType.LONG_LIVED);
    private final Map<String, Object> schema = Map.of("type", "object", "properties",
            Map.of("id", Map.of("type", "integer"), "sourceType", Map.of("type", "string")));
    private MockMvc mvc;

    @BeforeEach void setUp() {
        when(tokens.authenticate("Bearer fixture", null)).thenReturn(reader);
        var listSchema = Map.<String, Object>of("type", "object", "properties", Map.of(
                "workspaceId", Map.of("type", "integer"), "keyword", Map.of("type", "string"),
                "page", Map.of("type", "integer"), "size", Map.of("type", "integer")));
        doReturn(List.of(new McpToolVO(STATUS, "full status", schema), new McpToolVO(WRITE, "write", schema),
                new McpToolVO(COMMENTS, "full comments", schema), new McpToolVO(EDIT, "edit", schema),
                new McpToolVO(PROJECTS, "full projects", Map.of("type", "object")),
                new McpToolVO(ITEMS, "full list", listSchema)))
                .when(tools).listTools(reader);
        mvc = MockMvcBuilders.standaloneSetup(new McpController(tokens, tools, mock(McpSseService.class)))
                .addFilters(new AuthFilter(null, null, null, null, null)).build();
    }

    @ParameterizedTest
    @ValueSource(strings = {"zh-CN", "en-US"})
    void exposesWorkitemTrackingOnlyInPersonalWorkitemView(String language) throws Exception {
        String prefix = language.equals("en-US") ? "Read the workitem" : "按 ID 查询工单";
        request(URL, "tools/list", "{}", language)
                .andExpect(jsonPath("$.result.tools.length()").value(10))
                .andExpect(jsonPath("$.result.tools[0].name").value(STATUS))
                .andExpect(jsonPath("$.result.tools[0].description").value(org.hamcrest.Matchers.startsWith(prefix)))
                .andExpect(jsonPath("$.result.tools[1].name").value(WRITE))
                .andExpect(jsonPath("$.result.tools[1].description").value(org.hamcrest.Matchers.startsWith(
                        language.equals("en-US") ? "Post a Markdown comment" : "在指定工单上发表")))
                .andExpect(jsonPath("$.result.tools[2].name").value(COMMENTS))
                .andExpect(jsonPath("$.result.tools[2].inputSchema.properties.sourceType").doesNotExist())
                .andExpect(jsonPath("$.result.tools[3].name").value(PROJECTS))
                .andExpect(jsonPath("$.result.tools[3].description").value(org.hamcrest.Matchers.startsWith(
                        language.equals("en-US") ? "List workspaces accessible" : "列出当前用户可访问")))
                .andExpect(jsonPath("$.result.tools[4].name").value(ITEMS))
                .andExpect(jsonPath("$.result.tools[4].description").value(org.hamcrest.Matchers.startsWith(
                        language.equals("en-US") ? "List workitems in a workspace by page" : "分页查询指定工作空间")))
                .andExpect(jsonPath("$.result.tools[5].name").value("autowonder.get_workitem_tracking"))
                .andExpect(jsonPath("$.result.tools[5].inputSchema.required",
                        org.hamcrest.Matchers.hasItems("workspaceId", "id")))
                .andExpect(jsonPath("$.result.tools[6].name").value(RETRY))
                .andExpect(jsonPath("$.result.tools[6].inputSchema.required",
                        org.hamcrest.Matchers.hasItems("workspaceId", "workitemId", "dispatchId")))
                .andExpect(jsonPath("$.result.tools[6].inputSchema.properties.action").doesNotExist())
                .andExpect(jsonPath("$.result.tools[6].inputSchema.properties.force").doesNotExist())
                .andExpect(jsonPath("$.result.tools[6].description").value(org.hamcrest.Matchers.startsWith(
                        language.equals("en-US") ? "Retry a workitem execution" : "重试指定工单执行")))
                .andExpect(jsonPath("$.result.tools[7].name").value(START))
                .andExpect(jsonPath("$.result.tools[7].inputSchema.required",
                        org.hamcrest.Matchers.hasItems("workspaceId", "workitemId", "agentId", "squadId")))
                .andExpect(jsonPath("$.result.tools[7].description").value(org.hamcrest.Matchers.startsWith(
                        language.equals("en-US") ? "Start the first delivery" : "选择小队和数字员工首次启动")))
                .andExpect(jsonPath("$.result.tools[8].name").value(QUICK_DECISION_GET))
                .andExpect(jsonPath("$.result.tools[8].inputSchema.required",
                        org.hamcrest.Matchers.hasItems("workspaceId", "workitemId")))
                .andExpect(jsonPath("$.result.tools[8].description").value(org.hamcrest.Matchers.startsWith(
                        language.equals("en-US") ? "Read or prepare the quick-decision" : "获取或准备工单的快速决策")))
                .andExpect(jsonPath("$.result.tools[9].name").value(QUICK_DECISION_APPLY))
                .andExpect(jsonPath("$.result.tools[9].inputSchema.required",
                        org.hamcrest.Matchers.hasItems("workspaceId", "workitemId", "decisionId", "revision", "action")))
                .andExpect(jsonPath("$.result.tools[9].description").value(org.hamcrest.Matchers.startsWith(
                        language.equals("en-US") ? "Apply a quick decision or quick advance" : "按 get_workitem_quick_decision 返回的")));
        request("/api/mcp", "tools/list", "{}", language)
                .andExpect(jsonPath("$.result.tools.length()").value(6))
                .andExpect(jsonPath("$.result.tools[2].inputSchema.properties.sourceType").exists());
    }

    @Test void routesWorkspaceDiscoveryAndFilteredPagesThroughExistingAuthorization() throws Exception {
        doReturn(List.of(Map.of("id", 9))).when(tools).call(reader, PROJECTS, Map.of());
        var args = Map.<String, Object>of("workspaceId", 9, "keyword", "【Terraform Provider支持度治理】", "page", 2, "size", 200);
        doReturn(List.of(Map.of("id", 5, "title", "【Terraform Provider支持度治理】 RDS/DbProxy")))
                .when(tools).call(reader, ITEMS, args);
        request(URL, "tools/call", "{\"name\":\"" + PROJECTS + "\",\"arguments\":{}}", "en-US")
                .andExpect(jsonPath("$.result.structuredContent.items[0].id").value(9));
        request(URL, "tools/call", "{\"name\":\"" + ITEMS + "\",\"arguments\":{\"workspaceId\":9,\"keyword\":\"【Terraform Provider支持度治理】\",\"page\":2,\"size\":200}}", "zh-CN")
                .andExpect(jsonPath("$.result.structuredContent.items[0].id").value(5));
        doThrow(new BizException(ErrorCode.NO_PERMISSION)).when(tools).call(reader, ITEMS, args);
        request(URL, "tools/call", "{\"name\":\"" + ITEMS + "\",\"arguments\":{\"workspaceId\":9,\"keyword\":\"【Terraform Provider支持度治理】\",\"page\":2,\"size\":200}}", "zh-CN")
                .andExpect(jsonPath("$.error.code").value(-32000));
    }

    @Test void fullEntryAndTaskCredentialsCannotDirectlyCallTrackingTools() {
        var scoped = new McpAccessTokenService.Principal(1L, 7L, -1L,
                com.aliyun.autowonder.access.WorkspaceAccessLevel.ADMIN, McpAccessTokenService.CredentialType.DISPATCH);
        for (String name : List.of("autowonder.get_workitem_tracking",
                RETRY, START, QUICK_DECISION_GET, QUICK_DECISION_APPLY)) {
            org.junit.jupiter.api.Assertions.assertThrows(BizException.class, () -> tools.call(reader, name, Map.of()));
            org.junit.jupiter.api.Assertions.assertThrows(BizException.class, () -> tools.callWorkitemReaderTool(scoped, name, Map.of()));
        }
    }

    @ParameterizedTest @ValueSource(strings = {"zh-CN", "en-US"})
    void exposesReadOnlySquadAndWorkerDiscovery(String language) throws Exception {
        doReturn(List.of(new McpToolVO("autowonder.list_agents", "agents", schema),
                new McpToolVO("autowonder.list_squads", "squads", schema))).when(tools).listTools(reader);
        request(URL, "tools/list", "{}", language)
                .andExpect(jsonPath("$.result.tools[0].name").value("autowonder.list_agents"))
                .andExpect(jsonPath("$.result.tools[0].description").value(org.hamcrest.Matchers.startsWith(
                        language.equals("en-US") ? "List digital workers" : "列出工作空间的数字员工")))
                .andExpect(jsonPath("$.result.tools[1].name").value("autowonder.list_squads"));
    }

    @Test void keepsRestrictedCatalogEmpty() throws Exception {
        doReturn(List.of()).when(tools).listTools(reader);
        request(URL, "tools/list", "{}", "en-US").andExpect(jsonPath("$.result.tools.length()").value(0));
    }

    @Test void rejectsOtherMutationsEvenIfCallerKnowsName() throws Exception {
        request(URL, "tools/call", "{\"name\":\"" + EDIT + "\",\"arguments\":{\"id\":5}}", "en-US")
                .andExpect(jsonPath("$.error.code").value(-32000))
                .andExpect(jsonPath("$.result").doesNotExist());
        verify(tools, never()).call(any(), anyString(), anyMap());
    }

    @Test void readsOriginalCommentsAndNeverSwitchesToScheduledRuns() throws Exception {
        var args = Map.<String, Object>of("id", 5, "workspaceId", 9, "limit", 2, "sourceType", "WORKITEM");
        doReturn(Map.of("items", List.of(Map.of("contentMd", "原文 **comment**")))).when(tools).call(reader, COMMENTS, args);
        request(URL, "tools/call", "{\"name\":\"" + COMMENTS + "\",\"arguments\":{\"workspaceId\":9,\"id\":5,\"limit\":2}}", "en-US")
                .andExpect(jsonPath("$.result.structuredContent.items[0].contentMd").value("原文 **comment**"));
        request(URL, "tools/call", "{\"name\":\"" + COMMENTS + "\",\"arguments\":{\"id\":5,\"sourceType\":\"SCHEDULED_TASK_RUN\"}}", "en-US")
                .andExpect(jsonPath("$.error.code").value(-32000));
        verify(tools, times(1)).call(any(), anyString(), anyMap());
    }

    @Test void preservesCallTimeAuthorization() throws Exception {
        doThrow(new BizException(ErrorCode.NO_PERMISSION)).when(tools).call(reader, STATUS, Map.of("id", 5, "workspaceId", 9));
        request(URL, "tools/call", "{\"name\":\"" + STATUS + "\",\"arguments\":{\"workspaceId\":9,\"id\":5}}", "en-US")
                .andExpect(jsonPath("$.error.code").value(-32000)).andExpect(jsonPath("$.result").doesNotExist());
    }

    @Test void authenticatesDiscoveryAndNotifications() throws Exception {
        when(tokens.authenticate(null, null)).thenThrow(new BizException(ErrorCode.UNAUTHORIZED));
        mvc.perform(post(URL).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/list\"}"))
                .andExpect(jsonPath("$.error.code").value(-32000));
        verify(tools, never()).listTools(any());
        mvc.perform(post(URL).header("Authorization", "Bearer fixture").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}"))
                .andExpect(status().isAccepted());
        verify(tokens).authenticate("Bearer fixture", null);
    }

    private ResultActions request(String path, String method, String params, String language) throws Exception {
        return mvc.perform(post(path).header("Authorization", "Bearer fixture").header("Accept-Language", language)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"" + method + "\",\"params\":" + params + "}"))
                .andExpect(status().isOk());
    }
}
