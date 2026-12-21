package com.aliyun.autowonder.auth.federation;

import com.aliyun.autowonder.audit.AuditLogRecord;
import com.aliyun.autowonder.audit.AuditLogService;
import com.aliyun.autowonder.auth.federation.dto.FederationConnectionVO;
import com.aliyun.autowonder.auth.federation.dto.PlatformAuthConfigVO;
import com.aliyun.autowonder.workspace.WorkspaceMemberDao;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 平台登录策略（注册/密码登录/自动跳转/默认连接）变更与管理员救援的审计。
 * 平台级配置没有天然空间归属，tenant_id 取操作人最早加入的活跃空间；
 * 无法归属时跳过并告警，不因审计归属缺失中断业务。
 */
@Component
public class PlatformAuthAudit {

    static final String MODULE = "FEDERATION";
    static final String ACTION_CONFIG_UPDATED = "PLATFORM_AUTH_CONFIG_UPDATED";
    static final String ACTION_EMERGENCY_RECOVERY = "PLATFORM_AUTH_EMERGENCY_RECOVERY";
    static final String ACTION_CONNECTION_DELETED = "FEDERATION_CONNECTION_DELETED";
    static final String RESULT_SUCCEEDED = "SUCCEEDED";
    static final String RESULT_REJECTED = "REJECTED";
    private static final String ACTOR_HUMAN = "HUMAN";
    private static final String TARGET_TYPE_CONFIG = "PLATFORM_AUTH_CONFIG";
    private static final String TARGET_TYPE_CONNECTION = "FEDERATION_CONNECTION";

    private static final Logger log = LoggerFactory.getLogger(PlatformAuthAudit.class);

    private final AuditLogService auditLogService;
    private final WorkspaceMemberDao workspaceMemberDao;

    public PlatformAuthAudit(AuditLogService auditLogService, WorkspaceMemberDao workspaceMemberDao) {
        this.auditLogService = auditLogService;
        this.workspaceMemberDao = workspaceMemberDao;
    }

    public void record(Long operatorId, String action, PlatformAuthConfigVO before,
                       PlatformAuthConfigVO after, String result, String errorCode) {
        Long tenantId = resolveTenantId(operatorId, action, result);
        if (tenantId == null) {
            return;
        }
        AuditLogRecord record = new AuditLogRecord();
        record.setTenantId(tenantId);
        record.setActorId(operatorId);
        record.setActorType(ACTOR_HUMAN);
        record.setModule(MODULE);
        record.setAction(action);
        record.setTargetType(TARGET_TYPE_CONFIG);
        record.setTargetId(PlatformAuthConfigDO.SINGLETON_ID);
        record.setTriggerType("EVENT");
        record.setTriggerSource("WEB");
        record.setEventType(action);
        record.detail("operatorId", operatorId)
                .detail("result", result)
                .detail("errorCode", errorCode);
        Map<String, Object> beforeSnapshot = snapshot(before);
        if (beforeSnapshot != null) {
            record.detail("before", beforeSnapshot);
        }
        Map<String, Object> afterSnapshot = snapshot(after);
        if (afterSnapshot != null) {
            record.detail("after", afterSnapshot);
        }
        if (RESULT_SUCCEEDED.equals(result)) {
            auditLogService.recordRequired(record);
        } else {
            auditLogService.record(record);
        }
    }

    /** 登录连接删除（成功或拒绝）；连接快照缺失时只记录 id 与结果。 */
    public void recordConnectionDeleted(Long operatorId, Long connectionId,
                                        FederationConnectionVO connection, String result, String errorCode) {
        Long tenantId = resolveTenantId(operatorId, ACTION_CONNECTION_DELETED, result);
        if (tenantId == null) {
            return;
        }
        AuditLogRecord record = new AuditLogRecord();
        record.setTenantId(tenantId);
        record.setActorId(operatorId);
        record.setActorType(ACTOR_HUMAN);
        record.setModule(MODULE);
        record.setAction(ACTION_CONNECTION_DELETED);
        record.setTargetType(TARGET_TYPE_CONNECTION);
        record.setTargetId(connectionId);
        record.setTriggerType("EVENT");
        record.setTriggerSource("WEB");
        record.setEventType(ACTION_CONNECTION_DELETED);
        record.detail("operatorId", operatorId)
                .detail("connectionId", connectionId)
                .detail("result", result)
                .detail("errorCode", errorCode);
        if (connection != null) {
            record.detail("name", connection.getName())
                    .detail("protocol", connection.getProtocol())
                    .detail("defaultLogin", connection.getDefaultLogin());
        }
        if (RESULT_SUCCEEDED.equals(result)) {
            auditLogService.recordRequired(record);
        } else {
            auditLogService.record(record);
        }
    }

    /** 平台级操作没有天然空间归属：取操作人最早加入的活跃空间，取不到则告警跳过审计。 */
    private Long resolveTenantId(Long operatorId, String action, String result) {
        Long tenantId = operatorId == null ? null
                : workspaceMemberDao.findEarliestActiveWorkspaceId(operatorId);
        if (tenantId == null) {
            log.warn("platform auth audit skipped action={} operatorId={} result={}",
                    action, operatorId, result);
        }
        return tenantId;
    }

    private static Map<String, Object> snapshot(PlatformAuthConfigVO vo) {
        if (vo == null) {
            return null;
        }
        Map<String, Object> values = new LinkedHashMap<>();
        values.put("registrationEnabled", vo.getRegistrationEnabled());
        values.put("allowPasswordLogin", vo.getAllowPasswordLogin());
        values.put("autoRedirectEnabled", vo.getAutoRedirectEnabled());
        values.put("defaultProviderId", vo.getDefaultProviderId());
        return values;
    }
}