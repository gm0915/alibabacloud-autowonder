package com.aliyun.autowonder.integration.wecom;

import com.aliyun.autowonder.agent.AgentDao;
import com.aliyun.autowonder.common.error.BizException;
import com.aliyun.autowonder.common.error.ErrorCode;
import com.aliyun.autowonder.im.ImChannelIdentityGuard;
import com.aliyun.autowonder.im.ImGroupIds;
import com.aliyun.autowonder.im.PlatformImChannelConfigDO;
import com.aliyun.autowonder.im.PlatformImChannelConfigService;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.util.List;
import java.util.Objects;

/**
 * Workspace WeCom group bindings. A binding only stores the external group and the agent: the bot
 * identity and secret come from the single platform notification row.
 */
@Service
public class WecomBindingService {
    public record Request(String groupId, Long agentId, String status, Integer version) {
    }

    private static final String ENABLED = "ENABLED";
    private static final String DISABLED = "DISABLED";

    private final WecomBindingDao dao;
    private final AgentDao agents;
    private final PlatformImChannelConfigService imConfigs;
    private final ImChannelIdentityGuard identityGuard;

    public WecomBindingService(WecomBindingDao dao, AgentDao agents,
                               PlatformImChannelConfigService imConfigs,
                               ImChannelIdentityGuard identityGuard) {
        this.dao = dao;
        this.agents = agents;
        this.imConfigs = imConfigs;
        this.identityGuard = identityGuard;
    }

    public List<WecomBinding> list(Long tenantId) {
        return dao.list(tenantId);
    }

    public WecomBinding get(Long tenantId, Long id) {
        WecomBinding row = dao.find(tenantId, id);
        if (row == null) {
            throw BizException.keyed(ErrorCode.NOT_FOUND, "integration.wecom_binding_missing",
                    new Object[0], "企业微信绑定不存在");
        }
        return row;
    }

    @Transactional
    public WecomBinding save(Long tenantId, Long userId, Long id, Request request) {
        if (request == null) {
            throw invalid("integration.wecom_agent_required", new Object[0], "请选择数字人");
        }
        return id == null ? create(tenantId, userId, request) : update(tenantId, userId, id, request);
    }

    private WecomBinding create(Long tenantId, Long userId, Request request) {
        imConfigs.lockSelection();
        PlatformImChannelConfigDO config = requireReadyConfig();
        String group = ImGroupIds.normalize("WECOM", request.groupId());
        requireAvailableAgent(tenantId, request.agentId());
        identityGuard.assertGroupAvailable("WECOM", config.getId(), group, null);
        WecomBinding row = new WecomBinding();
        row.setTenantId(tenantId);
        row.setPlatformConfigId(config.getId());
        row.setGroupId(group);
        row.setAgentId(request.agentId());
        row.setRouteVersion(0L);
        row.setStatus(normalizeStatus(request.status(), ENABLED));
        row.setCreatorId(userId);
        row.setModifierId(userId);
        try {
            dao.insert(row);
        } catch (DuplicateKeyException e) {
            throw groupConflict();
        }
        return row;
    }

    private WecomBinding update(Long tenantId, Long userId, Long id, Request request) {
        WecomBinding row = get(tenantId, id);
        imConfigs.lockSelection();
        if (request.version() == null || !request.version().equals(row.getVersion())) {
            throw conflict();
        }
        Long nextAgentId = request.agentId() == null ? row.getAgentId() : request.agentId();
        requireAvailableAgent(tenantId, nextAgentId);
        String group = StringUtils.hasText(request.groupId())
                ? ImGroupIds.normalize("WECOM", request.groupId()) : row.getGroupId();
        boolean groupChanged = !group.equals(row.getGroupId());
        if (groupChanged) {
            identityGuard.assertGroupAvailable("WECOM", row.getPlatformConfigId(), group, row.getId());
        }
        String status = StringUtils.hasText(request.status())
                ? normalizeStatus(request.status(), row.getStatus()) : row.getStatus();
        boolean routingChanged = groupChanged
                || !Objects.equals(row.getAgentId(), nextAgentId)
                || !Objects.equals(row.getStatus(), status);
        row.setGroupId(group);
        row.setAgentId(nextAgentId);
        row.setStatus(status);
        row.setRouteVersion(nextRouteVersion(row.getRouteVersion(), routingChanged));
        row.setModifierId(userId);
        try {
            if (dao.update(row) != 1) {
                throw conflict();
            }
        } catch (DuplicateKeyException duplicate) {
            // Re-binding onto a group another binding already owns is a conflict, not a failure.
            throw groupConflict();
        }
        row.setVersion(row.getVersion() + 1);
        return row;
    }

    public void delete(Long tenantId, Long id) {
        get(tenantId, id);
        dao.delete(tenantId, id);
    }

    public WecomBinding findShared(Long platformConfigId, String groupId) {
        return dao.findSharedByConfigAndGroup(platformConfigId, groupId);
    }

    /** A callback bot authenticates with Token and EncodingAESKey, even without a Bot ID. */
    public PlatformImChannelConfigDO requireReadyConfig() {
        PlatformImChannelConfigDO config = imConfigs.findNotify("WECOM");
        if (config == null || !Integer.valueOf(1).equals(config.getEnabled())
                || (PlatformImChannelConfigService.isLongConnection(config)
                    && !StringUtils.hasText(config.getAppKey()))
                || !StringUtils.hasText(config.getCredentialRef())) {
            throw invalid("integration.group_chat_not_configured", new Object[0],
                    "平台尚未配置可用的企业微信机器人");
        }
        return config;
    }

    private void requireAvailableAgent(Long tenantId, Long agentId) {
        if (agentId == null) {
            throw invalid("integration.wecom_agent_required", new Object[0], "请选择数字人");
        }
        var agent = agents.findById(agentId);
        if (agent == null || !tenantId.equals(agent.getTenantId())
                || Integer.valueOf(1).equals(agent.getIsDeleted())) {
            throw invalid("integration.wecom_agent_unavailable", new Object[0],
                    "数字人不属于当前项目或已删除");
        }
    }

    static String normalizeStatus(String status, String fallback) {
        String value = StringUtils.hasText(status) ? status.trim() : fallback;
        if (!List.of(ENABLED, DISABLED).contains(value)) {
            throw invalid("integration.wecom_status_invalid", new Object[0], "绑定状态不正确");
        }
        return value;
    }

    private static long nextRouteVersion(Long current, boolean changed) {
        long version = current == null ? 0 : current;
        return changed ? version + 1 : version;
    }

    private static BizException invalid(String key, Object[] args, String diagnostic) {
        return BizException.keyed(ErrorCode.PARAM_INVALID, key, args, diagnostic);
    }

    private static BizException conflict() {
        return BizException.keyed(ErrorCode.CONFLICT, "integration.wecom_binding_changed",
                new Object[0], "绑定已被修改，请刷新后重试");
    }

    private static BizException groupConflict() {
        return BizException.keyed(ErrorCode.CONFLICT, "integration.group_already_bound",
                new Object[0], "该群已绑定到数字人，请先解除原绑定");
    }
}
