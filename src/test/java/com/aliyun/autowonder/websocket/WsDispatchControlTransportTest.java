package com.aliyun.autowonder.websocket;

import com.aliyun.autowonder.dispatch.DispatchDO;
import com.aliyun.autowonder.redis.RedisManager;
import org.junit.jupiter.api.Test;

import javax.websocket.RemoteEndpoint;
import javax.websocket.Session;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class WsDispatchControlTransportTest {

    @Test void managedStopCarriesExactStoredFenceWithoutRequiringUnexpiredLease() {
        var redis=mock(RedisManager.class); var ownership=mock(com.aliyun.autowonder.dispatch.ExecutionOwnershipService.class);
        var sender=new WsDispatchControlTransport(mock(SessionRegistry.class),redis); sender.setExecutionOwnership(ownership);
        var row=new DispatchDO(); row.setTenantId(1L); row.setExecutorId(7L); row.setId(55L);
        when(ownership.isManagedBinding(1,7)).thenReturn(true);
        var fence=new com.aliyun.autowonder.runtimeinstance.ManagedProtocol.ExecutionFence(com.aliyun.autowonder.runtimeinstance.ManagedProtocol.Decimal.of(7),com.aliyun.autowonder.runtimeinstance.ManagedProtocol.Decimal.of(3),com.aliyun.autowonder.runtimeinstance.ManagedProtocol.Decimal.of(4),com.aliyun.autowonder.runtimeinstance.ManagedProtocol.Decimal.of(55),null,com.aliyun.autowonder.runtimeinstance.ManagedProtocol.Decimal.of(1));
        when(ownership.currentFence(1,55L,null)).thenReturn(fence); sender.stop(row);
        verify(redis).publish(anyString(),argThat(frame->frame.contains("\"executionEpoch\":\"4\"") && frame.contains("\"cancel\":true")));
    }

    @Test
    void sendsPauseToTheOwningExecutor() throws Exception {
        SessionRegistry registry = mock(SessionRegistry.class);
        RedisManager redis = mock(RedisManager.class);
        Session session = mock(Session.class);
        RemoteEndpoint.Basic basic = mock(RemoteEndpoint.Basic.class);
        when(session.isOpen()).thenReturn(true);
        when(session.getBasicRemote()).thenReturn(basic);
        when(registry.findByExecutorId(7L))
                .thenReturn(new ExecutorSession(7L, 400L, 100L, session));
        WsDispatchControlTransport transport = new WsDispatchControlTransport(registry, redis);
        DispatchDO dispatch = new DispatchDO();
        dispatch.setId(55L);
        dispatch.setExecutorId(7L);

        transport.pause(dispatch);

        verify(basic).sendText(argThat(frame -> frame.contains("\"type\":\"TASK_PAUSE\"")
                && frame.contains("\"dispatchId\":55")
                && frame.contains("\"executorId\":7") && !frame.contains("\"cancel\"")));
        verify(redis, never()).publish(anyString(), anyString());
    }

    @Test
    void publishesPauseWhenExecutorIsConnectedToAnotherNode() {
        SessionRegistry registry = mock(SessionRegistry.class);
        RedisManager redis = mock(RedisManager.class);
        when(registry.findByExecutorId(7L)).thenReturn(null);
        WsDispatchControlTransport transport = new WsDispatchControlTransport(registry, redis);
        DispatchDO dispatch = new DispatchDO();
        dispatch.setId(55L);
        dispatch.setExecutorId(7L);

        transport.pause(dispatch);

        verify(redis).publish(eq(WsDispatchTransport.BROADCAST_CHANNEL), argThat(frame ->
                frame.contains("\"type\":\"TASK_PAUSE\"")
                        && frame.contains("\"dispatchId\":55")));
    }

    @Test
    void terminalStopPreservesLegacyFrameAndAddsCancellationIntent() {
        SessionRegistry registry = mock(SessionRegistry.class);
        RedisManager redis = mock(RedisManager.class);
        WsDispatchControlTransport transport = new WsDispatchControlTransport(registry, redis);
        DispatchDO dispatch = new DispatchDO();
        dispatch.setId(55L);
        dispatch.setExecutorId(7L);
        transport.stop(dispatch);
        verify(redis).publish(eq(WsDispatchTransport.BROADCAST_CHANNEL), argThat(frame ->
                frame.contains("\"type\":\"TASK_PAUSE\"") && frame.contains("\"cancel\":true")
                        && frame.contains("\"dispatchId\":55") && frame.contains("\"executorId\":7")));
    }
}
