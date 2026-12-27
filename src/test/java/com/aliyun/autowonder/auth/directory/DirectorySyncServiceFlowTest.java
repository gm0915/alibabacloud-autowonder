package com.aliyun.autowonder.auth.directory;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.aliyun.autowonder.auth.directory.dto.UpdateDirectorySourceRequest;
import com.aliyun.autowonder.common.error.BizException;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionStatus;

import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

class DirectorySyncServiceFlowTest {
    private final DirectorySourceService sources = mock(DirectorySourceService.class);
    private final DirectoryConfigurationService configs =
            mock(DirectoryConfigurationService.class);
    private final DirectoryWriteDao dao = mock(DirectoryWriteDao.class);
    private final NativeDirectoryPullService nativePull = mock(NativeDirectoryPullService.class);
    private final LdapDirectoryPullService ldapPull = mock(LdapDirectoryPullService.class);
    private final DirectoryPublishService publisher = mock(DirectoryPublishService.class);
    private final DirectoryProposalDao proposals = mock(DirectoryProposalDao.class);
    private final DirectoryAuditService audits = mock(DirectoryAuditService.class);
    private final DirectorySchemaService schemas = mock(DirectorySchemaService.class);
    private final DirectoryPageStore pages = mock(DirectoryPageStore.class);
    private final DirectoryLoginSubjectService loginSubjects =
            mock(DirectoryLoginSubjectService.class);
    private final DirectoryScheduleService scheduling = mock(DirectoryScheduleService.class);

    private DirectorySyncService service;

    @BeforeEach
    void setUp() {
        PlatformTransactionManager manager = mock(PlatformTransactionManager.class);
        TransactionStatus status = mock(TransactionStatus.class);
        when(manager.getTransaction(any(TransactionDefinition.class))).thenReturn(status);
        service =
                new DirectorySyncService(
                        sources, configs, dao, nativePull, ldapPull, publisher, manager);
        ReflectionTestUtils.setField(service, "proposals", proposals);
        ReflectionTestUtils.setField(service, "audits", audits);
        ReflectionTestUtils.setField(service, "schemas", schemas);
        ReflectionTestUtils.setField(service, "pages", pages);
        ReflectionTestUtils.setField(service, "loginSubjects", loginSubjects);
        ReflectionTestUtils.setField(service, "scheduling", scheduling);
    }

    @AfterEach
    void tearDown() {
        DirectoryAuditService.run(null);
        DirectoryPageStore.clearContext();
    }

    // ---------------------------------------------------------------- check

    @Test
    void checkNonScimPublishesPullsInspectsAndCachesMetadata() {
        DirectorySourceDO source = source("DINGTALK", 1);
        DirectoryConfigurationDO config = config(3L);
        Map<String, Object> configMap = Map.of("appId", "app-1");
        when(configs.config(config)).thenReturn(configMap);
        when(configs.secret(config)).thenReturn("secret");
        DirectoryPullResult pulled = pullResult();
        when(nativePull.pull(source, configMap, "secret")).thenReturn(pulled);
        Map<String, Object> metadata = Map.of("fields", List.of());
        when(schemas.inspect(source, config, pulled)).thenReturn(metadata);
        when(publisher.publish(1L, 3L, pulled, true)).thenReturn(Map.of());

        Map<String, Object> result = service.check(1L);

        assertEquals(
                Map.of(
                        "version", 3L,
                        "status", "SUCCEEDED",
                        "objects", 2,
                        "users", 1,
                        "organizations", 1L),
                result);
        verify(nativePull).pull(source, configMap, "secret");
        verify(ldapPull, never()).pull(any(), any(), any());
        verify(publisher).publish(1L, 3L, pulled, true);
        verify(schemas).inspect(source, config, pulled);
        verify(dao).lockSource(1L);
        verify(loginSubjects).reindex(1L);
        verify(schemas).cache(1L, 3L, metadata);
        verify(dao).saveConfiguration(config);
        assertEquals(3L, config.getCheckedVersion());
    }

