package com.aliyun.autowonder.mcp;

import com.aliyun.autowonder.access.WorkspaceAccessLevel;
import com.aliyun.autowonder.conversation.*;
import com.aliyun.autowonder.user.*;
import com.aliyun.autowonder.runtimeinstance.ManagedProtocol.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ConversationExecutionFenceTest {
    @org.junit.jupiter.params.ParameterizedTest @org.junit.jupiter.params.provider.ValueSource(strings={"WORKITEM_PRD","WORKITEM_CLARIFICATION"})
    void exactManagedFenceDoesNotReplaceSenderAttemptOrWorkerConstraints(String channel) {
        var conversations=mock(AgentConversationDao.class);var turns=mock(AgentConversationTurnDao.class);var users=mock(UserDao.class);
        var tokens=new ConversationMcpTokenService(null,conversations,turns,users);
        var conversation=new AgentConversationDO();conversation.setId(30L);conversation.setTenantId(7L);conversation.setAgentId(9L);
        conversation.setAgentVersionId(50L);conversation.setExecutorId(20L);conversation.setStatus("ACTIVE");conversation.setChannel(channel);
        var turn=new AgentConversationTurnDO();turn.setId(40L);turn.setTenantId(7L);turn.setConversationId(30L);turn.setDirection("IN");
        turn.setStatus("PROCESSING");turn.setSubmittedUserId(100L);turn.setDispatchAttempt(2);turn.setOwnerExecutorId(20L);turn.setOwnerWorkerGeneration(4L);turn.setExecutionEpoch(3L);
        when(conversations.findById(7L,30L)).thenReturn(conversation);when(turns.findByConversationTurn(7L,30L,40L)).thenReturn(turn);
        when(turns.findManagedById(7L,40L)).thenReturn(turn);when(users.findById(100L)).thenReturn(new UserDO());
        var scope=new McpAccessTokenService.ExecutionScope(30,40,2,20,9,50);
        var instance=new InstanceRef("installation",Decimal.of(10),Decimal.of(7),Decimal.of(7));
        var fence=new ExecutionFence(Decimal.of(20),Decimal.of(4),Decimal.of(3),null,Decimal.of(40),Decimal.of(2));
        var principal=new McpAccessTokenService.Principal(7L,100,30,WorkspaceAccessLevel.READ_WRITE,McpAccessTokenService.CredentialType.CONVERSATION,scope,new McpAccessTokenService.ManagedExecution(instance,fence));
        assertEquals(principal.managedExecution(),tokens.validateExecution(principal).managedExecution());
        turn.setOwnerWorkerGeneration(5L);
        assertThrows(com.aliyun.autowonder.common.error.BizException.class,()->tokens.validateExecution(principal));
        turn.setOwnerWorkerGeneration(4L);turn.setDispatchAttempt(3);
        assertThrows(com.aliyun.autowonder.common.error.BizException.class,()->tokens.validateExecution(principal));
        turn.setDispatchAttempt(2);turn.setSubmittedUserId(101L);
        assertThrows(com.aliyun.autowonder.common.error.BizException.class,()->tokens.validateExecution(principal));
    }
}
