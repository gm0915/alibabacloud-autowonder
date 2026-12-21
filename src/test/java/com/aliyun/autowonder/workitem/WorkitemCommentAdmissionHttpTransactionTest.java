package com.aliyun.autowonder.workitem;

import com.aliyun.autowonder.access.WorkspaceAccessLevel;
import com.aliyun.autowonder.agent.AgentDO;
import com.aliyun.autowonder.agent.AgentDao;
import com.aliyun.autowonder.approval.ApprovalAdmissionGuard;
import com.aliyun.autowonder.approval.ApprovalService;
import com.aliyun.autowonder.auth.filter.AuthFilterConfig;
import com.aliyun.autowonder.common.error.BizException;
import com.aliyun.autowonder.common.error.ErrorCode;
import com.aliyun.autowonder.common.web.GlobalExceptionHandler;
import com.aliyun.autowonder.context.AutoWonderContext;
import com.aliyun.autowonder.dispatch.AgentSdlcResolver;
import com.aliyun.autowonder.dispatch.DispatchControlTransport;
import com.aliyun.autowonder.dispatch.DispatchDO;
import com.aliyun.autowonder.dispatch.DispatchDao;
import com.aliyun.autowonder.dispatch.DispatchRecoveryService;
import com.aliyun.autowonder.dispatch.DispatchService;
import com.aliyun.autowonder.guidance.GuidanceDO;
import com.aliyun.autowonder.guidance.GuidanceDao;
import com.aliyun.autowonder.guidance.GuidanceService;
import com.aliyun.autowonder.guidance.GuidanceTransport;
import com.aliyun.autowonder.sdlc.SdlcStepDO;
import com.aliyun.autowonder.workitem.dto.CommentVO;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.annotation.AnnotationTransactionAttributeSource;
import org.springframework.transaction.interceptor.TransactionInterceptor;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Real HTTP, service transaction and SQL writes; no test-side catch can commit a failed comment. */
class WorkitemCommentAdmissionHttpTransactionTest {
    private static final String MENTION = "{\"contentMd\":\"@worker new **raw** input\",\"targetAgentIds\":[40013]}";
    private JdbcTemplate jdbc;
    private MockMvc http;
    private ApprovalAdmissionGuard approval;
    private DispatchService dispatches;

    @BeforeEach
    void setUp() {
        var dataSource = new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID()
                + ";MODE=MySQL;DB_CLOSE_DELAY=-1", "sa", "");
        jdbc = new JdbcTemplate(dataSource);
        jdbc.execute("CREATE TABLE workitem_comment(id BIGINT AUTO_INCREMENT PRIMARY KEY, tenant_id BIGINT, "
                + "workitem_id BIGINT, author_type VARCHAR(32), content_md VARCHAR(4000))");
        jdbc.execute("CREATE TABLE workitem_execution_control(tenant_id BIGINT, workitem_id BIGINT, "
                + "closed INT DEFAULT 0, PRIMARY KEY(tenant_id,workitem_id))");
        jdbc.execute("CREATE TABLE guidance(id BIGINT PRIMARY KEY, comment_id BIGINT)");
        jdbc.execute("CREATE TABLE dispatch_write(id BIGINT PRIMARY KEY)");
        jdbc.update("INSERT INTO workitem_execution_control VALUES(100,50,0)");
        var transactions = new DataSourceTransactionManager(dataSource);