    @Test
    void checkScimRequiresCredentialAndSkipsPull() {
        DirectorySourceDO source = source("SCIM", 1);
        config(2L);
        assertThrows(BizException.class, () -> service.check(1L));
        verifyNoInteractions(nativePull, ldapPull, publisher);

        source.setCredentialHash("hash");
        Map<String, Object> metadata = Map.of("fields", List.of());
        DirectoryConfigurationDO scimConfig = config(2L);
        when(schemas.inspect(source, scimConfig, null)).thenReturn(metadata);

        Map<String, Object> result = service.check(1L);

        assertEquals(
                Map.of(
                        "version", 2L,
                        "status", "SUCCEEDED",
                        "objects", 0,
                        "users", 0,
                        "organizations", 0),
                result);
        verifyNoInteractions(nativePull, ldapPull, publisher);
        verify(schemas).inspect(source, scimConfig, null);
        verify(schemas).cache(1L, 2L, metadata);
        verify(loginSubjects).reindex(1L);
        verify(dao).saveConfiguration(scimConfig);
        assertEquals(2L, scimConfig.getCheckedVersion());
    }

    @Test
    void checkLdapUsesLdapPullAndRejectsConcurrentVersionChange() {
        DirectorySourceDO source = source("LDAP", 1);
        DirectoryConfigurationDO config = config(4L);
        Map<String, Object> configMap = Map.of("url", "ldaps://ldap.test");
        when(configs.config(config)).thenReturn(configMap);
        when(configs.secret(config)).thenReturn("bind-secret");
        DirectoryPullResult pulled = pullResult();
        when(ldapPull.pull(source, configMap, "bind-secret")).thenReturn(pulled);
        when(schemas.inspect(source, config, pulled)).thenReturn(Map.of("fields", List.of()));
        when(publisher.publish(1L, 4L, pulled, true)).thenReturn(Map.of());
        DirectoryConfigurationDO newer = new DirectoryConfigurationDO();
        newer.setSourceId(1L);
        newer.setVersion(5L);
        when(configs.required(1L)).thenReturn(config, newer);

        assertThrows(BizException.class, () -> service.check(1L));

        verify(ldapPull).pull(source, configMap, "bind-secret");
        verify(nativePull, never()).pull(any(), any(), any());
        verify(dao).lockSource(1L);
        verify(loginSubjects, never()).reindex(anyLong());
        verify(dao, never()).saveConfiguration(any());
    }

    // ---------------------------------------------------------------- run

    @Test
    void runRejectsScimConnection() {
        source("SCIM", 1);
        config(1L);
        assertThrows(BizException.class, () -> service.run(1L, false, 99L));
        verify(dao, never()).insertRun(any());
        verifyNoInteractions(pages, publisher, scheduling);
    }

    @Test
    void runRejectsDisabledSourceUnlessPreview() {
        source("DINGTALK", 0);
        config(1L);
        assertThrows(BizException.class, () -> service.run(1L, false, 99L));
        verify(dao, never()).insertRun(any());
        verifyNoInteractions(pages, publisher);
    }

    @Test
    void runReturnsPreviousOrCreatesPendingReviewWhenOpenProposalsExist() {
        source("DINGTALK", 1);
        config(1L);
        when(proposals.openCount(1L)).thenReturn(1L);
        DirectoryRunDO previous = new DirectoryRunDO();
        previous.setId(8L);
        previous.setStatus("SUCCEEDED");
        when(dao.runs(1L)).thenReturn(List.of(previous));

        assertSame(previous, service.run(1L, false, 99L));
        verify(dao, never()).insertRun(any());
        verify(dao, never()).finishRun(any());

        when(dao.runs(1L)).thenReturn(List.of());
        doAnswer(
                        inv -> {
                            inv.<DirectoryRunDO>getArgument(0).setId(44L);
                            return 1;
                        })
                .when(dao)
                .insertRun(any(DirectoryRunDO.class));

        DirectoryRunDO blocked = service.run(1L, false, 99L);

        assertEquals(44L, blocked.getId());
        assertEquals(1L, blocked.getSourceId());
        assertEquals("FULL", blocked.getMode());
        assertEquals("PENDING_REVIEW", blocked.getStatus());
        assertEquals(99L, blocked.getCreatedBy());
        assertNotNull(blocked.getStartedAt());
        assertNotNull(blocked.getFinishedAt());
        assertTrue(blocked.getStatsJson().contains("PENDING_REVIEW"));
        verify(dao).insertRun(blocked);
        verify(dao).finishRun(blocked);
        verifyNoInteractions(pages, publisher, scheduling);
    }

