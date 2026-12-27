package com.aliyun.autowonder.websocket;

import org.junit.jupiter.api.Test;

import javax.websocket.Session;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

class ExecutorWsEndpointTest {
    @Test
    void retiredCancellationNeverRegistersPresenceOrRoutesInboundBusinessFrames() throws Exception {
        var context = new org.springframework.context.support.GenericApplicationContext();
        var auth = mock(ExecutorWsAuthenticator.class);
        var cancellation = mock(RetiredQcaCancellation.class);
        var registry = mock(SessionRegistry.class);
        var presence = mock(PresenceManager.class);
        var router = mock(InboundFrameRouter.class);
        var principal = new RetiredQcaCancellation.Principal(100, 9, 8, 3, "original");
        org.mockito.Mockito.when(auth.authenticate(9L, "worker", "3")).thenReturn(ExecutorWsAuthenticator.AuthResult.fail());
        org.mockito.Mockito.when(cancellation.authenticate(9L, "worker", "3")).thenReturn(principal);
        String frame = "{\"type\":\"TASK_PAUSE\",\"dispatchId\":12,\"cancel\":true}";
        org.mockito.Mockito.when(cancellation.frames(principal)).thenReturn(java.util.List.of(frame));
        context.registerBean(ExecutorWsAuthenticator.class, () -> auth);
        context.registerBean(RetiredQcaCancellation.class, () -> cancellation);
        context.registerBean(SessionRegistry.class, () -> registry);
        context.registerBean(PresenceManager.class, () -> presence);
        context.registerBean(InboundFrameRouter.class, () -> router);
        context.refresh(); new WsSpringContext().setApplicationContext(context);
        var socket = mock(Session.class);
        var remote = mock(javax.websocket.RemoteEndpoint.Basic.class);
        org.mockito.Mockito.when(socket.getBasicRemote()).thenReturn(remote);
        org.mockito.Mockito.when(socket.getRequestParameterMap()).thenReturn(java.util.Map.of(
                "token", java.util.List.of("worker"), "executorId", java.util.List.of("9"),
                "workerGeneration", java.util.List.of("3")));
        try {
            var endpoint = new ExecutorWsEndpoint();
            endpoint.onOpen(socket);
            endpoint.onMessage("{\"type\":\"TASK_RESULT\"}", socket);
            endpoint.onMessage("{\"type\":\"HEARTBEAT\"}", socket);
            endpoint.onClose(socket);
            verify(remote).sendText(frame);
            org.mockito.Mockito.verifyNoInteractions(registry, presence, router);
        } finally { new WsSpringContext().setApplicationContext(null); context.close(); }
    }

    @Test
    void deletionWinningAfterAuthenticationClosesTheNewlyAttachedSocket() throws Exception {
        var context=new org.springframework.context.support.GenericApplicationContext();
        var auth=mock(ExecutorWsAuthenticator.class);var registry=new SessionRegistry();var presence=mock(PresenceManager.class);
        org.mockito.Mockito.when(auth.authenticate(9L,"worker")).thenReturn(ExecutorWsAuthenticator.AuthResult.success(9L,5L,100L));
        org.mockito.Mockito.when(auth.isCurrent(org.mockito.ArgumentMatchers.any())).thenReturn(false);
        org.mockito.Mockito.when(presence.announceSession(org.mockito.ArgumentMatchers.eq(9L), org.mockito.ArgumentMatchers.anyString())).thenReturn(true);
        context.registerBean(ExecutorWsAuthenticator.class,()->auth);context.registerBean(SessionRegistry.class,()->registry);context.registerBean(PresenceManager.class,()->presence);
        context.registerBean(com.aliyun.autowonder.guidance.GuidanceService.class,()->mock(com.aliyun.autowonder.guidance.GuidanceService.class));
        context.refresh();new WsSpringContext().setApplicationContext(context);
        var socket=mock(Session.class);org.mockito.Mockito.when(socket.getId()).thenReturn("socket");
        org.mockito.Mockito.when(socket.getRequestParameterMap()).thenReturn(java.util.Map.of("token",java.util.List.of("worker"),"executorId",java.util.List.of("9")));
        try {
            new ExecutorWsEndpoint().onOpen(socket);
            org.junit.jupiter.api.Assertions.assertNull(registry.findByExecutorId(9L));
            verify(socket).close(org.mockito.ArgumentMatchers.any(javax.websocket.CloseReason.class));verify(presence).unregister(9L,5L);
        } finally {new WsSpringContext().setApplicationContext(null);context.close();}
    }

    @Test
    void configuresTextMessageBufferAboveRuntimeFrameBudget() {
        Session session = mock(Session.class);

        ExecutorWsEndpoint.configureMessageLimits(session);

        verify(session).setMaxTextMessageBufferSize(1024 * 1024);
    }

    @Test
    void isolatesInboundFrameRoutingFailureFromWebSocketContainer() {
        ExecutorSession executor = mock(ExecutorSession.class);
        InboundFrameRouter router = mock(InboundFrameRouter.class);
        doThrow(new IllegalStateException("temporary workflow failure"))
                .when(router).route(executor, "result");

        assertDoesNotThrow(() -> ExecutorWsEndpoint.routeSafely(executor, "result", router));

        verify(router).route(executor, "result");
    }
}