        WorkitemService workitems = mock(WorkitemService.class);
        when(workitems.addComment(eq(50L), anyString(), any(), eq(100L), eq(7L))).thenAnswer(call -> {
            String content = call.getArgument(1);
            jdbc.update("INSERT INTO workitem_comment(tenant_id,workitem_id,author_type,content_md) "
                    + "VALUES(100,50,'HUMAN',?)", content);
            var comment = new CommentVO();
            comment.setId(jdbc.queryForObject("SELECT MAX(id) FROM workitem_comment", Long.class));
            comment.setContentMd(content);
            return comment;
        });
        when(workitems.getParticipants(50L, 100L)).thenReturn(List.of());
        WorkitemCommentDao comments = mock(WorkitemCommentDao.class);
        when(comments.findById(eq(100L), anyLong())).thenAnswer(call -> {
            Long commentId = call.getArgument(1);
            return jdbc.query(
                "SELECT id,workitem_id,author_type FROM workitem_comment WHERE tenant_id=100 AND id=?",
                (row, index) -> {
                    WorkitemCommentDO comment = new WorkitemCommentDO();
                    comment.setId(row.getLong("id"));
                    comment.setTenantId(100L);
                    comment.setWorkitemId(row.getLong("workitem_id"));
                    comment.setAuthorType(row.getString("author_type"));
                    return comment;
                }, commentId).stream().findFirst().orElse(null);
        });
        WorkitemDao items = mock(WorkitemDao.class);
        WorkitemDO item = new WorkitemDO(); item.setId(50L); item.setTenantId(100L);
        when(items.findById(50L)).thenReturn(item);
        AgentDao agents = mock(AgentDao.class);
        AgentDO agent = new AgentDO(); agent.setId(40013L); agent.setTenantId(100L);
        agent.setName("worker"); agent.setOnlineVersionId(1L);
        when(agents.findById(40013L)).thenReturn(agent);
        when(agents.listByTenant(100L)).thenReturn(List.of());
        GuidanceDao guidanceRows = mock(GuidanceDao.class);
        doAnswer(call -> {
            GuidanceDO row = call.getArgument(0); row.setId(701L);
            jdbc.update("INSERT INTO guidance VALUES(?,?)", row.getId(), row.getCommentId());
            return null;
        }).when(guidanceRows).insert(any(GuidanceDO.class));
        when(guidanceRows.bindPendingDispatch(anyLong(), anyLong(), anyLong())).thenReturn(1);
        DispatchDao dispatchRows = mock(DispatchDao.class);
        when(dispatchRows.listByWorkitem(100L, 50L)).thenReturn(List.of());
        DispatchRecoveryService recovery = new DispatchRecoveryService(jdbc, transactions, dispatchRows,
                items, mock(DispatchControlTransport.class));
        dispatches = mock(DispatchService.class);
        when(dispatches.enqueueCommentInteraction(anyLong(), anyLong(), anyLong(), any(), anyBoolean(),
                any(), anyLong(), anyLong())).thenAnswer(call -> {
            DispatchDO subject = new DispatchDO(); subject.setTenantId(100L); subject.setWorkitemId(50L);
            recovery.requireOpen(subject);
            jdbc.update("INSERT INTO dispatch_write VALUES(700)");
            DispatchDO dispatch = new DispatchDO(); dispatch.setId(700L);
            return dispatch;
        });
        AgentSdlcResolver flows = mock(AgentSdlcResolver.class);
        when(flows.resolveSdlcId(100L, 40013L)).thenReturn(810L);
        SdlcStepDO step = new SdlcStepDO(); step.setId(811L); step.setTenantId(100L);
        when(flows.firstStep(100L, 810L)).thenReturn(step);
        approval = mock(ApprovalAdmissionGuard.class);
        when(approval.preflight(100L, 50L)).thenReturn(
                new ApprovalService.ExecutionPreflight(false, true, null, null));
        GuidanceService guidance = new GuidanceService(guidanceRows, items, comments, agents, dispatchRows,
                mock(GuidanceTransport.class), workitems, dispatches, flows, mock(ApplicationEventPublisher.class));
        guidance.setRecoveryService(recovery);
        guidance.setExecutionApprovalGuard(approval);
        GuidanceService transactionalGuidance = proxy(guidance, transactions);
        WorkitemController controller = proxy(new WorkitemController(workitems, transactionalGuidance,
                mock(WorkitemWatcherService.class), mock(WorkitemOwningWorkspaceResolver.class)), transactions);
        http = MockMvcBuilders.standaloneSetup(controller).setControllerAdvice(new GlobalExceptionHandler())
                .setLocaleResolver(new AuthFilterConfig().localeResolver()).build();
        AutoWonderContext.get().setCurrentWorkspaceId(100L);
        AutoWonderContext.get().setUserId(7L);
        AutoWonderContext.get().setWorkspaceAccessLevel(WorkspaceAccessLevel.READ_WRITE);
    }

    @AfterEach
    void tearDown() {
        AutoWonderContext.destroy();
        LocaleContextHolder.resetLocaleContext();
    }

    @ParameterizedTest
    @ValueSource(strings = {"zh-CN", "en-US"})
    void closedMentionRollsBackAndKeepsItsOwnBilingual409(String language) throws Exception {
        close();
        expectClosed(language);
        assertWrites(0, 0, 0);
    }

    @ParameterizedTest
    @ValueSource(strings = {"zh-CN", "en-US"})
    void closedDeliveryWinsOverApprovalWarningAndRollsBack(String language) throws Exception {
        close();
        denyApproval();
        expectClosed(language);
        assertWrites(0, 0, 0);
        verify(approval, never()).preflight(100L, 50L);
    }

    @ParameterizedTest
    @ValueSource(strings = {"zh-CN", "en-US"})
    void otherInteractionConflictKeeps409AndRollsBack(String language) throws Exception {
        doThrow(BizException.keyed(ErrorCode.CONFLICT, "dispatch.recovery.interaction", new Object[0],
                "该 Worker 正在处理评论交互，请稍后再试")).when(dispatches).enqueueCommentInteraction(
                anyLong(), anyLong(), anyLong(), any(), anyBoolean(), any(), anyLong(), anyLong());
        http.perform(post("/api/workitems/50/comments").header("Accept-Language", language)
                        .contentType("application/json").content(MENTION))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.code").value("10409"))
                .andExpect(jsonPath("$.message").value(language.equals("en-US")
                        ? "This Worker is processing a comment interaction. Try again later."
                        : "该 Worker 正在处理评论交互，请稍后再试"));
        assertWrites(0, 0, 0);
    }

    @Test
    void closedOrdinaryCommentStillCommitsWithItsIdAndRawContent() throws Exception {
        close();
        denyApproval();
        http.perform(post("/api/workitems/50/comments").contentType("application/json")
                        .content("{\"contentMd\":\"ordinary **原文**\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data.id").isNumber())
                .andExpect(jsonPath("$.data.contentMd").value("ordinary **原文**"));
        assertWrites(1, 0, 0);
        assertEquals("ordinary **原文**", jdbc.queryForObject("SELECT content_md FROM workitem_comment", String.class));
        verify(approval, never()).preflight(100L, 50L);
    }

    @ParameterizedTest
    @ValueSource(strings = {"zh-CN", "en-US"})
    void openApprovalDenialCommitsTheCommentAndReturnsOnlyAnExecutionWarning(String language) throws Exception {
        denyApproval();
        http.perform(post("/api/workitems/50/comments").header("Accept-Language", language)
                        .contentType("application/json").content(MENTION))
                .andExpect(status().isOk()).andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data.id").isNumber())
                .andExpect(jsonPath("$.data.contentMd").value("@worker new **raw** input"))
                .andExpect(jsonPath("$.data.interactionWarnings[0].code").value("10409"))
                .andExpect(jsonPath("$.data.interactionWarnings[0].reason").value("SPEC_CHANGED"))
                .andExpect(jsonPath("$.data.interactionWarnings[0].discussionKey").value("discussion-key"))
                .andExpect(jsonPath("$.data.interactionWarnings[0].message",
                        org.hamcrest.Matchers.startsWith(language.equals("en-US")
                                ? "The comment was saved, but no agent execution was started."
                                : "评论已保存，但未触发数字员工执行。")));
        assertWrites(1, 0, 0);
        assertEquals("@worker new **raw** input", jdbc.queryForObject("SELECT content_md FROM workitem_comment", String.class));
        verify(dispatches, never()).enqueueCommentInteraction(anyLong(), anyLong(), anyLong(), any(), anyBoolean(),
                any(), anyLong(), anyLong());
    }

    private void expectClosed(String language) throws Exception {
        http.perform(post("/api/workitems/50/comments").header("Accept-Language", language)
                        .contentType("application/json").content(MENTION))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.code").value("13024"))
                .andExpect(jsonPath("$.message").value(language.equals("en-US")
                        ? "Comment not sent: delivery for this work item is closed, so the mentioned digital worker cannot start. "
                                + "Reopen delivery and retry, or remove the mention and send a normal comment."
                        : "评论未发送：该工单的交付已关闭，无法启动被 @ 的数字员工。"
                                + "请先重新打开交付后重试，或移除数字员工 @ 后发送普通评论。"));
    }

    private void close() {
        jdbc.update("UPDATE workitem_execution_control SET closed=1 WHERE tenant_id=100 AND workitem_id=50");
    }

    private void denyApproval() {
        when(approval.preflight(100L, 50L)).thenReturn(
                new ApprovalService.ExecutionPreflight(true, false, "SPEC_CHANGED", "discussion-key"));
    }

    private void assertWrites(int comments, int guidance, int dispatch) {
        assertEquals(comments, jdbc.queryForObject("SELECT COUNT(*) FROM workitem_comment", Integer.class));
        assertEquals(guidance, jdbc.queryForObject("SELECT COUNT(*) FROM guidance", Integer.class));
        assertEquals(dispatch, jdbc.queryForObject("SELECT COUNT(*) FROM dispatch_write", Integer.class));
    }

    @SuppressWarnings("unchecked")
    private static <T> T proxy(T target, DataSourceTransactionManager transactions) {
        ProxyFactory proxy = new ProxyFactory(target);
        proxy.setProxyTargetClass(true);
        proxy.addAdvice(new TransactionInterceptor(transactions, new AnnotationTransactionAttributeSource()));
        return (T) proxy.getProxy();
    }
}