    @Test
    void runReturnsPreviousOrRejectsWhenRetryWindowIsOpen() {
        source("DINGTALK", 1);
        config(1L);
        when(proposals.openCount(1L)).thenReturn(0L);
        Date retryAt = new Date(System.currentTimeMillis() + 60000);
        when(scheduling.nextRetry(1L)).thenReturn(retryAt);
        DirectoryRunDO previous = new DirectoryRunDO();
        previous.setId(6L);
        when(dao.runs(1L)).thenReturn(List.of(previous));

        assertSame(previous, service.run(1L, false, 99L));
        verify(dao, never()).insertRun(any());
        verifyNoInteractions(pages, publisher);

        when(dao.runs(1L)).thenReturn(List.of());
        assertThrows(BizException.class, () -> service.run(1L, false, 99L));
        verify(dao, never()).insertRun(any());
    }

    @Test
    void runFailsWhenLeaseCannotBeClaimed() {
        source("DINGTALK", 1);
        config(1L);
        when(proposals.openCount(1L)).thenReturn(0L);
        when(scheduling.nextRetry(1L)).thenReturn(null);
        when(dao.claimLease(eq(1L), anyString())).thenReturn(0);

        assertThrows(DirectoryLeaseUnavailableException.class, () -> service.run(1L, false, 99L));

        verify(dao).lockSource(1L);
        verify(dao).ensureLease(1L);
        verify(dao).claimLease(eq(1L), anyString());
        verifyNoInteractions(pages, publisher);
        verify(dao, never()).insertRun(any());
    }

    @Test
    void runPublishesLeasedCompletesPagesAndWritesAudit() {
        DirectorySourceDO source = source("DINGTALK", 1);
        DirectoryConfigurationDO config = config(6L);
        Map<String, Object> configMap = Map.of("syncIntervalMinutes", 15);
        DirectoryPullResult pulled = stubPublishSuccess(source, config, configMap, false, "SUCCEEDED");

        DirectoryRunDO run = service.run(1L, false, 99L);

        assertEquals("SUCCEEDED", run.getStatus());
        assertEquals("FULL", run.getMode());
        assertEquals(1L, run.getSourceId());
        assertEquals(99L, run.getCreatedBy());
        assertEquals(55L, run.getId());
        assertNotNull(run.getStartedAt());
        assertNotNull(run.getFinishedAt());
        assertTrue(run.getStatsJson().contains("SUCCEEDED"));
        verify(pages).begin(1L, 6L);
        verify(pages).complete(1L, "gen-1");
        ArgumentCaptor<String> owner = ArgumentCaptor.forClass(String.class);
        verify(dao).claimLease(eq(1L), owner.capture());
        verify(dao).releaseLease(1L, owner.getValue());
        verify(dao).finishRun(run);
        verify(publisher)
                .publishLeased(eq(1L), eq(6L), eq(pulled), eq(false), eq(owner.getValue()));
        verify(audits).write(1L, null, 6L, "RUN_FINISHED", null, null, null, "SUCCEEDED");
        verify(scheduling).completed(1L, "SUCCEEDED", 15, 0L);
    }

