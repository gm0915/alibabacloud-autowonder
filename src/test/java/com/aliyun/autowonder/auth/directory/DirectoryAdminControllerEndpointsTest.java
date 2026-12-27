package com.aliyun.autowonder.auth.directory;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.aliyun.autowonder.access.SystemAdminService;
import com.aliyun.autowonder.auth.directory.dto.CreateDirectorySourceRequest;
import com.aliyun.autowonder.auth.directory.dto.DirectoryConfigurationRequest;
import com.aliyun.autowonder.auth.directory.dto.DirectorySourceVO;
import com.aliyun.autowonder.branding.PlatformBrandingService;
import com.aliyun.autowonder.common.error.BizException;
import com.aliyun.autowonder.common.error.ErrorCode;
import com.aliyun.autowonder.common.result.Result;
import com.aliyun.autowonder.context.AutoWonderContext;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;
import java.util.Map;

import javax.servlet.http.HttpServletRequest;

class DirectoryAdminControllerEndpointsTest {
    private static final long ADMIN_ID = 10000L;
    private static final String ACTION = "管理企业目录";

    private final SystemAdminService admins = mock(SystemAdminService.class);
    private final DirectoryConfigurationService configurations =
            mock(DirectoryConfigurationService.class);
    private final DirectoryMappingService mappings = mock(DirectoryMappingService.class);
    private final DirectorySourceService sources = mock(DirectorySourceService.class);
    private final DirectorySyncService sync = mock(DirectorySyncService.class);
    private final DirectoryPublishService publisher = mock(DirectoryPublishService.class);
    private final DirectoryRoleService roleService = mock(DirectoryRoleService.class);
    private final PlatformBrandingService brandingService = mock(PlatformBrandingService.class);
    private final DirectoryAttributeService attributes = mock(DirectoryAttributeService.class);
    private final DirectoryAuditService audits = mock(DirectoryAuditService.class);
    private final DirectorySchemaService schemas = mock(DirectorySchemaService.class);
    private final DirectoryEventService events = mock(DirectoryEventService.class);

    private DirectoryAdminController controller;

    @BeforeEach
    void setUp() {
        controller =
                new DirectoryAdminController(
                        admins, configurations, mappings, sources, sync, publisher);
        ReflectionTestUtils.setField(controller, "roleService", roleService);
        ReflectionTestUtils.setField(controller, "brandingService", brandingService);
        ReflectionTestUtils.setField(controller, "attributes", attributes);
        ReflectionTestUtils.setField(controller, "audits", audits);
        ReflectionTestUtils.setField(controller, "schemas", schemas);
        ReflectionTestUtils.setField(controller, "events", events);
        AutoWonderContext.get().setUserId(ADMIN_ID);
    }

    @AfterEach
    void tearDown() {
        AutoWonderContext.destroy();
    }

    @Test
    void createIsAdminGatedAndDelegates() {
        CreateDirectorySourceRequest request = new CreateDirectorySourceRequest();
        DirectorySourceVO vo = new DirectorySourceVO();
        when(configurations.create(request)).thenReturn(vo);

        Result<DirectorySourceVO> result = controller.create(request);

        verify(admins).requireSystemAdmin(ADMIN_ID, ACTION);
        verify(configurations).create(request);
        assertSame(vo, result.getData());
    }

    @Test
    void configurationIsAdminGatedAndDelegates() {
        Map<String, Object> expected = Map.of("version", 1L);
        when(configurations.current(7L)).thenReturn(expected);

        Result<Map<String, Object>> result = controller.configuration(7L);

        verify(admins).requireSystemAdmin(ADMIN_ID, ACTION);
        assertEquals(expected, result.getData());
    }

    @Test
    void saveConfigurationIsAdminGatedAndDelegates() {
        DirectoryConfigurationRequest request = new DirectoryConfigurationRequest();
        Map<String, Object> expected = Map.of("version", 2L);
        when(configurations.save(7L, request)).thenReturn(expected);

        Result<Map<String, Object>> result = controller.save(7L, request);

        verify(admins).requireSystemAdmin(ADMIN_ID, ACTION);
        assertEquals(expected, result.getData());
    }

    @Test
    void mappingTargetsUseSourceType() {
        DirectorySourceDO source = new DirectorySourceDO();
        source.setSourceType("FEISHU");
        when(sources.findRequired(7L)).thenReturn(source);
        when(mappings.targets("FEISHU")).thenReturn(List.of("externalId", "email"));

        Result<Map<String, Object>> result = controller.targets(7L);

        verify(admins).requireSystemAdmin(ADMIN_ID, ACTION);
        assertEquals(
                Map.of("items", List.of("externalId", "email")), result.getData());
    }

    @Test
    void rollbackPassesVersionAndExpectedVersion() {
        Map<String, Long> request = Map.of("version", 2L, "expectedVersion", 3L);
        Map<String, Object> expected = Map.of("version", 2L);
        when(configurations.rollback(7L, 2L, 3L)).thenReturn(expected);

        Result<Map<String, Object>> result = controller.rollback(7L, request);

        verify(admins).requireSystemAdmin(ADMIN_ID, ACTION);
        assertEquals(expected, result.getData());
    }

