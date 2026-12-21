package com.aliyun.autowonder.dispatch;

import com.aliyun.autowonder.agent.AgentDO;
import com.aliyun.autowonder.agent.AgentDao;
import org.springframework.stereotype.Component;

import java.util.List;

@Component
public class AgentRoleResolver {

    private final AgentDao agentDao;

    public AgentRoleResolver(AgentDao agentDao) {
        this.agentDao = agentDao;
    }

    /** Online agents whose online version role_code matches, ordered by agent id. */
    public List<AgentDO> resolveOnlineAgents(long tenantId, String roleCode) {
        if (roleCode == null || roleCode.isBlank()) {
            return List.of();
        }
        List<AgentDO> matches = agentDao.findOnlineByRoleCode(tenantId, roleCode.trim());
        return matches == null ? List.of() : matches;
    }

    /** First online agent id whose online version role_code matches, or null. */
    public Long resolveOnlineAgentId(long tenantId, String roleCode) {
        List<AgentDO> matches = resolveOnlineAgents(tenantId, roleCode);
        if (matches.isEmpty()) {
            return null;
        }
        return matches.get(0).getId();
    }
}