    @Test
    void runIntervalFallsBackWhenConfigValueIsNotNumber() {
        DirectorySourceDO source = source("DINGTALK", 1);
        DirectoryConfigurationDO config = config(6L);
        Map<String, Object> configMap = Map.of("syncIntervalMinutes", "15");
        stubPublishSuccess(source, config, configMap, false, "SUCCEEDED");

        DirectoryRunDO run = service.run(1L, false, 99L);

        assertEquals("SUCCEEDED", run.getStatus());
        verify(scheduling).completed(1L, "SUCCEEDED", 60, 0L);
    }

    @Test
    void runPreviewBypassesPausedStateProposalAndRetryChecksAndSkipsScheduling() {
        DirectorySourceDO source = source("DINGTALK", 0);
        DirectoryConfigurationDO config = config(6L);
        stubPublishSuccess(source, config, Map.of(), true, "SUCCEEDED");

        DirectoryRunDO run = service.run(1L, true, 99L);

        assertEquals("PREVIEW", run.getMode());
        assertEquals("SUCCEEDED", run.getStatus());
        verify(pages).complete(1L, "gen-1");
        verify(proposals, never()).openCount(anyLong());
        verify(scheduling, never()).nextRetry(anyLong());
        verify(scheduling, never()).completed(anyLong(), anyString(), anyInt(), anyLong());
        verify(audits).write(1L, null, 6L, "RUN_FINISHED", null, null, null, "SUCCEEDED");
    }

    @Test
    void runCredentialRejectedPausesSourceAndPassesRetryAfter() {
        DirectorySourceDO source = source("DINGTALK", 1);
        DirectoryConfigurationDO config = config(6L);
        Map<String, Object> configMap = Map.of("syncIntervalMinutes", 30);
        DirectoryPullResult pulled = stubPull(source, config, configMap);
        when(pages.begin(1L, 6L)).thenReturn("gen-1");
        when(dao.claimLease(eq(1L), anyString())).thenReturn(1);
        stubInsertRun();
        when(publisher.publishLeased(eq(1L), eq(6L), eq(pulled), eq(false), anyString()))
                .thenThrow(new DirectoryUpstreamException("CREDENTIAL_REJECTED", 120));

        DirectoryRunDO run = service.run(1L, false, 99L);

        assertEquals("FAILED", run.getStatus());
        assertTrue(run.getStatsJson().contains("CREDENTIAL_REJECTED"));
        assertTrue(run.getStatsJson().contains("6"));
        verify(pages, never()).complete(anyLong(), anyString());
        ArgumentCaptor<UpdateDirectorySourceRequest> paused =
                ArgumentCaptor.forClass(UpdateDirectorySourceRequest.class);
        verify(sources).updateSource(eq(1L), paused.capture());
        assertEquals(0, paused.getValue().getEnabled());
        verify(dao).releaseLease(eq(1L), anyString());
        verify(dao).finishRun(run);
        verify(audits).write(1L, null, 6L, "RUN_FINISHED", null, null, null, "FAILED");
        verify(scheduling).completed(1L, "FAILED", 30, 120L);
    }

    @Test
    void runPermissionDeniedPausesSource() {
        DirectorySourceDO source = source("DINGTALK", 1);
        DirectoryConfigurationDO config = config(6L);
        DirectoryPullResult pulled = stubPull(source, config, Map.of());
        when(pages.begin(1L, 6L)).thenReturn("gen-1");
        when(dao.claimLease(eq(1L), anyString())).thenReturn(1);
        stubInsertRun();
        when(publisher.publishLeased(eq(1L), eq(6L), eq(pulled), eq(false), anyString()))
                .thenThrow(new DirectoryUpstreamException("PERMISSION_DENIED"));

        DirectoryRunDO run = service.run(1L, false, 99L);

        assertEquals("FAILED", run.getStatus());
        assertTrue(run.getStatsJson().contains("PERMISSION_DENIED"));
        ArgumentCaptor<UpdateDirectorySourceRequest> paused =
                ArgumentCaptor.forClass(UpdateDirectorySourceRequest.class);
        verify(sources).updateSource(eq(1L), paused.capture());
        assertEquals(0, paused.getValue().getEnabled());
        verify(scheduling).completed(1L, "FAILED", 60, 0L);
    }

