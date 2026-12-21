package com.aliyun.autowonder.integration.wecom;

import org.junit.jupiter.api.Test;

import java.net.http.WebSocket;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class JdkWecomSocketTransportTest {

    @Test
    void canSubscribeInOnOpenBeforeTheOpenerReturns() throws Exception {
        WebSocket socket = mock(WebSocket.class);
        String subscription = WecomProtocol.subscribeFrame("bot", "test-secret");
        when(socket.sendText(subscription, true))
                .thenReturn(CompletableFuture.completedFuture(socket));
        when(socket.sendText("frame", true))
                .thenReturn(CompletableFuture.completedFuture(socket));
        List<String> opened = new ArrayList<>();
        JdkWecomSocketTransport transport = new JdkWecomSocketTransport("wss://openws.work.weixin.qq.com",
                (uri, listener) -> {
                    opened.add(uri.toString());
                    listener.onOpen(socket);
                    return socket;
                });
        WecomSocketTransport.Listener listener = mock(WecomSocketTransport.Listener.class);
        doAnswer(invocation -> {
            transport.send(subscription);
            return null;
        }).when(listener).onOpen();

        transport.connect(listener);
        assertEquals(List.of("wss://openws.work.weixin.qq.com"), opened);
        verify(socket).sendText(subscription, true);
        verify(socket).request(1);

        transport.send("frame");
        verify(socket).sendText("frame", true);

        transport.close();
        verify(socket).sendClose(WebSocket.NORMAL_CLOSURE, "close");
        transport.close();
        verify(socket).sendClose(WebSocket.NORMAL_CLOSURE, "close");
    }

    @Test
    void closingInOnOpenDoesNotReopenTheSocketWhenConnectReturns() throws Exception {
        WebSocket socket = mock(WebSocket.class);
        JdkWecomSocketTransport transport = new JdkWecomSocketTransport("wss://example.invalid",
                (uri, listener) -> {
                    listener.onOpen(socket);
                    return socket;
                });
        WecomSocketTransport.Listener listener = mock(WecomSocketTransport.Listener.class);
        doAnswer(invocation -> {
            transport.close();
            return null;
        }).when(listener).onOpen();

        transport.connect(listener);

        verify(socket).sendClose(WebSocket.NORMAL_CLOSURE, "close");
        assertThrows(IllegalStateException.class, () -> transport.send("frame"));
    }

    @Test
    void ignoresLateOpenAfterClose() throws Exception {
        WebSocket socket = mock(WebSocket.class);
        List<WebSocket.Listener> callbacks = new ArrayList<>();
        JdkWecomSocketTransport transport = new JdkWecomSocketTransport("wss://example.invalid",
                (uri, callback) -> {
                    callbacks.add(callback);
                    return socket;
                });
        WecomSocketTransport.Listener listener = mock(WecomSocketTransport.Listener.class);

        transport.connect(listener);
        transport.close();
        callbacks.getFirst().onOpen(socket);

        verify(listener, never()).onOpen();
        verify(socket).abort();
        assertThrows(IllegalStateException.class, () -> transport.send("frame"));
    }

    @Test
    void sendingWithoutAConnectionFails() {
        JdkWecomSocketTransport transport = new JdkWecomSocketTransport("wss://example.invalid",
                (uri, listener) -> mock(WebSocket.class));

        assertThrows(IllegalStateException.class, () -> transport.send("frame"));
    }

    @Test
    void adapterBuffersFragmentsAndForwardsErrors() {
        WebSocket socket = mock(WebSocket.class);
        WecomSocketTransport.Listener listener = mock(WecomSocketTransport.Listener.class);
        JdkWecomSocketTransport.Adapter adapter = adapterFor(listener);

        adapter.onText(socket, "a", false);
        adapter.onText(socket, "b", true);
        adapter.onError(socket, new IllegalStateException("boom"));

        verify(listener).onText("ab");
        verify(listener).onFailure(org.mockito.ArgumentMatchers.any());
        verify(socket, never()).sendText(anyString(), org.mockito.ArgumentMatchers.anyBoolean());
    }

    @Test
    void adapterForwardsServerCloseExactlyOnce() {
        WebSocket socket = mock(WebSocket.class);
        WecomSocketTransport.Listener listener = mock(WecomSocketTransport.Listener.class);
        JdkWecomSocketTransport.Adapter adapter = adapterFor(listener);

        adapter.onClose(socket, 1000, "bye");
        adapter.onClose(socket, 1001, "again");
        adapter.onError(socket, new IllegalStateException("late error"));

        verify(listener).onClose(1000, "bye");
        verify(listener, never()).onClose(1001, "again");
        verify(listener, never()).onFailure(org.mockito.ArgumentMatchers.any());
    }

    @Test
    void factoryCreatesTheJdkTransport() {
        WecomSocketTransport transport = new WecomSocketTransportFactory().create("wss://example.invalid");
        assertInstanceOf(JdkWecomSocketTransport.class, transport);
    }

    private static JdkWecomSocketTransport.Adapter adapterFor(WecomSocketTransport.Listener listener) {
        return new JdkWecomSocketTransport("wss://example.invalid").new Adapter(listener);
    }
}