    @Test
    void checkIsAdminGatedAndDelegates() {
        Map<String, Object> expected = Map.of("status", "SUCCEEDED");
        when(sync.check(7L)).thenReturn(expected);

        assertEquals(expected, controller.check(7L).getData());
        verify(admins).requireSystemAdmin(ADMIN_ID, ACTION);
        verify(sync).check(7L);
    }

    @Test
    void runPassesPreviewFlagAndOperatorId() {
        DirectoryRunDO run = new DirectoryRunDO();
        run.setId(1L);
        when(sync.run(7L, false, ADMIN_ID)).thenReturn(run);
        when(sync.run(7L, true, ADMIN_ID)).thenReturn(run);

        assertSame(run, controller.run(7L, null).getData());
        assertSame(run, controller.run(7L, Map.of("preview", true)).getData());
        assertSame(run, controller.run(7L, Map.of("preview", false)).getData());
        assertSame(run, controller.run(7L, Map.of("preview", "yes")).getData());

        verify(admins, times(4)).requireSystemAdmin(ADMIN_ID, ACTION);
        verify(sync, times(3)).run(7L, false, ADMIN_ID);
        verify(sync, times(1)).run(7L, true, ADMIN_ID);
    }

    @Test
    void runsWrapsItems() {
        DirectoryRunDO run = new DirectoryRunDO();
        run.setId(1L);
        when(sync.runs(7L)).thenReturn(List.of(run));

        Result<Map<String, Object>> result = controller.runs(7L);

        assertEquals(Map.of("items", List.of(run)), result.getData());
        verify(admins).requireSystemAdmin(ADMIN_ID, ACTION);
    }

    @Test
    void tokenUsesEffectivePublicBaseUrl() {
        HttpServletRequest request = mock(HttpServletRequest.class);
        when(brandingService.effectivePublicBaseUrl()).thenReturn("https://aw.test");
        Map<String, Object> expected = Map.of("token", "tok");
        when(configurations.issueToken(7L, "https://aw.test")).thenReturn(expected);

        Result<Map<String, Object>> result = controller.token(7L, request);

        assertEquals(expected, result.getData());
        verify(admins).requireSystemAdmin(ADMIN_ID, ACTION);
        verify(configurations).issueToken(7L, "https://aw.test");
    }

    @Test
    void revokeDelegatesAndReturnsSuccess() {
        Result<Void> result = controller.revoke(7L);

        verify(admins).requireSystemAdmin(ADMIN_ID, ACTION);
        verify(configurations).revokeToken(7L);
        assertTrue(result.isSuccess());
        assertNull(result.getData());
    }

    @Test
    void linkDelegatesUserId() {
        Result<Void> result = controller.link(7L, "ext-1", Map.of("userId", 5L));

        verify(admins).requireSystemAdmin(ADMIN_ID, ACTION);
        verify(publisher).link(7L, "ext-1", 5L);
        assertTrue(result.isSuccess());
    }

    @Test
    void roleRulesRequireSourceAndListRules() {
        DirectorySourceDO source = new DirectorySourceDO();
        when(sources.findRequired(7L)).thenReturn(source);
        DirectoryRoleRuleDO rule = new DirectoryRoleRuleDO();
        rule.setId(3L);
        when(roleService.list(7L)).thenReturn(List.of(rule));

        Result<Map<String, Object>> result = controller.roleRules(7L);

        assertEquals(Map.of("items", List.of(rule)), result.getData());
        verify(admins).requireSystemAdmin(ADMIN_ID, ACTION);
        verify(sources).findRequired(7L);
    }

    @Test
    void saveRoleRulesPassesItemsAndOperator() {
        DirectoryRoleRuleDO rule = new DirectoryRoleRuleDO();
        rule.setId(3L);
        List<DirectoryRoleRuleDO> items = List.of(rule);
        DirectoryAdminController.RoleRulesRequest request =
                new DirectoryAdminController.RoleRulesRequest(items);
        when(roleService.save(7L, items, ADMIN_ID)).thenReturn(items);

        Result<Map<String, Object>> result = controller.saveRoleRules(7L, request);

        assertEquals(Map.of("items", items), result.getData());
        verify(admins).requireSystemAdmin(ADMIN_ID, ACTION);
        verify(roleService).save(7L, items, ADMIN_ID);
    }

    @Test
    void proposalsWrapItems() {
        DirectoryProposalDO proposal = new DirectoryProposalDO();
        proposal.setId("p1");
        when(sync.proposals(7L)).thenReturn(List.of(proposal));

        Result<Map<String, Object>> result = controller.proposals(7L);

        assertEquals(Map.of("items", List.of(proposal)), result.getData());
        verify(admins).requireSystemAdmin(ADMIN_ID, ACTION);
    }