    @Test
    void runTokenExpiredKeepsSourceEnabledAndUsesRetryAfter() {
        DirectorySourceDO source = source("DINGTALK", 1);
        DirectoryConfigurationDO config = config(6L);
        DirectoryPullResult pulled = stubPull(source, config, Map.of());
        when(pages.begin(1L, 6L)).thenReturn("gen-1");
        when(dao.claimLease(eq(1L), anyString())).thenReturn(1);
        stubInsertRun();
        when(publisher.publishLeased(eq(1L), eq(6L), eq(pulled), eq(false), anyString()))
                .thenThrow(new DirectoryUpstreamException("TOKEN_EXPIRED", 90));

        DirectoryRunDO run = service.run(1L, false, 99L);

        assertEquals("FAILED", run.getStatus());
        assertTrue(run.getStatsJson().contains("TOKEN_EXPIRED"));
        verify(sources, never()).updateSource(anyLong(), any());
        verify(pages, never()).complete(anyLong(), anyString());
        verify(scheduling).completed(1L, "FAILED", 60, 90L);
    }

    @Test
    void runGenericFailureInPreviewUsesGenericCategoryAndSkipsScheduling() {
        DirectorySourceDO source = source("DINGTALK", 0);
        DirectoryConfigurationDO config = config(6L);
        DirectoryPullResult pulled = stubPull(source, config, Map.of());
        when(pages.begin(1L, 6L)).thenReturn("gen-1");
        when(dao.claimLease(eq(1L), anyString())).thenReturn(1);
        stubInsertRun();
        when(publisher.publishLeased(eq(1L), eq(6L), eq(pulled), eq(true), anyString()))
                .thenThrow(new IllegalStateException("boom"));

        DirectoryRunDO run = service.run(1L, true, 99L);

        assertEquals("FAILED", run.getStatus());
        assertEquals("PREVIEW", run.getMode());
        assertTrue(run.getStatsJson().contains("DIRECTORY_READ_OR_PUBLISH_FAILED"));
        verify(sources, never()).updateSource(anyLong(), any());
        verify(pages, never()).complete(anyLong(), anyString());
        verify(audits).write(1L, null, 6L, "RUN_FINISHED", null, null, null, "FAILED");
        verify(scheduling, never()).completed(anyLong(), anyString(), anyInt(), anyLong());
    }

    @Test
    void runSkipsAuditWriteWhenAuditServiceIsAbsent() {
        DirectorySourceDO source = source("DINGTALK", 0);
        DirectoryConfigurationDO config = config(6L);
        stubPublishSuccess(source, config, Map.of(), true, "SUCCEEDED");
        ReflectionTestUtils.setField(service, "audits", null);

        DirectoryRunDO run = service.run(1L, true, 99L);

        assertEquals("SUCCEEDED", run.getStatus());
        verify(dao).finishRun(run);
    }

    // ---------------------------------------------------------------- proposals / approve / runs

    @Test
    void proposalsRequiresSourceAndDelegates() {
        source("DINGTALK", 1);
        DirectoryProposalDO proposal = new DirectoryProposalDO();
        proposal.setId("p1");
        when(proposals.list(1L)).thenReturn(List.of(proposal));

        assertEquals(List.of(proposal), service.proposals(1L));
        verify(sources).findRequired(1L);
    }

    @Test
    void runsRequiresSourceAndDelegates() {
        source("DINGTALK", 1);
        DirectoryRunDO run = new DirectoryRunDO();
        run.setId(1L);
        when(dao.runs(1L)).thenReturn(List.of(run));

        assertEquals(List.of(run), service.runs(1L));
        verify(sources).findRequired(1L);
    }

