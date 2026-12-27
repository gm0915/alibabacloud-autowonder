package com.aliyun.autowonder.approval;

import com.aliyun.autowonder.auth.filter.AuthFilterConfig;
import com.aliyun.autowonder.common.error.BizException;
import com.aliyun.autowonder.common.error.ErrorCode;
import com.aliyun.autowonder.common.result.Result;
import com.aliyun.autowonder.common.web.GlobalExceptionHandler;
import com.aliyun.autowonder.context.AutoWonderContext;
import com.aliyun.autowonder.filter.BizLoggerFilter;
import com.aliyun.autowonder.log.BizLogProducer;
import com.aliyun.autowonder.log.BizLog;
import com.codahale.metrics.MetricRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.mock.web.MockAsyncContext;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.request.async.WebAsyncTask;

import javax.servlet.AsyncEvent;
import org.mockito.ArgumentCaptor;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class ChiefHttpRequestsTest {
    private ThreadPoolTaskExecutor executor;
    private ChiefHttpRequests requests;
    private ChiefClassificationService classification;
    private DiscussionChiefService chief;
    private MockMvc mvc;
    private BizLogProducer producer;

    @BeforeEach
    void setUp() {
        executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(1);
        executor.setMaxPoolSize(1);
        executor.setQueueCapacity(2);
        executor.setThreadNamePrefix("chief-http-test-");
        executor.initialize();
        requests = new ChiefHttpRequests(executor);
        classification = mock(ChiefClassificationService.class);
        chief = mock(DiscussionChiefService.class);
        BizLoggerFilter logging = new BizLoggerFilter();
        ReflectionTestUtils.setField(logging, "metricRegistry", new MetricRegistry());
        producer = mock(BizLogProducer.class);
        ReflectionTestUtils.setField(logging, "bizLogProducer", producer);
        mvc = MockMvcBuilders.standaloneSetup(
                        new ApprovalController(mock(ApprovalService.class), classification, requests),
                        new DiscussionController(mock(DiscussionService.class), mock(DiscussionAttachmentService.class), chief, requests, mock(DiscussionFiles.class)))
                .setControllerAdvice(new GlobalExceptionHandler())
                .setLocaleResolver(new AuthFilterConfig().localeResolver())
                .addMappedInterceptors(ChiefHttpAsyncConfiguration.responseContextPaths(),
                        new ChiefHttpRequests.ResponseContextInterceptor())
                .addFilters(logging, (request, response, chain) -> {
                    AutoWonderContext.get().setUserId(5L);
                    AutoWonderContext.get().setCurrentWorkspaceId(1L);
                    AutoWonderContext.get().setTraceId("trace-chief");
                    try { chain.doFilter(request, response); }
                    finally { AutoWonderContext.destroy(); }
                }).build();
    }

    @AfterEach
    void tearDown() {
        executor.shutdown();
        AutoWonderContext.destroy();
        LocaleContextHolder.resetLocaleContext();
        MDC.clear();
    }

    private MvcResult start(String language) throws Exception {
        return mvc.perform(post("/api/workitem-approval/classify").param("workitemId", "100")
                        .header("Accept-Language", language)
                        .header(BizLoggerFilter.REQUEST_ID_HEADER, "rid-chief")
                        .with(request -> { request.setAsyncSupported(true); return request; }))
                .andExpect(request().asyncStarted()).andReturn();
    }

    @Test
    void classificationReleasesRequestThreadAndBindsOnlyItsCapturedIdentity() throws Exception {
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicReference<String> thread = new AtomicReference<>();
        when(classification.classify(1L, 100L, 5L)).thenAnswer(invocation -> {
            thread.set(Thread.currentThread().getName());
            assertEquals(5L, AutoWonderContext.get().getUserId());
            assertEquals(1L, AutoWonderContext.get().getCurrentWorkspaceId());
            assertEquals("rid-chief", AutoWonderContext.get().getRequestId());
            assertEquals("trace-chief", AutoWonderContext.get().getTraceId());
            assertNull(AutoWonderContext.get().getWorkspaceAccessLevel());
            assertNull(AutoWonderContext.get().getWorkspaceMember());
            entered.countDown();
            assertTrue(release.await(5, TimeUnit.SECONDS));
            return new ApprovalService.ClassificationView(9L, 1, "SUCCESS", "{}", "digest", "v1", 3L, 1L);
        });
        MvcResult pending = start("en-US");
        try {
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            assertTrue(thread.get().startsWith("chief-http-test-"));
            assertNull(AutoWonderContext.get().getUserId());
        } finally { release.countDown(); }
        mvc.perform(asyncDispatch(pending)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.id").value(9))
                .andExpect(jsonPath("$.request_id").value("rid-chief"))
                .andExpect(jsonPath("$.traceId").value("trace-chief"));
    }

    @Test
    void asyncBusinessFailureKeepsHttpStatusBilingualMessageAndRequestIdentity() throws Exception {
        when(classification.classify(1L, 100L, 5L)).thenThrow(BizException.keyed(ErrorCode.CONFLICT,
                "approval.error.chief_request_timeout", new Object[0], "original timeout diagnostic"));
        MvcResult english = start("en-US");
        MockAsyncContext englishContext = (MockAsyncContext) english.getRequest().getAsyncContext();
        mvc.perform(asyncDispatch(english)).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(ErrorCode.CONFLICT.getCode()))
                .andExpect(jsonPath("$.message").value("The Chief request timed out. Check its status and try again."))
                .andExpect(jsonPath("$.request_id").value("rid-chief"))
                .andExpect(jsonPath("$.traceId").value("trace-chief"));
        englishContext.complete();
        MvcResult chinese = start("zh-CN");
        MockAsyncContext chineseContext = (MockAsyncContext) chinese.getRequest().getAsyncContext();
        mvc.perform(asyncDispatch(chinese)).andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value("Chief 处理超时，请重新检查状态后重试。"));
        chineseContext.complete();
        ArgumentCaptor<BizLog> logs = ArgumentCaptor.forClass(BizLog.class);
        verify(producer, times(2)).send(logs.capture());
        for (BizLog log : logs.getAllValues()) {
            assertEquals(409, log.getHttpStatus());
            assertEquals(Boolean.FALSE, log.getSuccess());
            assertEquals("original timeout diagnostic", log.getErrorMsg());
            assertEquals("rid-chief", log.getRequestId());
        }
        assertNull(executor.submit(() -> { return AutoWonderContext.get().getUserId(); }).get(5, TimeUnit.SECONDS));
        assertNull(executor.submit(() -> { return LocaleContextHolder.getLocaleContext(); }).get(5, TimeUnit.SECONDS));
        assertNull(executor.submit(() -> { return MDC.get(BizLoggerFilter.REQUEST_ID_KEY); }).get(5, TimeUnit.SECONDS));
    }

    @Test
    void discussionAgentRejectionKeepsTheOriginalTraceAndRequestId() throws Exception {
        when(chief.replyAsAgent(1L, 5L, "key-a", 31L, 8L)).thenThrow(BizException.keyed(ErrorCode.CONFLICT,
                "discussion.error.agent_stale", new Object[0], "invalid discussion agent question"));
        MvcResult pending = mvc.perform(post("/api/discussions/key-a/messages/31/agents/8/reply")
                        .header(BizLoggerFilter.REQUEST_ID_HEADER, "rid-agent").header("Accept-Language", "en-US")
                        .with(request -> { request.setAsyncSupported(true); return request; }))
                .andExpect(request().asyncStarted()).andReturn();
        mvc.perform(asyncDispatch(pending)).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(ErrorCode.CONFLICT.getCode()))
                .andExpect(jsonPath("$.message").value("The original message or work item changed. Ask again."))
                .andExpect(jsonPath("$.request_id").value("rid-agent"))
                .andExpect(jsonPath("$.traceId").value("trace-chief"));
    }

    @Test
    void discussionChiefUsesTheSameAsyncWireContract() throws Exception {
        when(chief.ask(1L, 5L, "key-a", "SUMMARY", 31L, false)).thenReturn(Map.of("result", "kept"));
        MvcResult pending = mvc.perform(post("/api/discussions/key-a/chief")
                        .contentType("application/json").content("{\"action\":\"SUMMARY\",\"sourceMessageId\":31}")
                        .header(BizLoggerFilter.REQUEST_ID_HEADER, "rid-summary")
                        .with(request -> { request.setAsyncSupported(true); return request; }))
                .andExpect(request().asyncStarted()).andReturn();
        mvc.perform(asyncDispatch(pending)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.result").value("kept"))
                .andExpect(jsonPath("$.request_id").value("rid-summary"));
        verify(chief).ask(1L, 5L, "key-a", "SUMMARY", 31L, false);
    }

    @Test
    void deferredTaskDoesNotInheritTheSubmittingThreadsLocaleOrAccessDecision() throws Exception {
        AutoWonderContext.get().setUserId(5L);
        AutoWonderContext.get().setCurrentWorkspaceId(1L);
        AutoWonderContext.get().setWorkspaceAccessLevel(com.aliyun.autowonder.access.WorkspaceAccessLevel.ADMIN);
        LocaleContextHolder.setLocale(Locale.ENGLISH, false);
        WebAsyncTask<Result<Boolean>> task = requests.defer(() -> {
            assertNull(LocaleContextHolder.getLocaleContext());
            assertNull(AutoWonderContext.get().getWorkspaceAccessLevel());
            return true;
        });
        Result<?> response = (Result<?>) executor.submit(task.getCallable()).get(5, TimeUnit.SECONDS);
        assertEquals(Boolean.TRUE, response.getData());
        assertNull(executor.submit(() -> { return AutoWonderContext.get().getCurrentWorkspaceId(); }).get(5, TimeUnit.SECONDS));
        assertEquals(com.aliyun.autowonder.access.WorkspaceAccessLevel.ADMIN,
                AutoWonderContext.get().getWorkspaceAccessLevel());
    }

    @Test
    void missingRequestIdentityCannotStartBackgroundWork() {
        assertThrows(BizException.class, () -> requests.defer(() -> "must not run"));
        verifyNoInteractions(classification);
    }

    @Test
    void containerTimeoutUsesNormalLocalizedFailureAdviceAndKeepsRequestId() throws Exception {
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        when(classification.classify(1L, 100L, 5L)).thenAnswer(invocation -> {
            entered.countDown();
            // Model a non-cooperative dependency: a timeout must still return
            // a failure while its eventual result cannot replace the response.
            boolean waiting = true;
            while (waiting) {
                try { release.await(); waiting = false; }
                catch (InterruptedException ignored) { /* released by this test's finally */ }
            }
            return null;
        });
        MvcResult pending = start("en-US");
        MvcResult timeoutResponse;
        try {
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            MockAsyncContext context = (MockAsyncContext) pending.getRequest().getAsyncContext();
            for (var listener : context.getListeners()) listener.onTimeout(new AsyncEvent(context));
            // A container timeout sets WebAsyncManager's result without the
            // Callable.postProcess hook that populates MockMvc's MvcResult.
            assertInstanceOf(BizException.class, org.springframework.web.context.request.async.WebAsyncUtils
                    .getAsyncManager(pending.getRequest()).getConcurrentResult());
            timeoutResponse = mvc.perform(servletContext -> {
                        var request = pending.getRequest();
                        request.setDispatcherType(javax.servlet.DispatcherType.ASYNC);
                        request.setAsyncStarted(false);
                        return request;
                    }).andExpect(status().isConflict())
                    .andExpect(jsonPath("$.message").value("The Chief request timed out. Check its status and try again."))
                    .andExpect(jsonPath("$.request_id").value("rid-chief")).andReturn();
            context.complete();
        } finally { release.countDown(); }
        // The single worker has finished the late model result before this
        // observation; it must not overwrite the timeout response or audit.
        executor.submit(() -> { return Boolean.TRUE; }).get(5, TimeUnit.SECONDS);
        assertEquals(409, timeoutResponse.getResponse().getStatus());
        ArgumentCaptor<BizLog> outcome = ArgumentCaptor.forClass(BizLog.class);
        verify(producer).send(outcome.capture());
        assertEquals(Boolean.FALSE, outcome.getValue().getSuccess());
    }

    @Test
    void productionExecutorHasABoundedQueueAndNeverRunsOverflowOnTheCaller() throws Exception {
        ThreadPoolTaskExecutor bounded = ChiefHttpAsyncConfiguration.newExecutor();
        bounded.initialize();
        CountDownLatch entered = new CountDownLatch(4);
        CountDownLatch release = new CountDownLatch(1);
        Runnable held = () -> {
            entered.countDown();
            try { release.await(); }
            catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
        };
        try {
            for (int i = 0; i < 4; i++) bounded.execute(held);
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            for (int i = 0; i < 32; i++) bounded.execute(held);
            AtomicReference<Thread> overflow = new AtomicReference<>();
            assertThrows(org.springframework.core.task.TaskRejectedException.class,
                    () -> bounded.execute(() -> overflow.set(Thread.currentThread())));
            assertNull(overflow.get());
        } finally {
            release.countDown();
            bounded.shutdown();
        }
    }

    @Test
    void chiefPoolDoesNotReplaceBootsExistingApplicationExecutor() {
        new org.springframework.boot.test.context.runner.ApplicationContextRunner()
                .withConfiguration(org.springframework.boot.autoconfigure.AutoConfigurations.of(
                        org.springframework.boot.autoconfigure.task.TaskExecutionAutoConfiguration.class))
                .withUserConfiguration(ChiefHttpAsyncConfiguration.class)
                .run(context -> {
                    assertTrue(context.containsBean("applicationTaskExecutor"));
                    assertEquals(1, context.getBeanNamesForType(java.util.concurrent.Executor.class).length);
                    assertNotNull(context.getBean(ChiefHttpRequests.class));
                });
    }
}
