package com.aliyun.autowonder.auth.federation;

import com.aliyun.autowonder.audit.AuditLogRecord;
import com.aliyun.autowonder.audit.AuditLogService;
import com.aliyun.autowonder.auth.federation.dto.FederationConnectionVO;
import com.aliyun.autowonder.auth.federation.dto.PlatformAuthConfigVO;
import com.aliyun.autowonder.workspace.WorkspaceMemberDao;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class PlatformAuthAuditTest {

    private static final Long ADMIN = 10000L;
    private static final Long TENANT = 88L;

    private AuditLogService auditLogService;
    private WorkspaceMemberDao workspaceMemberDao;
    private PlatformAuthAudit audit;

    @BeforeEach
    void setUp() {
        auditLogService = mock(AuditLogService.class);
        workspaceMemberDao = mock(WorkspaceMemberDao.class);
        audit = new PlatformAuthAudit(auditLogService, workspaceMemberDao);
    }

    @Test
    void successfulChangeIsRequiredAuditedWithBeforeAndAfterSnapshots() {
        when(workspaceMemberDao.findEarliestActiveWorkspaceId(ADMIN)).thenReturn(TENANT);
        PlatformAuthConfigVO before = config(true, true, false, 7L);
        PlatformAuthConfigVO after = config(true, false, true, 7L);

        audit.record(ADMIN, PlatformAuthAudit.ACTION_CONFIG_UPDATED, before, after,
                PlatformAuthAudit.RESULT_SUCCEEDED, null);

        ArgumentCaptor<AuditLogRecord> captor = ArgumentCaptor.forClass(AuditLogRecord.class);
        verify(auditLogService).recordRequired(captor.capture());
        AuditLogRecord record = captor.getValue();
        assertEquals(TENANT.longValue(), record.getTenantId());
        assertEquals(ADMIN, record.getActorId());
        assertEquals("HUMAN", record.getActorType());
        assertEquals(PlatformAuthAudit.MODULE, record.getModule());
        assertEquals(PlatformAuthAudit.ACTION_CONFIG_UPDATED, record.getAction());
        assertEquals("PLATFORM_AUTH_CONFIG", record.getTargetType());
        assertEquals(PlatformAuthAudit.RESULT_SUCCEEDED, record.getDetail().get("result"));
        @SuppressWarnings("unchecked")
        Map<String, Object> beforeSnapshot = (Map<String, Object>) record.getDetail().get("before");
        @SuppressWarnings("unchecked")
        Map<String, Object> afterSnapshot = (Map<String, Object>) record.getDetail().get("after");
        assertEquals(Boolean.TRUE, beforeSnapshot.get("allowPasswordLogin"));
        assertEquals(Boolean.FALSE, afterSnapshot.get("allowPasswordLogin"));
        assertEquals(Boolean.TRUE, afterSnapshot.get("autoRedirectEnabled"));
        assertEquals(7L, afterSnapshot.get("defaultProviderId"));
        assertFalse(record.getDetail().containsKey("errorCode"));
    }

    @Test
    void rejectionIsAuditedWithoutAnAfterSnapshot() {
        when(workspaceMemberDao.findEarliestActiveWorkspaceId(ADMIN)).thenReturn(TENANT);
        PlatformAuthConfigVO before = config(true, true, false, null);

        audit.record(ADMIN, PlatformAuthAudit.ACTION_EMERGENCY_RECOVERY, before, null,
                PlatformAuthAudit.RESULT_REJECTED, "36023");

        ArgumentCaptor<AuditLogRecord> captor = ArgumentCaptor.forClass(AuditLogRecord.class);
        verify(auditLogService).record(captor.capture());
        AuditLogRecord record = captor.getValue();
        assertEquals(PlatformAuthAudit.RESULT_REJECTED, record.getDetail().get("result"));
        assertEquals("36023", record.getDetail().get("errorCode"));
        assertTrue(record.getDetail().containsKey("before"));
        assertFalse(record.getDetail().containsKey("after"));
        verify(auditLogService, never()).recordRequired(any());
    }

    @Test
    void missingWorkspaceAttributionSkipsAuditWithoutFailing() {
        when(workspaceMemberDao.findEarliestActiveWorkspaceId(ADMIN)).thenReturn(null);

        audit.record(ADMIN, PlatformAuthAudit.ACTION_CONFIG_UPDATED, null, config(true, true, false, null),
                PlatformAuthAudit.RESULT_SUCCEEDED, null);

        verifyNoInteractions(auditLogService);
    }

    @Test
    void anonymousOperatorIsSkippedWithoutLookup() {
        audit.record(null, PlatformAuthAudit.ACTION_EMERGENCY_RECOVERY, null, null,
                PlatformAuthAudit.RESULT_REJECTED, "36024");

        verifyNoInteractions(workspaceMemberDao, auditLogService);
    }

    @Test
    void successfulConnectionDeletionIsRequiredAuditedWithConnectionDetails() {
        when(workspaceMemberDao.findEarliestActiveWorkspaceId(ADMIN)).thenReturn(TENANT);
        FederationConnectionVO connection = connection(7L, "员工 SSO", "SAML2", true);

        audit.recordConnectionDeleted(ADMIN, 7L, connection,
                PlatformAuthAudit.RESULT_SUCCEEDED, null);

        ArgumentCaptor<AuditLogRecord> captor = ArgumentCaptor.forClass(AuditLogRecord.class);
        verify(auditLogService).recordRequired(captor.capture());
        AuditLogRecord record = captor.getValue();
        assertEquals(TENANT.longValue(), record.getTenantId());
        assertEquals(ADMIN, record.getActorId());
        assertEquals(PlatformAuthAudit.ACTION_CONNECTION_DELETED, record.getAction());
        assertEquals("FEDERATION_CONNECTION", record.getTargetType());
        assertEquals(7L, record.getTargetId());
        assertEquals(7L, record.getDetail().get("connectionId"));
        assertEquals("员工 SSO", record.getDetail().get("name"));
        assertEquals("SAML2", record.getDetail().get("protocol"));
        assertEquals(Boolean.TRUE, record.getDetail().get("defaultLogin"));
        assertEquals(PlatformAuthAudit.RESULT_SUCCEEDED, record.getDetail().get("result"));
        assertFalse(record.getDetail().containsKey("errorCode"));
    }

    @Test
    void rejectedConnectionDeletionIsAuditedWithoutMissingSnapshotDetails() {
        when(workspaceMemberDao.findEarliestActiveWorkspaceId(ADMIN)).thenReturn(TENANT);

        audit.recordConnectionDeleted(ADMIN, 9L, null,
                PlatformAuthAudit.RESULT_REJECTED, "36013");

        ArgumentCaptor<AuditLogRecord> captor = ArgumentCaptor.forClass(AuditLogRecord.class);
        verify(auditLogService).record(captor.capture());
        AuditLogRecord record = captor.getValue();
        assertEquals(PlatformAuthAudit.RESULT_REJECTED, record.getDetail().get("result"));
        assertEquals("36013", record.getDetail().get("errorCode"));
        assertFalse(record.getDetail().containsKey("name"));
        assertFalse(record.getDetail().containsKey("protocol"));
        assertFalse(record.getDetail().containsKey("defaultLogin"));
        verify(auditLogService, never()).recordRequired(any());
    }

    @Test
    void connectionDeletionAuditIsSkippedWithoutWorkspaceAttribution() {
        when(workspaceMemberDao.findEarliestActiveWorkspaceId(ADMIN)).thenReturn(null);

        audit.recordConnectionDeleted(ADMIN, 7L, connection(7L, "员工 SSO", "SAML2", false),
                PlatformAuthAudit.RESULT_SUCCEEDED, null);

        verifyNoInteractions(auditLogService);
    }

    private static FederationConnectionVO connection(Long id, String name, String protocol, boolean defaultLogin) {
        FederationConnectionVO vo = new FederationConnectionVO();
        vo.setId(id);
        vo.setName(name);
        vo.setProtocol(protocol);
        vo.setDefaultLogin(defaultLogin);
        return vo;
    }

    private static PlatformAuthConfigVO config(boolean registration, boolean password,
                                               boolean autoRedirect, Long defaultProviderId) {
        PlatformAuthConfigVO vo = new PlatformAuthConfigVO();
        vo.setRegistrationEnabled(registration);
        vo.setAllowPasswordLogin(password);
        vo.setAutoRedirectEnabled(autoRedirect);
        vo.setDefaultProviderId(defaultProviderId);
        return vo;
    }
}