    @Test
    void approveRejectsMissingOrNonPendingProposal() {
        source("DINGTALK", 1);
        config(3L);
        DirectoryProposalDO approved = new DirectoryProposalDO();
        approved.setStatus("APPROVED");
        when(proposals.find(1L, "p1")).thenReturn(null, approved);

        assertThrows(BizException.class, () -> service.approve(1L, "p1", 99L));
        assertThrows(BizException.class, () -> service.approve(1L, "p1", 99L));
        verifyNoInteractions(publisher, nativePull, ldapPull);
    }

    @Test
    void approvePublishesFreshPullForPendingProposal() {
        DirectorySourceDO source = source("DINGTALK", 1);
        DirectoryConfigurationDO config = config(3L);
        Map<String, Object> configMap = Map.of();
        when(configs.config(config)).thenReturn(configMap);
        when(configs.secret(config)).thenReturn("secret");
        DirectoryPullResult pulled = pullResult();
        when(nativePull.pull(source, configMap, "secret")).thenReturn(pulled);
        DirectoryProposalDO pending = new DirectoryProposalDO();
        pending.setStatus("PENDING_REVIEW");
        when(proposals.find(1L, "p1")).thenReturn(pending);
        when(publisher.approve(1L, "p1", pulled, 99L))
                .thenReturn(Map.of("status", "APPROVED"));

        Map<String, Object> result = service.approve(1L, "p1", 99L);

        assertEquals(Map.of("status", "APPROVED"), result);
        verify(publisher).approve(1L, "p1", pulled, 99L);
    }

    // ---------------------------------------------------------------- helpers

    private DirectorySourceDO source(String type, int enabled) {
        DirectorySourceDO source = new DirectorySourceDO();
        source.setId(1L);
        source.setSourceType(type);
        source.setEnabled(enabled);
        when(sources.findRequired(1L)).thenReturn(source);
        return source;
    }

    private DirectoryConfigurationDO config(long version) {
        DirectoryConfigurationDO config = new DirectoryConfigurationDO();
        config.setSourceId(1L);
        config.setVersion(version);
        when(configs.required(1L)).thenReturn(config);
        return config;
    }

    private DirectoryPullResult pullResult() {
        DirectoryObjectDO org = new DirectoryObjectDO();
        org.setObjectType("ORG");
        org.setExternalId("d1");
        DirectoryObjectDO user = new DirectoryObjectDO();
        user.setObjectType("USER");
        user.setExternalId("u1");
        Map<String, Map<String, Object>> users = new LinkedHashMap<>();
        users.put("u1", Map.of("name", "User"));
        return new DirectoryPullResult(List.of(org, user), List.of(), users, null, "FULL", Set.of());
    }

    private DirectoryPullResult stubPull(
            DirectorySourceDO source,
            DirectoryConfigurationDO config,
            Map<String, Object> configMap) {
        when(configs.config(config)).thenReturn(configMap);
        when(configs.secret(config)).thenReturn("secret");
        DirectoryPullResult pulled = pullResult();
        when(nativePull.pull(source, configMap, "secret")).thenReturn(pulled);
        return pulled;
    }

    private void stubInsertRun() {
        doAnswer(
                        inv -> {
                            inv.<DirectoryRunDO>getArgument(0).setId(55L);
                            return 1;
                        })
                .when(dao)
                .insertRun(any(DirectoryRunDO.class));
    }

    private DirectoryPullResult stubPublishSuccess(
            DirectorySourceDO source,
            DirectoryConfigurationDO config,
            Map<String, Object> configMap,
            boolean preview,
            String status) {
        DirectoryPullResult pulled = stubPull(source, config, configMap);
        when(pages.begin(1L, config.getVersion())).thenReturn("gen-1");
        when(dao.claimLease(eq(1L), anyString())).thenReturn(1);
        when(publisher.publishLeased(
                        eq(1L), eq(config.getVersion()), eq(pulled), eq(preview), anyString()))
                .thenReturn(Map.of("status", status));
        stubInsertRun();
        return pulled;
    }
}
