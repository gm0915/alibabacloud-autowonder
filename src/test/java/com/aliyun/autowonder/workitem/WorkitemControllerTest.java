package com.aliyun.autowonder.workitem;

import com.aliyun.autowonder.access.WorkspaceAccessLevel;
import com.aliyun.autowonder.common.error.BizException;
import com.aliyun.autowonder.common.error.ErrorCode;
import com.aliyun.autowonder.common.result.PageResult;
import com.aliyun.autowonder.common.web.GlobalExceptionHandler;
import com.aliyun.autowonder.configuration.JacksonConfig;
import com.aliyun.autowonder.context.AutoWonderContext;
import com.aliyun.autowonder.guidance.GuidanceService;
import com.aliyun.autowonder.workitem.dto.CommentInteractionVO;
import com.aliyun.autowonder.workitem.dto.CommentVO;
import com.aliyun.autowonder.workitem.dto.ConfigureDeliveryRequest;
import com.aliyun.autowonder.workitem.dto.TransitionRequest;
import com.aliyun.autowonder.workitem.dto.TimelineItemVO;
import com.aliyun.autowonder.workitem.dto.WorkitemOwningWorkspaceVO;
import com.aliyun.autowonder.workitem.dto.WorkitemVO;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.jackson.JacksonAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.mock.web.MockHttpServletResponse;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.List;
import java.util.ArrayList;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class WorkitemControllerTest {
    @Test
    void timelineWindowUsesBoundedServiceAndAttachesInteractions() {
        WorkitemService service = mock(WorkitemService.class);
        GuidanceService guidance = mock(GuidanceService.class);
        WorkitemController controller = new WorkitemController(service, guidance,
                mock(WorkitemWatcherService.class), mock(WorkitemOwningWorkspaceResolver.class));
        setContext(WorkspaceAccessLevel.READ_ONLY);
        List<TimelineItemVO> window = List.of(new TimelineItemVO());
        when(service.getTimelineWindow(3L, 4)).thenReturn(window);
        var response = new MockHttpServletResponse();
        assertSame(window, controller.timelineWindow(3L, 4, response).getData());
        assertEquals("false", response.getHeader("X-Timeline-Has-More"));
        verify(guidance).attachInteractionStatuses(100L, 3L, window);
        verify(service, never()).getUnifiedTimeline(anyLong());
    }

    @Test
    void timelinePaginationUsesRawLookaheadBeforeNestingReplies() {
        WorkitemService service = mock(WorkitemService.class);
        GuidanceService guidance = mock(GuidanceService.class);
        WorkitemController controller = new WorkitemController(service, guidance,
                mock(WorkitemWatcherService.class), mock(WorkitemOwningWorkspaceResolver.class));
        setContext(WorkspaceAccessLevel.READ_ONLY);
        List<TimelineItemVO> raw = new ArrayList<>();
        for (long id = 0; id < 51; id++) {
            var item = new TimelineItemVO();
            item.setId(id);
            raw.add(item);
        }
        when(service.getTimelineWindow(3L, 0)).thenReturn(raw);
        doAnswer(invocation -> {
            List<TimelineItemVO> items = invocation.getArgument(2);
            assertEquals(50, items.size());
            assertEquals(49L, items.get(49).getId());
            items.subList(0, 5).clear();
            return null;
        }).when(guidance).attachInteractionStatuses(anyLong(), anyLong(), any());
        var response = new MockHttpServletResponse();
        assertEquals(45, controller.timelineWindow(3L, 0, response).getData().size());
        assertEquals("true", response.getHeader("X-Timeline-Has-More"));
    }

    @Test
    void fullFinalTimelinePageHasNoMoreHistory() {
        WorkitemService service = mock(WorkitemService.class);
        WorkitemController controller = new WorkitemController(service, mock(GuidanceService.class),
                mock(WorkitemWatcherService.class), mock(WorkitemOwningWorkspaceResolver.class));
        setContext(WorkspaceAccessLevel.READ_ONLY);
        List<TimelineItemVO> items = new ArrayList<>();
        for (int i = 0; i < 50; i++) items.add(new TimelineItemVO());
        when(service.getTimelineWindow(3L, 1)).thenReturn(items);
        var response = new MockHttpServletResponse();
        assertEquals(50, controller.timelineWindow(3L, 1, response).getData().size());
        assertEquals("false", response.getHeader("X-Timeline-Has-More"));
    }

    private static final long WORKITEM_ID = 55698L;

    @AfterEach
    void tearDown() {
        AutoWonderContext.destroy();
    }

    @Test
    void readsReturnServiceDataWithoutExternalRefresh() {
        WorkitemService workitemService = mock(WorkitemService.class);
        GuidanceService guidanceService = mock(GuidanceService.class);
        WorkitemWatcherService watcherService = mock(WorkitemWatcherService.class);
        WorkitemOwningWorkspaceResolver resolver = mock(WorkitemOwningWorkspaceResolver.class);
        WorkitemController controller =
                new WorkitemController(workitemService, guidanceService, watcherService, resolver);
        setContext(WorkspaceAccessLevel.READ_ONLY);
        WorkitemVO workitem = new WorkitemVO();
        List<CommentVO> comments = List.of(new CommentVO());
        List<TimelineItemVO> timeline = List.of(new TimelineItemVO());
        when(workitemService.get(1L)).thenReturn(workitem);
        when(workitemService.listComments(2L)).thenReturn(comments);
        when(workitemService.getUnifiedTimeline(3L)).thenReturn(timeline);

        assertSame(workitem, controller.get(1L).getData());
        assertSame(comments, controller.listComments(2L).getData());
        assertSame(timeline, controller.unifiedTimeline(3L).getData());

        verify(guidanceService).attachInteractionStatuses(100L, 3L, timeline);
        verifyNoInteractions(resolver);
    }

    @Test
    void tagOptionsReadFromCurrentWorkspace() {
        WorkitemService service = mock(WorkitemService.class);
        WorkitemController controller = new WorkitemController(service, mock(GuidanceService.class),
                mock(WorkitemWatcherService.class), mock(WorkitemOwningWorkspaceResolver.class));
        setContext(WorkspaceAccessLevel.READ_ONLY);
        when(service.listTagOptions(100L)).thenReturn(List.of("发布", "线上"));

        assertEquals(List.of("发布", "线上"), controller.listTagOptions().getData());

        verify(service).listTagOptions(100L);
    }

    @Test
    void transitionForwardsDragSnapshotToServiceGate() {
        WorkitemService service = mock(WorkitemService.class);
        WorkitemController controller = new WorkitemController(service, mock(GuidanceService.class),
                mock(WorkitemWatcherService.class), mock(WorkitemOwningWorkspaceResolver.class));
        setContext(WorkspaceAccessLevel.READ_WRITE);
        var request = new TransitionRequest();
        request.setToNodeId(21L);
        request.setFromNodeId(20L);
        request.setExpectedVersion(3);
        controller.transition(1L, request);
        verify(service).transition(1L, 21L, 100L, 7L, 20L, 3, null);
    }

    @Test
    void transitionBindsOptionalReasonAndForwardsRawText() throws Exception {
        WorkitemService service = mock(WorkitemService.class);
        WorkitemController controller = new WorkitemController(service, mock(GuidanceService.class),
                mock(WorkitemWatcherService.class), mock(WorkitemOwningWorkspaceResolver.class));
        setContext(WorkspaceAccessLevel.READ_WRITE);
        var http = MockMvcBuilders.standaloneSetup(controller).build();
        String reason = "  人工验收通过 \"approved\"\n保留原文  ";
        var request = new TransitionRequest();
        request.setToNodeId(21L);
        request.setFromNodeId(20L);
        request.setExpectedVersion(3);
        request.setReason(reason);

        http.perform(post("/api/workitems/1/transition")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(new ObjectMapper().writeValueAsString(request)))
                .andExpect(status().isOk());
        verify(service).transition(1L, 21L, 100L, 7L, 20L, 3, reason);

        http.perform(post("/api/workitems/2/transition")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"toNodeId\":21}"))
                .andExpect(status().isOk());
        verify(service).transition(2L, 21L, 100L, 7L, null, null, null);
    }

    @Test
    void transitionWithoutTargetDoesNotCallService() {
        WorkitemService service = mock(WorkitemService.class);
        WorkitemController controller = new WorkitemController(service, mock(GuidanceService.class),
                mock(WorkitemWatcherService.class), mock(WorkitemOwningWorkspaceResolver.class));
        setContext(WorkspaceAccessLevel.READ_WRITE);
        var request = new TransitionRequest();
        request.setReason("不能单独记录备注");

        BizException ex = assertThrows(BizException.class, () -> controller.transition(1L, request));
        assertEquals(ErrorCode.ILLEGAL_TRANSITION.getCode(), ex.getCode());
        verifyNoInteractions(service);
    }

    @Test
    void missingWorkitemOwnedByAccessibleWorkspaceAsksToSwitchInsteadOfNotFound() {
        WorkitemService service = mock(WorkitemService.class);
        WorkitemOwningWorkspaceResolver resolver = mock(WorkitemOwningWorkspaceResolver.class);
        WorkitemController controller = new WorkitemController(service, mock(GuidanceService.class),
                mock(WorkitemWatcherService.class), resolver);
        setContext(WorkspaceAccessLevel.READ_ONLY);
        when(service.get(WORKITEM_ID)).thenThrow(new BizException(ErrorCode.WORKITEM_NOT_FOUND));
        when(resolver.resolve(WORKITEM_ID, 7L, 100L)).thenReturn(Optional.of(owning(200L, "项目B")));

        WorkitemInOtherWorkspaceException thrown = assertThrows(WorkitemInOtherWorkspaceException.class,
                () -> controller.get(WORKITEM_ID));

        assertEquals(WORKITEM_ID, thrown.getWorkitemId());
        assertEquals(200L, thrown.getWorkspaceId());
        assertEquals("项目B", thrown.getWorkspaceName());
    }

    @Test
    void missingWorkitemWithoutAccessibleOwningWorkspaceKeepsNotFound() {
        WorkitemService service = mock(WorkitemService.class);
        WorkitemOwningWorkspaceResolver resolver = mock(WorkitemOwningWorkspaceResolver.class);
        WorkitemController controller = new WorkitemController(service, mock(GuidanceService.class),
                mock(WorkitemWatcherService.class), resolver);
        setContext(WorkspaceAccessLevel.READ_ONLY);
        BizException notFound = new BizException(ErrorCode.WORKITEM_NOT_FOUND);
        when(service.get(WORKITEM_ID)).thenThrow(notFound);
        when(resolver.resolve(WORKITEM_ID, 7L, 100L)).thenReturn(Optional.empty());

        BizException thrown = assertThrows(BizException.class, () -> controller.get(WORKITEM_ID));

        assertSame(notFound, thrown);
    }

    @Test
    void readErrorsOtherThanMissingNeverTriggerOwnershipProbing() {
        WorkitemService service = mock(WorkitemService.class);
        WorkitemOwningWorkspaceResolver resolver = mock(WorkitemOwningWorkspaceResolver.class);
        WorkitemController controller = new WorkitemController(service, mock(GuidanceService.class),
                mock(WorkitemWatcherService.class), resolver);
        setContext(WorkspaceAccessLevel.READ_ONLY);
        BizException denied = new BizException(ErrorCode.NO_PERMISSION);
        when(service.get(WORKITEM_ID)).thenThrow(denied);

        BizException thrown = assertThrows(BizException.class, () -> controller.get(WORKITEM_ID));

        assertSame(denied, thrown);
        verify(resolver, never()).resolve(WORKITEM_ID, 7L, 100L);
    }

    private static WorkitemOwningWorkspaceVO owning(long workspaceId, String workspaceName) {
        WorkitemOwningWorkspaceVO owning = new WorkitemOwningWorkspaceVO();
        owning.setWorkspaceId(workspaceId);
        owning.setWorkspaceName(workspaceName);
        return owning;
    }

    @Test
    void listForwardsCreatedTimeBoundsToService() {
        WorkitemService service = mock(WorkitemService.class);
        WorkitemController controller = new WorkitemController(service, mock(GuidanceService.class),
                mock(WorkitemWatcherService.class), mock(WorkitemOwningWorkspaceResolver.class));
        setContext(WorkspaceAccessLevel.READ_ONLY);
        PageResult<WorkitemVO> page = new PageResult<>(List.of(), 0L, 1, 20);
        when(service.list(null, null, null, null, null, false, null, 100L, 7L, null, null, null,
                "2026-10-01T00:00:00.000+08:00", "2026-10-10T00:00:00.000+08:00", null, null, null, false,
                null, null, null, 1, 20)).thenReturn(page);

        assertSame(page, controller.list(null, null, null, null, null, null, false, null, null, null,
                null, null, null,
                "2026-10-01T00:00:00.000+08:00", "2026-10-10T00:00:00.000+08:00", null, null, null, false,
                1, 20).getData());
    }

    @Test
    void listForwardsCreatorIdsToService() {
        WorkitemService service = mock(WorkitemService.class);
        WorkitemController controller = new WorkitemController(service, mock(GuidanceService.class),
                mock(WorkitemWatcherService.class), mock(WorkitemOwningWorkspaceResolver.class));
        setContext(WorkspaceAccessLevel.READ_ONLY);
        PageResult<WorkitemVO> page = new PageResult<>(List.of(), 0L, 1, 20);
        List<Long> creatorIds = List.of(12L, 34L);
        when(service.list(null, null, null, null, null, false, null, 100L, 7L, null, null, null,
                null, null, creatorIds, null, null, false, null, null, null, 1, 20)).thenReturn(page);

        assertSame(page, controller.list(null, null, null, null, null, null, false, null, null, null,
                null, null, null, null, null, creatorIds, null, null, false, 1, 20).getData());

        verify(service).list(null, null, null, null, null, false, null, 100L, 7L, null, null, null,
                null, null, creatorIds, null, null, false, null, null, null, 1, 20);
    }

    @Test
    void listForwardsTagConditionsToService() {
        WorkitemService service = mock(WorkitemService.class);
        WorkitemController controller = new WorkitemController(service, mock(GuidanceService.class),
                mock(WorkitemWatcherService.class), mock(WorkitemOwningWorkspaceResolver.class));
        setContext(WorkspaceAccessLevel.READ_ONLY);
        PageResult<WorkitemVO> page = new PageResult<>(List.of(), 0L, 1, 20);
        String tagConditions = "[{\"op\":\"AND\",\"tags\":[\"前端\"]}]";
        when(service.list(null, null, null, null, null, false, null, 100L, 7L, null, null, null,
                null, null, null, tagConditions, null, false, null, null, null, 1, 20)).thenReturn(page);

        assertSame(page, controller.list(null, null, null, null, null, null, false, null, null, null,
                null, null, null, null, null, null, tagConditions, null, false, 1, 20).getData());

        verify(service).list(null, null, null, null, null, false, null, 100L, 7L, null, null, null,
                null, null, null, tagConditions, null, false, null, null, null, 1, 20);
    }

    @Test
    void listForwardsSquadFilterToService() {
        WorkitemService service = mock(WorkitemService.class);
        WorkitemController controller = new WorkitemController(service, mock(GuidanceService.class),
                mock(WorkitemWatcherService.class), mock(WorkitemOwningWorkspaceResolver.class));
        setContext(WorkspaceAccessLevel.READ_ONLY);
        PageResult<WorkitemVO> page = new PageResult<>(List.of(), 0L, 1, 20);
        when(service.list(null, null, null, null, null, false, null, 100L, 7L, null, null, null,
                null, null, null, null, "11,12", false, null, null, null, 1, 20)).thenReturn(page);

        assertSame(page, controller.list(null, null, null, null, null, null, false, null, null, null,
                null, null, null, null, null, null, null, "11,12", false, 1, 20).getData());

        verify(service).list(null, null, null, null, null, false, null, 100L, 7L, null, null, null,
                null, null, null, null, "11,12", false, null, null, null, 1, 20);
    }

    @Test
    void listForwardsUnassignedSquadToService() {
        WorkitemService service = mock(WorkitemService.class);
        WorkitemController controller = new WorkitemController(service, mock(GuidanceService.class),
                mock(WorkitemWatcherService.class), mock(WorkitemOwningWorkspaceResolver.class));
        setContext(WorkspaceAccessLevel.READ_ONLY);
        PageResult<WorkitemVO> page = new PageResult<>(List.of(), 0L, 1, 20);
        when(service.list(null, null, null, null, null, false, null, 100L, 7L, null, null, null,
                null, null, null, null, null, true, null, null, null, 1, 20)).thenReturn(page);

        assertSame(page, controller.list(null, null, null, null, null, null, false, null, null, null,
                null, null, null, null, null, null, null, null, true, 1, 20).getData());

        verify(service).list(null, null, null, null, null, false, null, 100L, 7L, null, null, null,
                null, null, null, null, null, true, null, null, null, 1, 20);
    }

    @Test
    void listReturnsHttp400WhenSquadFiltersAreMutuallyExclusive() throws Exception {
        WorkitemService service = mock(WorkitemService.class);
        WorkitemController controller = new WorkitemController(service, mock(GuidanceService.class),
                mock(WorkitemWatcherService.class), mock(WorkitemOwningWorkspaceResolver.class));
        setContext(WorkspaceAccessLevel.READ_ONLY);
        when(service.list(any(), any(), any(), any(), any(), anyBoolean(), any(), anyLong(), anyLong(),
                any(), any(), any(), any(), any(), any(), any(), any(), anyBoolean(),
                any(), any(), any(), anyInt(), anyInt()))
                .thenThrow(BizException.keyed(ErrorCode.PARAM_INVALID, "workitem.list.squad_filter.exclusive",
                        null, "unassignedSquad cannot combine with squadIds"));
        MockMvc http = MockMvcBuilders.standaloneSetup(controller)
                .setControllerAdvice(new GlobalExceptionHandler()).build();

        http.perform(get("/api/workitems").param("squadIds", "11").param("unassignedSquad", "true"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.code").value(ErrorCode.PARAM_INVALID.getCode()))
                .andExpect(jsonPath("$.message").isNotEmpty());
    }

    @Test
    void configureDeliveryRejectsAMissingAgentWithoutTouchingTheService() {
        WorkitemService service = mock(WorkitemService.class);
        WorkitemController controller = new WorkitemController(service, mock(GuidanceService.class),
                mock(WorkitemWatcherService.class), mock(WorkitemOwningWorkspaceResolver.class));
        setContext(WorkspaceAccessLevel.READ_WRITE);

        BizException failure = assertThrows(BizException.class,
                () -> controller.configureDelivery(1L, new ConfigureDeliveryRequest()));

        assertEquals(ErrorCode.PARAM_INVALID.getCode(), failure.getCode());
        verifyNoInteractions(service);
    }

    @Test
    void configureDeliveryForwardsTargetsWithCurrentActor() {
        WorkitemService service = mock(WorkitemService.class);
        WorkitemController controller = new WorkitemController(service, mock(GuidanceService.class),
                mock(WorkitemWatcherService.class), mock(WorkitemOwningWorkspaceResolver.class));
        setContext(WorkspaceAccessLevel.READ_WRITE);
        var request = new ConfigureDeliveryRequest();
        request.setAgentId(3L);
        request.setSdlcId(4L);
        request.setSquadId(5L);
        WorkitemVO vo = new WorkitemVO();
        when(service.configureDelivery(1L, 3L, 4L, 5L, 100L, 7L)).thenReturn(vo);

        assertSame(vo, controller.configureDelivery(1L, request).getData());

        verify(service).configureDelivery(1L, 3L, 4L, 5L, 100L, 7L);
    }

    @Test
    void configureDeliveryRequestCarriesOptionalTargets() {
        var request = new ConfigureDeliveryRequest();
        request.setAgentId(3L);
        request.setSdlcId(4L);
        request.setSquadId(5L);

        assertEquals(3L, request.getAgentId());
        assertEquals(4L, request.getSdlcId());
        assertEquals(5L, request.getSquadId());
    }

    @Test
    void unifiedTimelineSerializesInteractionsArrayOnEveryRow() {
        WorkitemService service = mock(WorkitemService.class);
        GuidanceService guidance = mock(GuidanceService.class);
        WorkitemController controller = new WorkitemController(service, guidance,
                mock(WorkitemWatcherService.class), mock(WorkitemOwningWorkspaceResolver.class));
        setContext(WorkspaceAccessLevel.READ_ONLY);
        TimelineItemVO create = new TimelineItemVO();
        create.setId(1L);
        create.setType("system");
        create.setEventType("CREATE");
        TimelineItemVO comment = new TimelineItemVO();
        comment.setId(600L);
        comment.setType("comment");
        CommentInteractionVO interaction = new CommentInteractionVO();
        interaction.setGuidanceId(701L);
        interaction.setStatus("DELIVERED");
        interaction.setTargetAgentId(40013L);
        interaction.setTargetAgentName("AW全栈开发");
        comment.getInteractions().add(interaction);
        when(service.getUnifiedTimeline(3L)).thenReturn(List.of(create, comment));

        var result = controller.unifiedTimeline(3L);

        withAppMapper(mapper -> {
            JsonNode data = mapper.valueToTree(result).path("data");
            assertTrue(data.isArray());
            assertEquals(2, data.size());
            assertInteractionsArray(data.get(0), 0);
            assertInteractionsArray(data.get(1), 1);
            assertEquals(701L, data.get(1).path("interactions").get(0).path("guidanceId").asLong());
        });
    }

    @Test
    void timelineWindowSerializesInteractionsArrayAndEmptyOutOfRangeData() {
        WorkitemService service = mock(WorkitemService.class);
        GuidanceService guidance = mock(GuidanceService.class);
        WorkitemController controller = new WorkitemController(service, guidance,
                mock(WorkitemWatcherService.class), mock(WorkitemOwningWorkspaceResolver.class));
        setContext(WorkspaceAccessLevel.READ_ONLY);
        TimelineItemVO system = new TimelineItemVO();
        system.setId(1L);
        system.setType("system");
        TimelineItemVO comment = new TimelineItemVO();
        comment.setId(600L);
        comment.setType("comment");
        CommentInteractionVO interaction = new CommentInteractionVO();
        interaction.setGuidanceId(701L);
        comment.getInteractions().add(interaction);
        when(service.getTimelineWindow(3L, 0)).thenReturn(List.of(system, comment));
        when(service.getTimelineWindow(3L, 99)).thenReturn(List.of());

        var firstResponse = new MockHttpServletResponse();
        var firstPage = controller.timelineWindow(3L, 0, firstResponse);
        var outOfRangeResponse = new MockHttpServletResponse();
        var outOfRange = controller.timelineWindow(3L, 99, outOfRangeResponse);

        assertEquals("false", firstResponse.getHeader("X-Timeline-Has-More"));
        assertEquals("false", outOfRangeResponse.getHeader("X-Timeline-Has-More"));
        withAppMapper(mapper -> {
            JsonNode firstData = mapper.valueToTree(firstPage).path("data");
            assertEquals(2, firstData.size());
            assertInteractionsArray(firstData.get(0), 0);
            assertInteractionsArray(firstData.get(1), 1);
            JsonNode emptyData = mapper.valueToTree(outOfRange).path("data");
            assertTrue(emptyData.isArray());
            assertEquals(0, emptyData.size());
        });
    }

    @Test
    void emptyUnifiedTimelineSerializesEmptyDataArray() {
        WorkitemService service = mock(WorkitemService.class);
        WorkitemController controller = new WorkitemController(service, mock(GuidanceService.class),
                mock(WorkitemWatcherService.class), mock(WorkitemOwningWorkspaceResolver.class));
        setContext(WorkspaceAccessLevel.READ_ONLY);
        when(service.getUnifiedTimeline(3L)).thenReturn(List.of());

        var result = controller.unifiedTimeline(3L);

        withAppMapper(mapper -> {
            JsonNode data = mapper.valueToTree(result).path("data");
            assertTrue(data.isArray());
            assertEquals(0, data.size());
        });
    }

    @Test
    void interactionArrayAssertionRejectsMissingNullAndNonArrayNodes() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        JsonNode missing = mapper.readTree("{\"id\":1}");
        JsonNode explicitNull = mapper.readTree("{\"id\":1,\"interactions\":null}");
        JsonNode notArray = mapper.readTree("{\"id\":1,\"interactions\":{}}");
        assertThrows(AssertionError.class, () -> assertInteractionsArray(missing, 0));
        assertThrows(AssertionError.class, () -> assertInteractionsArray(explicitNull, 0));
        assertThrows(AssertionError.class, () -> assertInteractionsArray(notArray, 0));
    }

    @Test
    void emptyTimelineWindowReturnsNoMoreHistoryAndEmptyData() {
        WorkitemService service = mock(WorkitemService.class);
        WorkitemController controller = new WorkitemController(service, mock(GuidanceService.class),
                mock(WorkitemWatcherService.class), mock(WorkitemOwningWorkspaceResolver.class));
        setContext(WorkspaceAccessLevel.READ_ONLY);
        when(service.getTimelineWindow(3L, 0)).thenReturn(List.of());

        var response = new MockHttpServletResponse();
        var result = controller.timelineWindow(3L, 0, response);

        assertEquals("false", response.getHeader("X-Timeline-Has-More"));
        withAppMapper(mapper -> {
            JsonNode data = mapper.valueToTree(result).path("data");
            assertTrue(data.isArray());
            assertEquals(0, data.size());
        });
    }

    @Test
    void timelineWindowPageOneKeepsRawLookaheadAndNeverLoadsFullTimeline() {
        WorkitemService service = mock(WorkitemService.class);
        GuidanceService guidance = mock(GuidanceService.class);
        WorkitemController controller = new WorkitemController(service, guidance,
                mock(WorkitemWatcherService.class), mock(WorkitemOwningWorkspaceResolver.class));
        setContext(WorkspaceAccessLevel.READ_ONLY);
        List<TimelineItemVO> raw = new ArrayList<>();
        for (long id = 0; id < 51; id++) {
            var item = new TimelineItemVO();
            item.setId(id);
            raw.add(item);
        }
        when(service.getTimelineWindow(3L, 1)).thenReturn(raw);

        var response = new MockHttpServletResponse();
        var result = controller.timelineWindow(3L, 1, response);

        assertEquals(50, result.getData().size());
        assertEquals(49L, result.getData().get(49).getId());
        assertEquals("true", response.getHeader("X-Timeline-Has-More"));
        verify(service).getTimelineWindow(3L, 1);
        verify(service, never()).getUnifiedTimeline(anyLong());
    }

    private static void withAppMapper(java.util.function.Consumer<ObjectMapper> assertions) {
        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(JacksonAutoConfiguration.class))
                .withUserConfiguration(JacksonConfig.class)
                .run(context -> assertions.accept(context.getBean(ObjectMapper.class)));
    }

    private static void assertInteractionsArray(JsonNode row, int expectedSize) {
        assertNotNull(row, "timeline row missing");
        JsonNode interactions = row.get("interactions");
        assertNotNull(interactions, "interactions field missing");
        assertTrue(interactions.isArray(), "interactions must be an array but was " + interactions);
        assertEquals(expectedSize, interactions.size());
    }

    @Test
    void deliveryProgressSummaryDelegatesToTheLightweightRead() {
        WorkitemService service = mock(WorkitemService.class);
        WorkitemController controller = new WorkitemController(service, mock(GuidanceService.class),
                mock(WorkitemWatcherService.class), mock(WorkitemOwningWorkspaceResolver.class));
        setContext(WorkspaceAccessLevel.READ_ONLY);
        var summary = new com.aliyun.autowonder.workitem.dto.DeliveryProgressSummaryVO();
        summary.setRevision("900:120000:170000");
        summary.setActive(true);
        summary.setClosed(false);
        when(service.getDeliveryProgressSummary(3L, 100L)).thenReturn(summary);

        assertSame(summary, controller.deliveryProgressSummary(3L).getData());

        verify(service).getDeliveryProgressSummary(3L, 100L);
        verify(service, never()).getDeliveryProgress(anyLong(), anyLong());
    }

    private void setContext(WorkspaceAccessLevel accessLevel) {
        AutoWonderContext.get().setCurrentWorkspaceId(100L);
        AutoWonderContext.get().setUserId(7L);
        AutoWonderContext.get().setWorkspaceAccessLevel(accessLevel);
    }
}
