package com.aliyun.autowonder.conversation;

import com.aliyun.autowonder.agent.AgentEnvironmentVariableRefDao;
import com.aliyun.autowonder.dispatch.ExecutorProtocolFeatures;
import com.aliyun.autowonder.dispatch.ExecutorSelector;
import org.springframework.stereotype.Component;

/** Applies agent-version wire requirements before a conversation selects its executor. */
@Component
public class ConversationExecutorRouter {
    private final AgentEnvironmentVariableRefDao refs;
    private final ExecutorSelector selector;
    private com.aliyun.autowonder.runtimeinstance.ProviderBindingPolicy bindingPolicy;
    @org.springframework.beans.factory.annotation.Autowired
    public void setBindingPolicy(com.aliyun.autowonder.runtimeinstance.ProviderBindingPolicy value) { bindingPolicy=value; }
    public boolean isManagedContinuation(AgentConversationDO conversation) {
        return bindingPolicy!=null && bindingPolicy.continuationOwner(conversation)!=null;
    }
    public Long selectContinuation(AgentConversationDO conversation, boolean platform) {
        if(bindingPolicy==null) throw new IllegalStateException("provider policy unavailable");
        Long owner=bindingPolicy.continuationOwner(conversation);
        if(owner==null) throw new IllegalStateException("managed continuation required");
        var bindings=refs.listByVersion(conversation.getTenantId(),conversation.getAgentVersionId());
        String required=platform?ConversationProtocolFeatures.TURN_EVENT:null;
        if(bindings!=null && !bindings.isEmpty()) required=required==null?ExecutorProtocolFeatures.AGENT_ENVIRONMENT_VARIABLES_V1:required+","+ExecutorProtocolFeatures.AGENT_ENVIRONMENT_VARIABLES_V1;
        return selector.selectContinuation(conversation.getAgentId(),owner,required);
    }


    public ConversationExecutorRouter(AgentEnvironmentVariableRefDao refs,
            ExecutorSelector selector) {
        this.refs = refs;
        this.selector = selector;
    }

    public Long select(long tenantId, long agentId, long agentVersionId,
            Long preferredExecutorId) {
        var bindings = refs.listByVersion(tenantId, agentVersionId);
        String required=bindings==null || bindings.isEmpty()?null:ExecutorProtocolFeatures.AGENT_ENVIRONMENT_VARIABLES_V1;
        if(bindingPolicy!=null) return selector.selectNewExecution(new ExecutorSelector.TaskRequirements(agentId,preferredExecutorId,required,java.util.Set.of("conversation")));
        return required==null?selector.select(agentId,preferredExecutorId):selector.select(agentId,preferredExecutorId,required);
    }
    public Long selectPlatform(long tenantId, long agentId, long agentVersionId, Long preferredExecutorId) {
        var bindings = refs.listByVersion(tenantId, agentVersionId);
        String required = ConversationProtocolFeatures.TURN_EVENT;
        if (bindings != null && !bindings.isEmpty()) required += "," + ExecutorProtocolFeatures.AGENT_ENVIRONMENT_VARIABLES_V1;
        if(bindingPolicy!=null) return selector.selectNewExecution(new ExecutorSelector.TaskRequirements(agentId,preferredExecutorId,required,java.util.Set.of("conversation")));
        return selector.select(agentId, preferredExecutorId, required);
    }

    public boolean canStartPlatform(long tenant,long agent,long version) {
        var bindings=refs.listByVersion(tenant,version);
        String required=ConversationProtocolFeatures.TURN_EVENT;
        if(bindings!=null && !bindings.isEmpty()) required+=","+ExecutorProtocolFeatures.AGENT_ENVIRONMENT_VARIABLES_V1;
        return selector.canStartNewExecution(new ExecutorSelector.TaskRequirements(agent,null,required,java.util.Set.of("conversation")));
    }
    /** Same route requirements as selection, without permission to dispatch. */
    public boolean canQueueOnOwner(long tenantId, long agentId, long agentVersionId,
            Long ownerExecutorId, boolean platform) {
        var bindings = refs.listByVersion(tenantId, agentVersionId);
        String required = platform ? ConversationProtocolFeatures.TURN_EVENT : null;
        if (bindings != null && !bindings.isEmpty()) {
            required = required == null ? ExecutorProtocolFeatures.AGENT_ENVIRONMENT_VARIABLES_V1
                    : required + "," + ExecutorProtocolFeatures.AGENT_ENVIRONMENT_VARIABLES_V1;
        }
        return selector.canQueueOnOwner(agentId, ownerExecutorId, required);
    }

    /** Establish a new restricted Chief owner without granting continuation-only permissions. */
    public boolean canQueueNewPlatformOnOwner(long tenantId, long agentId, long agentVersionId,
            Long executorId) {
        var bindings = refs.listByVersion(tenantId, agentVersionId);
        String required = ConversationProtocolFeatures.TURN_EVENT;
        if (bindings != null && !bindings.isEmpty()) {
            required += "," + ExecutorProtocolFeatures.AGENT_ENVIRONMENT_VARIABLES_V1;
        }
        return selector.canQueueNewOnOwner(agentId, executorId, required);
    }

}
