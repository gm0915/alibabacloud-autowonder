package com.aliyun.autowonder.websocket;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import javax.websocket.Session;
import javax.websocket.CloseReason;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class SessionRegistryTest {

    private SessionRegistry registry;

    @BeforeEach
    void setUp() {
        registry = new SessionRegistry();
    }

    @Test
    void containerSocketIdCanRepeatBeforeTheOldRedisMarkerExpires() {
        var ws1 = mock(Session.class);
        var ws2 = mock(Session.class);
        when(ws1.getId()).thenReturn("0");
        when(ws2.getId()).thenReturn("0");
        var old = new ExecutorSession(1L, 10L, 100L, ws1);
        var fresh = new ExecutorSession(1L, 10L, 100L, ws2);
        var oldKey = com.aliyun.autowonder.executor.ExecutorDispatchSnapshot.closedSessionKey(1L, old.getSessionId());
        var freshKey = com.aliyun.autowonder.executor.ExecutorDispatchSnapshot.closedSessionKey(1L, fresh.getSessionId());
        org.junit.jupiter.api.Assertions.assertNotEquals(oldKey, freshKey);
        registry.register(fresh);
        assertNull(registry.removeBySessionId(old.getSessionId()));
        assertTrue(registry.isCurrent(fresh));
    }

    @Test
    void registerAndFindByExecutorId() {
        Session ws = mock(Session.class);
        ExecutorSession es = new ExecutorSession(1L, 10L, 100L, ws);
        registry.register(es);

        ExecutorSession found = registry.findByExecutorId(1L);
        assertNotNull(found);
        assertEquals(10L, found.getAgentId());
        assertEquals(ws, found.getSession());
    }

    @Test
    void removeBySessionId() {
        Session ws = mock(Session.class);
        ExecutorSession es = new ExecutorSession(1L, 10L, 100L, ws);
        registry.register(es);

        registry.removeBySessionId(es.getSessionId());
        assertNull(registry.findByExecutorId(1L));
    }

    @Test
    void duplicateExecutorReplacesOld() throws Exception {
        Session ws1 = mock(Session.class);
        Session ws2 = mock(Session.class);

        var first = new ExecutorSession(1L, 10L, 100L, ws1);
        registry.register(first);
        registry.register(new ExecutorSession(1L, 10L, 100L, ws2));

        ExecutorSession found = registry.findByExecutorId(1L);
        assertEquals(ws2, found.getSession());
        assertTrue(found.consumeReplacementRecoveryPending());
        assertFalse(found.consumeReplacementRecoveryPending());
        assertFalse(registry.isCurrent(new ExecutorSession(1L, 10L, 100L, ws1)));
        assertTrue(registry.isCurrent(found));

        ArgumentCaptor<CloseReason> closeReason = ArgumentCaptor.forClass(CloseReason.class);
        verify(ws1).close(closeReason.capture());
        assertEquals(SessionRegistry.EXECUTOR_REPLACED_CLOSE_CODE,
                closeReason.getValue().getCloseCode().getCode());
        assertEquals(SessionRegistry.EXECUTOR_REPLACED_REASON,
                closeReason.getValue().getReasonPhrase());

        assertNull(registry.removeBySessionId(first.getSessionId()));
        assertEquals(ws2, registry.findByExecutorId(1L).getSession());
        assertEquals(ws2, registry.removeBySessionId(found.getSessionId()).getSession());
    }

    @Test
    void findBySessionId() {
        Session ws = mock(Session.class);
        ExecutorSession es = new ExecutorSession(1L, 10L, 100L, ws);
        registry.register(es);

        ExecutorSession found = registry.findBySessionId(es.getSessionId());
        assertNotNull(found);
        assertEquals(1L, found.getExecutorId());
    }
}
