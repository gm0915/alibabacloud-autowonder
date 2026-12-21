package com.aliyun.autowonder.workitem.decision;

import com.aliyun.autowonder.agent.AgentDO;
import com.aliyun.autowonder.agent.AgentDao;
import com.aliyun.autowonder.agent.AgentVersionDO;
import com.aliyun.autowonder.agent.AgentVersionDao;
import com.aliyun.autowonder.artifact.ArtifactDO;
import com.aliyun.autowonder.artifact.ArtifactDao;
import com.aliyun.autowonder.artifact.ArtifactService;
import com.aliyun.autowonder.clarification.ClarificationDO;
import com.aliyun.autowonder.clarification.ClarificationDao;
import com.aliyun.autowonder.dispatch.AgentSdlcResolver;
import com.aliyun.autowonder.dispatch.DispatchDO;
import com.aliyun.autowonder.json.JSONArray;
import com.aliyun.autowonder.json.JSONObject;
import com.aliyun.autowonder.sdlc.SdlcDO;
import com.aliyun.autowonder.sdlc.SdlcDao;
import com.aliyun.autowonder.sdlc.SdlcStepDO;
import com.aliyun.autowonder.sdlc.SdlcStepDao;
import com.aliyun.autowonder.squad.SquadMemberDO;
import com.aliyun.autowonder.squad.SquadMemberDao;
import com.aliyun.autowonder.squad.workflow.SquadWorkflowDO;
import com.aliyun.autowonder.squad.workflow.SquadWorkflowDao;
import com.aliyun.autowonder.statemachine.StatusNodeDO;
import com.aliyun.autowonder.statemachine.StatusNodeDao;
import com.aliyun.autowonder.user.UserDO;
import com.aliyun.autowonder.user.UserDao;
import com.aliyun.autowonder.workitem.WorkitemCommentDO;
import com.aliyun.autowonder.workitem.WorkitemCommentDao;
import com.aliyun.autowonder.workitem.WorkitemDO;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.Date;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class DecisionContextAssemblerTest {

    @Test
    void assemblesCommentsDeliverablesSdlcTeammatesAndFiltersEnglishNarration() {
        WorkitemCommentDao comments = mock(WorkitemCommentDao.class);
        ClarificationDao clarifications = mock(ClarificationDao.class);
        StatusNodeDao nodes = mock(StatusNodeDao.class);
        SdlcDao sdlcs = mock(SdlcDao.class);
        SdlcStepDao steps = mock(SdlcStepDao.class);
        AgentDao agents = mock(AgentDao.class);
        AgentVersionDao agentVersions = mock(AgentVersionDao.class);
        AgentSdlcResolver flows = mock(AgentSdlcResolver.class);
        UserDao users = mock(UserDao.class);
        SquadMemberDao squadMembers = mock(SquadMemberDao.class);
        SquadWorkflowDao squadWorkflows = mock(SquadWorkflowDao.class);
        ArtifactDao artifacts = mock(ArtifactDao.class);
        ArtifactService artifactService = mock(ArtifactService.class);

        DecisionContextAssembler assembler = new DecisionContextAssembler(
                comments, clarifications, nodes, sdlcs, steps, agents, agentVersions, flows,
                users, squadMembers, squadWorkflows, artifacts, artifactService);

        WorkitemDO item = new WorkitemDO();
        item.setId(42783L);
        item.setTenantId(1L);
        item.setTitle("【Terraform Provider支持度治理】ADB/SparkWarehouseBatchSQL/API 资源化率");
        item.setWorkType("STORY");
        item.setContentMd("治理 ADB SparkWarehouseBatchSQL 资源的 CRUDL 接口映射与 Provider 覆盖率。");
        item.setAssigneeType("AGENT");
        item.setAssigneeRef(102L);
        item.setCurrentStepId(202L);
        item.setSdlcId(20L);

        StatusNodeDO statusNode = new StatusNodeDO();
        statusNode.setId(3L);
        statusNode.setCode("DEVELOPING");
        statusNode.setName("开发中");
        statusNode.setCategory("IN_PROGRESS");

        DispatchDO pdDispatch = new DispatchDO();
        pdDispatch.setId(500L);
        pdDispatch.setTenantId(1L);
        pdDispatch.setWorkitemId(42783L);
        pdDispatch.setAgentId(101L);
        pdDispatch.setAgentVersionId(1010L);
        pdDispatch.setSdlcStepId(101L);
        pdDispatch.setStatus("SUCCEEDED");
        pdDispatch.setResultSummary("已完成分诊，确认路线为 cloudspec_then_provider，交 RD 实施。");

        DispatchDO rdDispatch = new DispatchDO();
        rdDispatch.setId(501L);
        rdDispatch.setTenantId(1L);
        rdDispatch.setWorkitemId(42783L);
        rdDispatch.setAgentId(102L);
        rdDispatch.setAgentVersionId(1020L);
        rdDispatch.setSdlcStepId(202L);
        rdDispatch.setStatus("SUCCEEDED");
        rdDispatch.setResultSummary("I'll start by reading the runtime contract and input manifest to understand this step's requirements.Now let me read the task brief, comments, identity, and repo-map context files.");

        // Long comment whose conclusion is past char 600 (previously lost by LEFT(content_md, 600))
        WorkitemCommentDO humanComment = new WorkitemCommentDO();
        humanComment.setId(902L);
        humanComment.setTenantId(1L);
        humanComment.setWorkitemId(42783L);
        humanComment.setAuthorType("HUMAN");
        humanComment.setAuthorRef(77L);
        humanComment.setGmtCreate(new Date(1796260000000L));
        humanComment.setContentMd("背景说明：" + "详细排查内容。".repeat(260) + "\n最终结论：产品方已确认 CancelSparkWarehouseBatchSQL 为公开 API，请 RD 补齐 CloudSpec 映射后提 MR 交 QA 验收。");
        when(comments.listByWorkitem(1L, 42783L)).thenReturn(List.of(humanComment));

        UserDO human = new UserDO();
        human.setId(77L);
        human.setNickname("临竹");
        when(users.findByIdIncludingDeleted(77L)).thenReturn(human);

        ClarificationDO clarification = new ClarificationDO();
        clarification.setTenantId(1L);
        clarification.setWorkitemId(42783L);
        clarification.setContentMd("仅覆盖 SparkWarehouseBatchSQL 的 Submit/Describe/Cancel 生命周期。");
        when(clarifications.findByWorkitem(42783L)).thenReturn(clarification);

        AgentDO pd = agent(101L, 1L, "Terraform PD 数字员工", 1010L);
        AgentDO rd = agent(102L, 1L, "Terraform RD 数字员工", 1020L);
        AgentDO qa = agent(103L, 1L, "Terraform QA 数字员工", 1030L);
        when(agents.findById(101L)).thenReturn(pd);
        when(agents.findById(102L)).thenReturn(rd);
        when(agents.findById(103L)).thenReturn(qa);

        when(agentVersions.findById(1010L)).thenReturn(version(1010L, 1L, 101L, "PD", "Terraform PD", "分诊与路线规划", 10L));
        when(agentVersions.findById(1020L)).thenReturn(version(1020L, 1L, 102L, "RD", "Terraform RD", "按路线实施与自查", 20L));
        when(agentVersions.findById(1030L)).thenReturn(version(1030L, 1L, 103L, "QA", "Terraform QA", "独立评审与验收", 30L));

        SdlcDO rdSdlc = new SdlcDO();
        rdSdlc.setId(20L);
        rdSdlc.setTenantId(1L);
        rdSdlc.setName("Terraform RD 员工处理链路");
        rdSdlc.setDescription("核对任务和环境 → 按路线开发、自查与测试 → 更新 CR/MR 并复核 → 汇报和交接");
        when(sdlcs.findById(20L)).thenReturn(rdSdlc);

        SdlcStepDO step1 = step(201L, 1L, 20L, 1, "核对任务与执行条件", "analysis", "核实对象版本与分支");
        SdlcStepDO step2 = step(202L, 1L, 20L, 2, "实施、候选自查与路线测试", "implementation", "按 provider-resource-dev 与 cloudspec-amp-workflow 实施并完成远程 CI/ACC 门禁");
        step2.setChecklistJson("[\"代码与文档已对齐\",\"远程 CI 与 ACC 已验证\"]");
        SdlcStepDO step3 = step(203L, 1L, 20L, 3, "交付与交接", "handoff", "更新 MR 并交 QA 独立验收");
        when(steps.findById(202L)).thenReturn(step2);
        when(steps.listForExecution(1L, 20L)).thenReturn(List.of(step1, step2, step3));
        when(steps.listBySdlc(10L)).thenReturn(List.of(step(101L, 1L, 10L, 1, "分诊与查证", "analysis", "")));
        when(steps.listBySdlc(20L)).thenReturn(List.of(step1, step2, step3));
        when(steps.listBySdlc(30L)).thenReturn(List.of(step(301L, 1L, 30L, 1, "独立评审与验收", "review", "")));

        SquadMemberDO mPd = squadMember(1L, 9L, 101L);
        SquadMemberDO mRd = squadMember(1L, 9L, 102L);
        SquadMemberDO mQa = squadMember(1L, 9L, 103L);
        when(squadMembers.listByAgent(102L)).thenReturn(List.of(mRd));
        when(squadMembers.listBySquad(9L)).thenReturn(List.of(mPd, mRd, mQa));

        SquadWorkflowDO sw = new SquadWorkflowDO();
        sw.setGraphJson("{\"edges\":[{\"from\":\"PD\",\"to\":\"RD\"},{\"from\":\"RD\",\"to\":\"QA\"}]}");
        when(squadWorkflows.findLatest(1L, 9L)).thenReturn(sw);

        ArtifactDO triageReport = new ArtifactDO();
        triageReport.setId(801L);
        triageReport.setTenantId(1L);
        triageReport.setDispatchId(500L);
        triageReport.setName("deliverables/triage-report.md");
        triageReport.setType("REPORT");
        triageReport.setSize(256L);
        when(artifacts.listByWorkitem(1L, 42783L)).thenReturn(List.of(triageReport));
        ArtifactService.PreviewContent preview = mock(ArtifactService.PreviewContent.class);
        when(preview.getBytes()).thenReturn("# PD Triage Report\nroutePlan: cloudspec_then_provider\nnextNode: execute".getBytes(StandardCharsets.UTF_8));
        when(artifactService.getPreviewContent(801L, 1L)).thenReturn(preview);

        QuickDecisionService.Subject subject = new QuickDecisionService.Subject(
                item, statusNode, List.of(pdDispatch, rdDispatch), null, rdDispatch, "p-1-501-SUCCEEDED-501-SUCCEEDED-i-c902", "PROGRESS", false);

        JSONObject ctx = assembler.buildContext(subject, statusNode, List.of(pdDispatch, rdDispatch), null, null, List.of());

        // Latest status & assignee
        assertEquals("开发中", ctx.getJSONObject("workitem").getJSONObject("status").getString("name"));
        assertEquals("Terraform RD 数字员工", ctx.getJSONObject("workitem").getJSONObject("assignee").getString("name"));
        assertTrue(ctx.getJSONObject("workitem").getString("clarification").contains("Cancel"));

        // Raw English narration filtered from lastResult
        assertNull(ctx.getString("lastResult"));

        // Authored comment preserves tail conclusion even on long comments
        JSONArray commentArr = ctx.getJSONArray("commentsNewestFirst");
        assertEquals(1, commentArr.size());
        assertEquals("临竹", commentArr.getJSONObject(0).getString("authorName"));
        assertTrue(commentArr.getJSONObject(0).getString("content").contains("CancelSparkWarehouseBatchSQL"));

        // Deliverables from predecessor PD dispatch included
        JSONArray delivArr = ctx.getJSONArray("deliverablesNewestFirst");
        assertEquals(1, delivArr.size());
        assertEquals("deliverables/triage-report.md", delivArr.getJSONObject(0).getString("name"));
        assertTrue(delivArr.getJSONObject(0).getString("excerpt").contains("cloudspec_then_provider"));

        // SDLC steps & instructions + real completed progress + squad workflow + digital teammates included
        JSONObject wf = ctx.getJSONObject("workflow");
        assertTrue(wf.getJSONObject("latestExecutionProgress").getBooleanValue("allStepsCompleted"));
        assertTrue(wf.getJSONObject("latestExecutionProgress").getString("summary").contains("全部 3 个步骤"));
        assertEquals("Terraform RD 员工处理链路", wf.getJSONObject("currentSdlc").getString("name"));
        assertEquals(3, wf.getJSONObject("currentSdlc").getJSONArray("steps").size());
        assertEquals("done", wf.getJSONObject("currentSdlc").getJSONArray("steps").getJSONObject(1).getString("lastRunStatus"));
        assertNull(wf.getJSONObject("currentSdlc").getJSONArray("steps").getJSONObject(0).get("id"));
        assertNull(commentArr.getJSONObject(0).get("id"));
        assertTrue(wf.getJSONObject("currentSdlc").getJSONArray("steps").getJSONObject(1).getString("instruction").contains("cloudspec-amp-workflow"));
        assertTrue(wf.getString("squadWorkflowGraph").contains("\"to\":\"QA\""));
        assertEquals(List.of(102L, 101L, 103L), ctx.getJSONArray("allowedTargetAgentIds").toJavaList(Long.class));

        // Clean fallback summary NEVER leaks English runtime narration and accurately reports completed round
        String fallback = assembler.buildFallbackSummary(subject, statusNode);
        assertNotNull(fallback);
        assertFalse(fallback.contains("I'll start by reading"));
        assertTrue(fallback.contains("当前状态：开发中"));
        assertTrue(fallback.contains("本轮步骤已全部完成"));
        assertTrue(fallback.contains("临竹"));
    }

    private static AgentDO agent(long id, long tenantId, String name, long onlineVersionId) {
        AgentDO a = new AgentDO();
        a.setId(id);
        a.setTenantId(tenantId);
        a.setName(name);
        a.setStatus("ONLINE");
        a.setOnlineVersionId(onlineVersionId);
        return a;
    }

    private static AgentVersionDO version(long id, long tenantId, long agentId, String roleCode, String roleName, String resp, long sdlcId) {
        AgentVersionDO v = new AgentVersionDO();
        v.setId(id);
        v.setTenantId(tenantId);
        v.setAgentId(agentId);
        v.setRoleCode(roleCode);
        v.setRoleName(roleName);
        v.setResponsibilities(resp);
        v.setSdlcId(sdlcId);
        return v;
    }

    private static SdlcStepDO step(long id, long tenantId, long sdlcId, int order, String name, String kind, String instruction) {
        SdlcStepDO s = new SdlcStepDO();
        s.setId(id);
        s.setTenantId(tenantId);
        s.setSdlcId(sdlcId);
        s.setStepOrder(order);
        s.setName(name);
        s.setKind(kind);
        s.setInstructionMd(instruction);
        return s;
    }

    private static SquadMemberDO squadMember(long tenantId, long squadId, long agentId) {
        SquadMemberDO m = new SquadMemberDO();
        m.setTenantId(tenantId);
        m.setSquadId(squadId);
        m.setAgentId(agentId);
        return m;
    }

    @Test
    void isDeliverableReportFiltersNoiseAndUnsupportedArtifacts() {
        ArtifactDO a = new ArtifactDO();
        a.setTenantId(1L);
        assertFalse(DecisionContextAssembler.isDeliverableReport(null));
        assertFalse(DecisionContextAssembler.isDeliverableReport(a));
        a.setName(" ");
        assertFalse(DecisionContextAssembler.isDeliverableReport(a));
        a.setName("observability/log.md");
        assertEquals(false, DecisionContextAssembler.isDeliverableReport(a));
        a.setName("x/observability/log.md");
        assertFalse(DecisionContextAssembler.isDeliverableReport(a));
        a.setName("artifacts/attempts/1/report.md");
        assertFalse(DecisionContextAssembler.isDeliverableReport(a));
        a.setName("learning_delta/evolution.md");
        assertFalse(DecisionContextAssembler.isDeliverableReport(a));
        a.setName("result/out.md");
        assertFalse(DecisionContextAssembler.isDeliverableReport(a));
        a.setName("deliverables/runtime-source-revision.json");
        assertFalse(DecisionContextAssembler.isDeliverableReport(a));
        a.setName("deliverables/report.md");
        a.setSize(0L);
        assertFalse(DecisionContextAssembler.isDeliverableReport(a));
        a.setSize(300L * 1024L);
        assertFalse(DecisionContextAssembler.isDeliverableReport(a));
        a.setSize(10L);
        assertTrue(DecisionContextAssembler.isDeliverableReport(a));
        a.setName("deliverables/report.json");
        assertFalse(DecisionContextAssembler.isDeliverableReport(a));
        a.setName("handoff/summary.txt");
        assertTrue(DecisionContextAssembler.isDeliverableReport(a));
        a.setName("notes.md");
        a.setType("REPORT");
        assertTrue(DecisionContextAssembler.isDeliverableReport(a));
        a.setType("CONCLUSION");
        assertTrue(DecisionContextAssembler.isDeliverableReport(a));
        a.setType("OTHER");
        assertFalse(DecisionContextAssembler.isDeliverableReport(a));
        a.setName("handoff/no-extension");
        a.setType("REPORT");
        assertFalse(DecisionContextAssembler.isDeliverableReport(a));
    }

    @Test
    void minimalConstructorCoversFallbackCommentsAndRequestContextBranches() {
        WorkitemCommentDao comments = mock(WorkitemCommentDao.class);
        StatusNodeDao nodes = mock(StatusNodeDao.class);
        SdlcStepDao steps = mock(SdlcStepDao.class);
        AgentDao agents = mock(AgentDao.class);
        AgentSdlcResolver flows = mock(AgentSdlcResolver.class);
        DecisionContextAssembler assembler = new DecisionContextAssembler(comments, nodes, steps, agents, flows);

        when(comments.latestCommentId(1L, 1L)).thenReturn(0L);
        when(comments.listByWorkitem(1L, 1L)).thenReturn(null);
        assertNull(assembler.latestCommentId(1L, 1L));
        when(comments.listByWorkitem(1L, 1L)).thenReturn(List.of());
        assertNull(assembler.latestCommentId(1L, 1L));
        WorkitemCommentDO zero = new WorkitemCommentDO();
        zero.setId(0L);
        when(comments.listByWorkitem(1L, 1L)).thenReturn(List.of(zero));
        assertNull(assembler.latestCommentId(1L, 1L));
        zero.setId(9L);
        assertEquals(9L, assembler.latestCommentId(1L, 1L));
        when(comments.latestCommentId(1L, 1L)).thenReturn(12L);
        assertEquals(12L, assembler.latestCommentId(1L, 1L));

        WorkitemDO w = new WorkitemDO();
        w.setId(1L); w.setTenantId(1L); w.setTitle("Minimal"); w.setWorkType("REQ");
        w.setContentMd("description"); w.setTags("[\"p\"]"); w.setPriority(2);
        w.setAssigneeType("HUMAN"); w.setAssigneeRef(77L); w.setCurrentStepId(55L);
        var previous = new DecisionSuggestions.Draft(7, 1, 1, "k", 1, UUID.randomUUID(), 4L, "prompt", "old question",
                List.of(new DecisionSuggestions.Option("A", "do", "fast", null, 4L, "A", "AGENT")), "READY", "AUTO_AGENT", true, 0, null);
        var previousEmpty = new DecisionSuggestions.Draft(7, 1, 1, "k", 1, UUID.randomUUID(), 4L, "prompt", "old question",
                List.of(), "QUEUED");
        var body = new JSONObject()
                .fluentPut("message", "Please decide")
                .fluentPut("schema", new JSONObject().fluentPut("type", "object"))
                .fluentPut("context", "evidence context");
        var request = new com.aliyun.autowonder.dispatch.DispatchRequestService.Request(
                3L, 10L, "INPUT", "k", body, "PENDING", null, null, null, false, null, null);
        var fallbackOption = new DecisionSuggestions.Option("Fallback", "std", "safe", null, null, null, "AGENT");

        when(comments.listByWorkitem(1L, 1L)).thenReturn(null);
        when(comments.latestDecisionContext(1L, 1L)).thenReturn(List.of("legacy line", " ", "second"));
        when(steps.findById(55L)).thenReturn(null);
        when(flows.resolveSdlcId(1L, 999L)).thenReturn(null);
        QuickDecisionService.Subject requestSubject = new QuickDecisionService.Subject(w, null, List.of(), request, null, "k", "INPUT", false);
        JSONObject ctx = assembler.buildContext(requestSubject, null, null, previous, "followup", List.of(fallbackOption));
        assertNotNull(ctx);
        assertEquals("old question", ctx.getString("previousQuestion"));
        assertEquals("followup", ctx.getString("humanQuestion"));
        assertEquals("Please decide", ctx.getString("request"));
        assertNotNull(ctx.get("schema"));
        assertEquals("evidence context", ctx.getString("evidence"));
        assertTrue(ctx.getJSONArray("commentsNewestFirst").size() >= 1);
        assertNotNull(ctx.getJSONObject("workflow"));

        QuickDecisionService.Subject emptyProgress = new QuickDecisionService.Subject(w, null, List.of(), null, null, "k", "PROGRESS", false);
        JSONObject ctx2 = assembler.buildContext(emptyProgress, null, List.of(), previousEmpty, null, List.of(fallbackOption));
        assertNotNull(ctx2.get("previousOptions"));

        // Fallback summary with request message and clipped content.
        assertEquals("Please decide", assembler.buildFallbackSummary(requestSubject, null));

        WorkitemCommentDO noise = new WorkitemCommentDO();
        noise.setId(1L); noise.setTenantId(1L); noise.setAuthorType("SYSTEM"); noise.setAuthorRef(null);
        noise.setContentMd("I'll start by reading the runtime contract and input manifest to understand this step's requirements.");
        WorkitemCommentDO foreign = new WorkitemCommentDO();
        foreign.setTenantId(2L); foreign.setContentMd("foreign");
        WorkitemCommentDO blank = new WorkitemCommentDO();
        blank.setTenantId(1L); blank.setContentMd(" ");
        WorkitemCommentDO humanComment = new WorkitemCommentDO();
        humanComment.setId(2L); humanComment.setTenantId(1L); humanComment.setAuthorType("HUMAN");
        humanComment.setAuthorRef(77L); humanComment.setContentMd("Final conclusion");
        when(comments.listByWorkitem(1L, 1L)).thenReturn(java.util.Arrays.asList(null, foreign, blank, noise, humanComment));
        when(comments.latestCommentId(1L, 1L)).thenReturn(2L);

        WorkitemDO wHuman = new WorkitemDO();
        wHuman.setId(1L); wHuman.setTenantId(1L); wHuman.setTitle("Fallback"); wHuman.setWorkType("REQ");
        wHuman.setAssigneeType("AGENT"); wHuman.setAssigneeRef(null);
        DispatchDO failed = new DispatchDO();
        failed.setId(8L); failed.setTenantId(1L); failed.setWorkitemId(1L); failed.setAgentId(5L);
        failed.setStatus("FAILED"); failed.setSdlcStepId(55L); failed.setError("bad failure"); failed.setResultSummary("done");
        when(agents.findById(5L)).thenReturn(null);
        when(steps.listForExecution(1L, 20L)).thenReturn(null);
        when(steps.listBySdlc(20L)).thenReturn(List.of());
        QuickDecisionService.Subject failedSubject = new QuickDecisionService.Subject(
                wHuman, null, List.of(failed), null, failed, "k", "HANDOFF", false);
        String failedSummary = assembler.buildFallbackSummary(failedSubject, null);
        assertTrue(failedSummary.contains("异常信息：bad failure"));
        assertTrue(failedSummary.contains("最新评论"));

        failed.setStatus("SUCCEEDED");
        failed.setError(null);
        String succeededSummary = assembler.buildFallbackSummary(failedSubject, null);
        assertTrue(succeededSummary.contains("本轮步骤已全部完成"));
        assertTrue(succeededSummary.contains("done"));
    }

    @Test
    void fullConstructorCoversWorkflowDeliverablesAndAuthorVariants() {
        WorkitemCommentDao comments = mock(WorkitemCommentDao.class);
        ClarificationDao clarifications = mock(ClarificationDao.class);
        StatusNodeDao nodes = mock(StatusNodeDao.class);
        SdlcDao sdlcs = mock(SdlcDao.class);
        SdlcStepDao steps = mock(SdlcStepDao.class);
        AgentDao agents = mock(AgentDao.class);
        AgentVersionDao agentVersions = mock(AgentVersionDao.class);
        AgentSdlcResolver flows = mock(AgentSdlcResolver.class);
        UserDao users = mock(UserDao.class);
        SquadMemberDao squadMembers = mock(SquadMemberDao.class);
        SquadWorkflowDao squadWorkflows = mock(SquadWorkflowDao.class);
        ArtifactDao artifacts = mock(ArtifactDao.class);
        ArtifactService artifactService = mock(ArtifactService.class);
        DecisionContextAssembler assembler = new DecisionContextAssembler(
                comments, clarifications, nodes, sdlcs, steps, agents, agentVersions, flows,
                users, squadMembers, squadWorkflows, artifacts, artifactService);

        WorkitemDO item = new WorkitemDO();
        item.setId(9L); item.setTenantId(1L); item.setTitle("Full"); item.setWorkType("BUG");
        item.setAssigneeType("AGENT"); item.setAssigneeRef(102L); item.setCurrentStepId(202L); item.setSdlcId(20L);

        AgentDO worker = agent(102L, 1L, "Worker", 1020L);
        AgentDO mate = agent(103L, 1L, "Mate", 1030L);
        AgentDO offlineMate = agent(104L, 1L, "Offline", 1040L);
        offlineMate.setStatus("OFFLINE");
        when(agents.findById(102L)).thenReturn(worker);
        when(agents.findById(103L)).thenReturn(mate);
        when(agents.findById(104L)).thenReturn(offlineMate);
        when(agents.findById(77L)).thenReturn(null);
        when(agents.listByTenant(1L)).thenReturn(List.of(worker, mate, offlineMate));
        when(agentVersions.findById(1020L)).thenReturn(version(1020L, 1L, 102L, "RD", "Worker Role", "resp", 20L));
        AgentVersionDO mateVersion = version(1030L, 1L, 103L, null, null, "mate-resp", 21L);
        mateVersion.setBusinessBackground("bg");
        when(agentVersions.findById(1030L)).thenReturn(mateVersion);
        SdlcDO sdlc = new SdlcDO();
        sdlc.setId(20L); sdlc.setTenantId(1L); sdlc.setName("Sdlc"); sdlc.setDescription("desc");
        when(sdlcs.findById(20L)).thenReturn(sdlc);
        SdlcDO mateSdlc = new SdlcDO();
        mateSdlc.setId(21L); mateSdlc.setTenantId(1L); mateSdlc.setName("Mate Sdlc");
        when(sdlcs.findById(21L)).thenReturn(mateSdlc);

        SdlcStepDO step1 = step(202L, 1L, 20L, 1, "Step One", "analysis", "instruction");
        step1.setChecklistJson("[\"a\",\" \",null,\"b\"]");
        SdlcStepDO step2 = step(203L, 1L, 20L, 2, "Step Two", null, "  ");
        SdlcStepDO badChecklist = step(204L, 1L, 20L, 3, "Step Three", "impl", "x".repeat(3000));
        badChecklist.setChecklistJson("{bad");
        SdlcStepDO nullOrder = step(205L, 1L, 20L, 4, "Step Four", "impl", "");
        nullOrder.setStepOrder(null);
        SdlcStepDO foreignStep = step(206L, 2L, 20L, 4, "Foreign", "impl", "");
        SdlcStepDO nullStep = null;
        when(steps.findById(202L)).thenReturn(step1);
        when(steps.listForExecution(1L, 20L)).thenReturn(java.util.Arrays.asList(step1, step2, badChecklist, nullOrder, foreignStep, nullStep));
        when(steps.listBySdlc(21L)).thenReturn(List.of(step2));
        when(steps.listBySdlc(20L)).thenReturn(List.of(step1, step2));

        var reqBody = new JSONObject().fluentPut("message", "input msg")
                .fluentPut("schema", new JSONObject().fluentPut("type", "object"))
                .fluentPut("context", "ctx");
        var pendingRequest = new com.aliyun.autowonder.dispatch.DispatchRequestService.Request(
                33L, 500L, "INPUT", "k", reqBody, "PENDING", null, null, null, false, null, null);
        DispatchDO source = new DispatchDO();
        source.setId(500L); source.setTenantId(1L); source.setWorkitemId(9L); source.setAgentId(102L);
        source.setAgentVersionId(null); source.setSdlcStepId(202L); source.setStatus("FAILED");
        source.setAttempt(2); source.setResumeMode("RESUME"); source.setGmtCreate(new Date());
        source.setGmtModified(new Date()); source.setError("boom"); source.setResultSummary("summary");
        DispatchDO bare = new DispatchDO();
        bare.setId(null); bare.setStatus("RUNNING");

        WorkitemCommentDO agentAuthor = new WorkitemCommentDO();
        agentAuthor.setTenantId(1L); agentAuthor.setAuthorType("AGENT"); agentAuthor.setAuthorRef(999L);
        agentAuthor.setContentMd("agent comment"); agentAuthor.setGmtCreate(new Date());
        WorkitemCommentDO extAuthor = new WorkitemCommentDO();
        extAuthor.setTenantId(1L); extAuthor.setAuthorType("EXTERNAL"); extAuthor.setAuthorRef(null);
        extAuthor.setContentMd("external comment");
        WorkitemCommentDO sysAuthor = new WorkitemCommentDO();
        sysAuthor.setTenantId(1L); sysAuthor.setAuthorType("SYSTEM"); sysAuthor.setContentMd("system comment");
        WorkitemCommentDO customAuthor = new WorkitemCommentDO();
        customAuthor.setTenantId(1L); customAuthor.setAuthorType("CUSTOM"); customAuthor.setContentMd("custom comment");
        WorkitemCommentDO nullAuthor = new WorkitemCommentDO();
        nullAuthor.setTenantId(1L); nullAuthor.setAuthorType(null); nullAuthor.setContentMd("null author");
        when(comments.listByWorkitem(1L, 9L)).thenReturn(List.of(agentAuthor, extAuthor, sysAuthor, customAuthor, nullAuthor));
        when(users.findByIdIncludingDeleted(77L)).thenReturn(null);
        when(users.findById(77L)).thenReturn(null);

        ClarificationDO clarification = new ClarificationDO();
        clarification.setTenantId(1L); clarification.setWorkitemId(9L); clarification.setContentMd("clarified");
        when(clarifications.findByWorkitem(9L)).thenReturn(clarification);

        ArtifactDO noiseArtifact = new ArtifactDO();
        noiseArtifact.setId(1L); noiseArtifact.setTenantId(1L); noiseArtifact.setName("observability/x.md"); noiseArtifact.setSize(10L);
        ArtifactDO report = new ArtifactDO();
        report.setId(2L); report.setTenantId(1L); report.setName("deliverables/report.md"); report.setType("REPORT");
        report.setSize(10L); report.setGmtCreate(new Date());
        ArtifactDO dupReport = new ArtifactDO();
        dupReport.setId(3L); dupReport.setTenantId(1L); dupReport.setName("deliverables/report.md"); dupReport.setType("REPORT"); dupReport.setSize(10L);
        ArtifactDO nullPreview = new ArtifactDO();
        nullPreview.setId(4L); nullPreview.setTenantId(1L); nullPreview.setName("handoff/a.md"); nullPreview.setType("REPORT"); nullPreview.setSize(10L);
        ArtifactDO blankPreview = new ArtifactDO();
        blankPreview.setId(5L); blankPreview.setTenantId(1L); blankPreview.setName("deliverables/b.md"); nullPreview.setType("REPORT"); blankPreview.setSize(10L);
        ArtifactDO errorPreview = new ArtifactDO();
        errorPreview.setId(6L); errorPreview.setTenantId(1L); errorPreview.setName("deliverables/c.txt"); errorPreview.setType("REPORT"); errorPreview.setSize(10L);
        ArtifactDO foreignArtifact = new ArtifactDO();
        foreignArtifact.setId(7L); foreignArtifact.setTenantId(2L); foreignArtifact.setName("deliverables/x.md"); foreignArtifact.setSize(10L);
        when(artifacts.listByWorkitem(1L, 9L)).thenReturn(java.util.Arrays.asList(null, noiseArtifact, report, dupReport, nullPreview, blankPreview, errorPreview, foreignArtifact));
        ArtifactService.PreviewContent good = mock(ArtifactService.PreviewContent.class);
        when(good.getBytes()).thenReturn("# report excerpt".getBytes(StandardCharsets.UTF_8));
        when(artifactService.getPreviewContent(2L, 1L)).thenReturn(good);
        when(artifactService.getPreviewContent(3L, 1L)).thenReturn(good);
        when(artifactService.getPreviewContent(4L, 1L)).thenReturn(null);
        ArtifactService.PreviewContent blank = mock(ArtifactService.PreviewContent.class);
        when(blank.getBytes()).thenReturn(new byte[0]);
        when(artifactService.getPreviewContent(5L, 1L)).thenReturn(blank);
        when(artifactService.getPreviewContent(6L, 1L)).thenThrow(new RuntimeException("preview failed"));

        SquadMemberDO nullSquadMember = new SquadMemberDO();
        nullSquadMember.setTenantId(1L);
        nullSquadMember.setAgentId(103L);
        when(squadMembers.listByAgent(102L)).thenReturn(java.util.Arrays.asList(null, squadMember(2L, 9L, 103L), nullSquadMember, squadMember(1L, 9L, 103L)));
        SquadWorkflowDO sw = new SquadWorkflowDO();
        sw.setGraphJson("{\"edges\":[]}");
        when(squadWorkflows.findLatest(1L, 9L)).thenReturn(sw);
        SquadMemberDO nullAgentMember = new SquadMemberDO();
        nullAgentMember.setTenantId(1L);
        nullAgentMember.setSquadId(9L);
        when(squadMembers.listBySquad(9L)).thenReturn(java.util.Arrays.asList(null, squadMember(2L, 9L, 103L), nullAgentMember, squadMember(1L, 9L, 103L), squadMember(1L, 9L, 104L), squadMember(1L, 9L, 105L)));

        QuickDecisionService.Subject subject = new QuickDecisionService.Subject(
                item, null, java.util.Arrays.asList(source, bare, null), pendingRequest, source, "k", "INPUT", false);
        JSONObject ctx = assembler.buildContext(subject, null, java.util.Arrays.asList(source, bare, null), null, null, List.of());
        assertNotNull(ctx.getJSONObject("workflow"));
        assertNotNull(ctx.getJSONArray("deliverablesNewestFirst"));
        assertEquals(1, ctx.getJSONArray("deliverablesNewestFirst").size());
        assertEquals(5, ctx.getJSONArray("commentsNewestFirst").size());

        String fallback = assembler.buildFallbackSummary(subject, null);
        assertNotNull(fallback);

        // Deliverable lookup error is tolerated.
        when(artifacts.listByWorkitem(1L, 9L)).thenThrow(new RuntimeException("db down"));
        JSONObject ctx2 = assembler.buildContext(subject, null, List.of(), null, null, List.of());
        assertNull(ctx2.get("deliverablesNewestFirst"));
    }

    @Test
    void contextCoversClarificationCommentLimitsLegacyAndDeliverableFallbacks() {
        WorkitemCommentDao comments = mock(WorkitemCommentDao.class);
        ClarificationDao clarifications = mock(ClarificationDao.class);
        StatusNodeDao nodes = mock(StatusNodeDao.class);
        SdlcDao sdlcs = mock(SdlcDao.class);
        SdlcStepDao steps = mock(SdlcStepDao.class);
        AgentDao agents = mock(AgentDao.class);
        AgentVersionDao agentVersions = mock(AgentVersionDao.class);
        AgentSdlcResolver flows = mock(AgentSdlcResolver.class);
        UserDao users = mock(UserDao.class);
        SquadMemberDao squadMembers = mock(SquadMemberDao.class);
        SquadWorkflowDao squadWorkflows = mock(SquadWorkflowDao.class);
        ArtifactDao artifacts = mock(ArtifactDao.class);
        ArtifactService artifactService = mock(ArtifactService.class);
        DecisionContextAssembler assembler = new DecisionContextAssembler(
                comments, clarifications, nodes, sdlcs, steps, agents, agentVersions, flows,
                users, squadMembers, squadWorkflows, artifacts, artifactService);

        WorkitemDO item = new WorkitemDO();
        item.setId(11L); item.setTenantId(1L); item.setTitle("Edge"); item.setWorkType(null);
        item.setPriority(null); item.setTags(" "); item.setAssigneeType("HUMAN"); item.setAssigneeRef(77L);

        StatusNodeDO statusNode = new StatusNodeDO();
        statusNode.setId(1L); statusNode.setCode("DEV"); statusNode.setName("Developing"); statusNode.setCategory("IN_PROGRESS");

        when(comments.listByWorkitem(1L, 11L)).thenReturn(List.of());
        when(comments.latestDecisionContext(1L, 11L)).thenReturn(null);
        when(clarifications.findByWorkitem(11L)).thenReturn(null);
        when(artifacts.listByWorkitem(1L, 11L)).thenReturn(null);
        when(users.findByIdIncludingDeleted(77L)).thenReturn(null);
        when(users.findById(77L)).thenReturn(null);
        QuickDecisionService.Subject subject = new QuickDecisionService.Subject(
                item, statusNode, List.of(), null, null, "k", "PROGRESS", false);
        JSONObject ctxNull = assembler.buildContext(subject, statusNode, List.of(), null, null, List.of());
        assertEquals("Developing", ctxNull.getJSONObject("workitem").getJSONObject("status").getString("name"));
        assertNull(ctxNull.get("commentsNewestFirst") == null ? null : null);
        assertEquals(0, ctxNull.getJSONArray("commentsNewestFirst").size());

        when(comments.latestDecisionContext(1L, 11L)).thenReturn(List.of());
        JSONObject ctxEmpty = assembler.buildContext(subject, statusNode, List.of(), null, null, List.of());
        assertEquals(0, ctxEmpty.getJSONArray("commentsNewestFirst").size());

        var foreignClar = new ClarificationDO();
        foreignClar.setTenantId(2L); foreignClar.setWorkitemId(11L); foreignClar.setContentMd("foreign");
        when(clarifications.findByWorkitem(11L)).thenReturn(foreignClar);
        JSONObject ctxForeign = assembler.buildContext(subject, statusNode, List.of(), null, null, List.of());
        assertNull(ctxForeign.getJSONObject("workitem").get("clarification"));
        var blankClar = new ClarificationDO();
        blankClar.setTenantId(1L); blankClar.setWorkitemId(11L); blankClar.setContentMd(" ");
        when(clarifications.findByWorkitem(11L)).thenReturn(blankClar);
        JSONObject ctxBlank = assembler.buildContext(subject, statusNode, List.of(), null, null, List.of());
        assertNull(ctxBlank.getJSONObject("workitem").get("clarification"));

        List<WorkitemCommentDO> many = new java.util.ArrayList<>();
        for (int i = 0; i < 12; i++) {
            WorkitemCommentDO c = new WorkitemCommentDO();
            c.setId((long) i + 1);
            c.setTenantId(1L);
            c.setAuthorType(i % 2 == 0 ? "HUMAN" : "AGENT");
            c.setAuthorRef(i % 2 == 0 ? 77L : 555L);
            c.setGmtCreate(i == 0 ? null : new Date());
            c.setContentMd("line " + i + " " + "x".repeat(i < 3 ? 2300 : 1200));
            many.add(c);
        }
        when(comments.listByWorkitem(1L, 11L)).thenReturn(many);
        when(artifacts.listByWorkitem(1L, 11L)).thenReturn(List.of());
        JSONObject ctxMany = assembler.buildContext(subject, statusNode, List.of(), null, null, List.of());
        JSONArray commentsArr = ctxMany.getJSONArray("commentsNewestFirst");
        assertTrue(commentsArr.size() <= 10);
        assertTrue(commentsArr.size() > 0);

        ArtifactDO nullBytes = new ArtifactDO();
        nullBytes.setId(10L); nullBytes.setTenantId(1L); nullBytes.setName("deliverables/nulls.md"); nullBytes.setType("REPORT"); nullBytes.setSize(10L);
        ArtifactDO blankText = new ArtifactDO();
        blankText.setId(11L); blankText.setTenantId(1L); blankText.setName("deliverables/blank.md"); blankText.setType("REPORT"); blankText.setSize(10L);
        ArtifactDO noId = new ArtifactDO();
        noId.setTenantId(1L); noId.setName("deliverables/noid.md"); noId.setType("REPORT"); noId.setSize(10L);
        ArtifactDO goodArtifact = new ArtifactDO();
        goodArtifact.setId(12L); goodArtifact.setTenantId(1L); goodArtifact.setName("deliverables/good.md"); goodArtifact.setType("REPORT"); goodArtifact.setSize(10L);
        when(artifacts.listByWorkitem(1L, 11L)).thenReturn(java.util.Arrays.asList(nullBytes, blankText, noId, goodArtifact));
        when(artifactService.getPreviewContent(10L, 1L)).thenReturn(null);
        ArtifactService.PreviewContent blankPreview = mock(ArtifactService.PreviewContent.class);
        when(blankPreview.getBytes()).thenReturn("   ".getBytes(StandardCharsets.UTF_8));
        when(artifactService.getPreviewContent(11L, 1L)).thenReturn(blankPreview);
        ArtifactService.PreviewContent goodPreview = mock(ArtifactService.PreviewContent.class);
        when(goodPreview.getBytes()).thenReturn("# ok".getBytes(StandardCharsets.UTF_8));
        when(artifactService.getPreviewContent(12L, 1L)).thenReturn(goodPreview);
        JSONObject ctxArtifacts = assembler.buildContext(subject, statusNode, List.of(), null, null, List.of());
        assertEquals(1, ctxArtifacts.getJSONArray("deliverablesNewestFirst").size());

        // Fallback summary variants: no status node, entry step from flows, source with blank error/summary.
        when(steps.findById(11L)).thenReturn(null);
        when(flows.resolveSdlcId(1L, 102L)).thenReturn(21L);
        SdlcStepDO entryStep = step(301L, 1L, 21L, 1, "Entry", "analysis", "do");
        when(flows.firstStep(1L, 21L)).thenReturn(entryStep);
        WorkitemDO agentItem = new WorkitemDO();
        agentItem.setId(11L); agentItem.setTenantId(1L); agentItem.setTitle("Edge"); agentItem.setWorkType("REQ");
        agentItem.setAssigneeType("AGENT"); agentItem.setAssigneeRef(102L); agentItem.setCurrentStepId(null);
        QuickDecisionService.Subject noSource = new QuickDecisionService.Subject(
                agentItem, null, List.of(), null, null, "k", "PROGRESS", false);
        String noSourceSummary = assembler.buildFallbackSummary(noSource, null);
        assertTrue(noSourceSummary.contains("待启动步骤：Entry"));
        String withStatus = assembler.buildFallbackSummary(noSource, statusNode);
        assertTrue(withStatus.contains("当前状态：Developing"));
        DispatchDO quiet = new DispatchDO();
        quiet.setId(9L); quiet.setTenantId(1L); quiet.setStatus("RUNNING"); quiet.setError(" ");
        quiet.setResultSummary("I'll start by reading the runtime contract and input manifest to understand this step's requirements.");
        QuickDecisionService.Subject quietSubject = new QuickDecisionService.Subject(
                agentItem, null, List.of(quiet), null, quiet, "k", "PROGRESS", false);
        String quietSummary = assembler.buildFallbackSummary(quietSubject, null);
        assertNotNull(quietSummary);
        assertFalse(quietSummary.contains("I'll start by reading"));

        DispatchDO interaction = new DispatchDO();
        interaction.setId(10L); interaction.setTenantId(1L); interaction.setStatus("SUCCEEDED"); interaction.setResumeMode("COMMENT_INTERACTION");
        DispatchDO nullId = new DispatchDO();
        nullId.setStatus("SUCCEEDED"); nullId.setAgentId(102L); nullId.setResultSummary("clean");
        JSONObject ctxHistory = assembler.buildContext(
                new QuickDecisionService.Subject(agentItem, null, List.of(interaction, nullId), null, null, "k", "HANDOFF", false),
                null, java.util.Arrays.asList(interaction, nullId), null, null, List.of());
        assertNotNull(ctxHistory.getJSONArray("executionHistoryNewestFirst"));
    }

    @Test
    void nullCollaboratorConstructorReturnsSafeDefaults() {
        DecisionContextAssembler assembler = new DecisionContextAssembler(
                null, null, null, null, null, null, null, null, null, null, null, null, null);
        assertNull(assembler.latestCommentId(1L, 1L));
        WorkitemDO w = new WorkitemDO();
        w.setId(1L); w.setTenantId(1L); w.setTitle("Empty"); w.setWorkType("REQ");
        w.setAssigneeType("AGENT"); w.setAssigneeRef(10L); w.setVersion(1);
        QuickDecisionService.Subject subject = new QuickDecisionService.Subject(w, null, null, null, null, "k", "PROGRESS", false);
        JSONObject ctx = assembler.buildContext(subject, null, null, null, "follow", List.of());
        assertNotNull(ctx);
        assertEquals(0, ctx.getJSONArray("commentsNewestFirst").size());
        assertNull(ctx.get("deliverablesNewestFirst"));
        assertNull(assembler.buildFallbackSummary(subject, null));
    }

    @Test
    void workflowVariantsCoverOfflineWorkerBlankVersionsAndStepFallbacks() {
        WorkitemCommentDao comments = mock(WorkitemCommentDao.class);
        ClarificationDao clarifications = mock(ClarificationDao.class);
        StatusNodeDao nodes = mock(StatusNodeDao.class);
        SdlcDao sdlcs = mock(SdlcDao.class);
        SdlcStepDao steps = mock(SdlcStepDao.class);
        AgentDao agents = mock(AgentDao.class);
        AgentVersionDao agentVersions = mock(AgentVersionDao.class);
        AgentSdlcResolver flows = mock(AgentSdlcResolver.class);
        UserDao users = mock(UserDao.class);
        SquadMemberDao squadMembers = mock(SquadMemberDao.class);
        SquadWorkflowDao squadWorkflows = mock(SquadWorkflowDao.class);
        ArtifactDao artifacts = mock(ArtifactDao.class);
        ArtifactService artifactService = mock(ArtifactService.class);
        DecisionContextAssembler assembler = new DecisionContextAssembler(
                comments, clarifications, nodes, sdlcs, steps, agents, agentVersions, flows,
                users, squadMembers, squadWorkflows, artifacts, artifactService);

        WorkitemDO item = new WorkitemDO();
        item.setId(12L); item.setTenantId(1L); item.setTitle("WF"); item.setWorkType("REQ");
        item.setAssigneeType("AGENT"); item.setAssigneeRef(102L); item.setSdlcId(null); item.setCurrentStepId(null);

        AgentDO offlineWorker = agent(102L, 1L, "Worker", 1020L);
        offlineWorker.setStatus("OFFLINE");
        AgentDO onlineMate = agent(105L, 1L, "Mate", 1050L);
        when(agents.findById(102L)).thenReturn(offlineWorker);
        when(agents.findById(105L)).thenReturn(onlineMate);
        AgentVersionDO blankVersion = new AgentVersionDO();
        blankVersion.setId(1020L); blankVersion.setTenantId(1L); blankVersion.setAgentId(102L);
        blankVersion.setRoleCode(null); blankVersion.setRoleName(null);
        blankVersion.setBusinessBackground(" "); blankVersion.setResponsibilities(" ");
        when(agentVersions.findById(1020L)).thenReturn(blankVersion);
        when(agentVersions.findById(1050L)).thenReturn(null);
        when(agents.listByTenant(1L)).thenReturn(List.of(onlineMate, offlineWorker));

        SdlcDO sdlc = new SdlcDO();
        sdlc.setId(21L); sdlc.setTenantId(1L); sdlc.setName("Flow 21"); sdlc.setDescription(" ");
        when(sdlcs.findById(21L)).thenReturn(sdlc);
        when(flows.resolveSdlcId(1L, 102L)).thenReturn(21L);
        SdlcStepDO stepOk = step(301L, 1L, 21L, 1, "Step", null, "  ");
        stepOk.setChecklistJson("{bad");
        SdlcStepDO stepNullOrder = step(302L, 1L, 21L, 2, "Step2", "impl", "x".repeat(1000));
        stepNullOrder.setStepOrder(null);
        stepNullOrder.setChecklistJson("[\"a\",\" \",null]");
        SdlcStepDO stepForeign = step(303L, 2L, 21L, 3, "Foreign", "impl", "");
        when(steps.listForExecution(1L, 21L)).thenReturn(null);
        when(steps.listBySdlc(21L)).thenReturn(java.util.Arrays.asList(stepOk, null, stepForeign, stepNullOrder));

        DispatchDO source = new DispatchDO();
        source.setId(30L); source.setTenantId(1L); source.setWorkitemId(12L); source.setAgentId(102L);
        source.setAgentVersionId(null); source.setSdlcStepId(301L); source.setStatus("SUCCEEDED");
        source.setResumeMode(null); source.setAttempt(null); source.setGmtCreate(null); source.setGmtModified(null);

        when(comments.listByWorkitem(1L, 12L)).thenReturn(List.of());
        when(comments.latestDecisionContext(1L, 12L)).thenReturn(List.of());
        when(artifacts.listByWorkitem(1L, 12L)).thenReturn(List.of());
        when(squadMembers.listByAgent(102L)).thenReturn(null);

        QuickDecisionService.Subject subject = new QuickDecisionService.Subject(
                item, null, List.of(source), null, source, "k", "HANDOFF", false);
        JSONObject ctx = assembler.buildContext(subject, null, List.of(source), null, null, List.of());
        JSONObject wf = ctx.getJSONObject("workflow");
        assertNotNull(wf.getJSONObject("latestExecutionProgress"));
        assertNotNull(wf.getJSONObject("currentSdlc"));
        assertTrue(wf.getJSONObject("currentSdlc").getJSONArray("steps").size() >= 1);
        assertNotNull(ctx.getJSONArray("executionHistoryNewestFirst"));

        // SUCCEEDED source with no ordered steps falls back to generic completed count text.
        when(flows.resolveSdlcId(1L, 102L)).thenReturn(null);
        when(steps.listForExecution(1L, 21L)).thenReturn(List.of());
        when(steps.listBySdlc(21L)).thenReturn(List.of());
        var step30 = new SdlcStepDO(); step30.setId(303L); step30.setTenantId(2L); step30.setSdlcId(21L);
        when(steps.findById(303L)).thenReturn(step30);
        source.setSdlcStepId(303L);
        JSONObject ctxNoSteps = assembler.buildContext(subject, null, List.of(source), null, null, List.of());
        assertNotNull(ctxNoSteps.get("workflow"));
    }

    @Test
    void fallbackAndHistoryEdgeBranches() {
        WorkitemCommentDao comments = mock(WorkitemCommentDao.class);
        StatusNodeDao nodes = mock(StatusNodeDao.class);
        SdlcStepDao steps = mock(SdlcStepDao.class);
        AgentDao agents = mock(AgentDao.class);
        AgentSdlcResolver flows = mock(AgentSdlcResolver.class);
        var assembler = new DecisionContextAssembler(comments, nodes, steps, agents, flows);
        WorkitemDO w = new WorkitemDO();
        w.setId(15L); w.setTenantId(1L); w.setTitle("Edge"); w.setWorkType("REQ"); w.setAssigneeType("HUMAN"); w.setAssigneeRef(5L);
        SdlcStepDO entry = step(401L, 1L, 40L, 1, " ", "analysis", "");
        when(flows.resolveSdlcId(1L, 5L)).thenReturn(40L);
        when(flows.firstStep(1L, 40L)).thenReturn(entry);
        when(steps.listBySdlc(40L)).thenReturn(List.of());
        QuickDecisionService.Subject subject = new QuickDecisionService.Subject(w, null, List.of(), null, null, "k", "HANDOFF", false);
        assertNull(assembler.buildFallbackSummary(subject, null));

        DispatchDO source = new DispatchDO();
        source.setId(50L); source.setTenantId(1L); source.setWorkitemId(15L); source.setStatus(null); source.setAgentId(5L);
        source.setAgentVersionId(900L); source.setSdlcStepId(401L); source.setError(" "); source.setResumeMode(null);
        var sourceSubject = new QuickDecisionService.Subject(w, null, List.of(source), null, source, "k", "HANDOFF", false);
        when(agents.findById(5L)).thenReturn(null);
        when(steps.findById(401L)).thenReturn(null);
        when(comments.listByWorkitem(1L, 15L)).thenReturn(java.util.Arrays.asList(null,
                comment(2L, "  "), comment(1L, "ok")));
        when(comments.latestDecisionContext(1L, 15L)).thenReturn(List.of());
        String summary = assembler.buildFallbackSummary(sourceSubject, null);
        assertNotNull(summary);
        source.setStatus("RUNNING");
        JSONObject ctx = assembler.buildContext(sourceSubject, null, List.of(source), null, null, List.of());
        assertNotNull(ctx.get("workflow"));
    }

    private static WorkitemCommentDO comment(long tenantId, String content) {
        WorkitemCommentDO c = new WorkitemCommentDO();
        c.setId(1L); c.setTenantId(tenantId); c.setAuthorType("HUMAN"); c.setAuthorRef(5L); c.setContentMd(content);
        return c;
    }
}