    @Test
    void approveUsesOperatorFromContext() {
        Map<String, Object> expected = Map.of("status", "APPROVED");
        when(sync.approve(7L, "p1", ADMIN_ID)).thenReturn(expected);

        assertEquals(expected, controller.approve(7L, "p1").getData());
        verify(admins).requireSystemAdmin(ADMIN_ID, ACTION);
        verify(sync).approve(7L, "p1", ADMIN_ID);
    }

    @Test
    void rejectDelegatesOperatorFromContext() {
        Result<Void> result = controller.reject(7L, "p1");

        verify(admins).requireSystemAdmin(ADMIN_ID, ACTION);
        verify(publisher).reject(7L, "p1", ADMIN_ID);
        assertTrue(result.isSuccess());
    }

    @Test
    void roleTargetsRequireSourceAndUseOperator() {
        DirectorySourceDO source = new DirectorySourceDO();
        when(sources.findRequired(7L)).thenReturn(source);
        List<Map<String, Object>> targets = List.of(Map.of("id", 1L));
        when(roleService.targets(ADMIN_ID)).thenReturn(targets);

        Result<Map<String, Object>> result = controller.roleTargets(7L);

        assertEquals(Map.of("items", targets), result.getData());
        verify(admins).requireSystemAdmin(ADMIN_ID, ACTION);
        verify(sources).findRequired(7L);
    }

    @Test
    void conflictsRequireSourceAndDelegate() {
        DirectorySourceDO source = new DirectorySourceDO();
        when(sources.findRequired(7L)).thenReturn(source);
        List<Map<String, Object>> conflicts = List.of(Map.of("field", "email"));
        when(attributes.conflicts(7L)).thenReturn(conflicts);

        Result<Map<String, Object>> result = controller.conflicts(7L);

        assertEquals(Map.of("items", conflicts), result.getData());
        verify(admins).requireSystemAdmin(ADMIN_ID, ACTION);
        verify(sources).findRequired(7L);
    }

    @Test
    void auditRequiresSourceAndDelegates() {
        DirectorySourceDO source = new DirectorySourceDO();
        when(sources.findRequired(7L)).thenReturn(source);
        List<Map<String, Object>> rows = List.of(Map.of("event", "RUN_FINISHED"));
        when(audits.list(7L)).thenReturn(rows);

        Result<Map<String, Object>> result = controller.audit(7L);

        assertEquals(Map.of("items", rows), result.getData());
        verify(admins).requireSystemAdmin(ADMIN_ID, ACTION);
        verify(sources).findRequired(7L);
    }

    @Test
    void schemaDelegatesToSchemaService() {
        Map<String, Object> expected = Map.of("version", 1L);
        when(schemas.current(7L)).thenReturn(expected);

        assertEquals(expected, controller.schema(7L).getData());
        verify(admins).requireSystemAdmin(ADMIN_ID, ACTION);
    }

    @Test
    void eventCredentialsPassFieldsAndClearFlag() {
        Map<String, Object> updated = Map.of("configured", true);
        when(events.credentials(7L, 2L, "tok", "key", false)).thenReturn(updated);
        when(events.credentials(7L, 2L, null, null, true)).thenReturn(updated);

        DirectoryAdminController.EventCredentialRequest keep =
                new DirectoryAdminController.EventCredentialRequest(2L, "tok", "key", null);
        DirectoryAdminController.EventCredentialRequest clear =
                new DirectoryAdminController.EventCredentialRequest(2L, null, null, true);

        assertEquals(updated, controller.eventCredentials(7L, keep).getData());
        assertEquals(updated, controller.eventCredentials(7L, clear).getData());
        verify(admins, times(2)).requireSystemAdmin(ADMIN_ID, ACTION);
        verify(events).credentials(7L, 2L, "tok", "key", false);
        verify(events).credentials(7L, 2L, null, null, true);
    }

    @Test
    void eventListWrapsItems() {
        List<Map<String, Object>> rows = List.of(Map.of("id", 1L));
        when(events.list(7L)).thenReturn(rows);

        assertEquals(Map.of("items", rows), controller.eventList(7L).getData());
        verify(admins).requireSystemAdmin(ADMIN_ID, ACTION);
        verify(events).list(7L);
    }

    @Test
    void retryEventPassesExpectedVersion() {
        Result<Void> result = controller.retryEvent(7L, 9L, Map.of("expectedVersion", 2L));

        verify(admins).requireSystemAdmin(ADMIN_ID, ACTION);
        verify(events).retry(7L, 9L, 2L);
        assertTrue(result.isSuccess());
    }

    @Test
    void adminFailureBlocksEveryOperationBeforeServiceAccess() {
        doThrow(new BizException(ErrorCode.NO_PERMISSION))
                .when(admins)
                .requireSystemAdmin(ADMIN_ID, ACTION);

        assertThrows(BizException.class, () -> controller.create(new CreateDirectorySourceRequest()));

        verifyNoInteractions(
                configurations, mappings, sources, sync, publisher, events, schemas, audits);
    }
}
