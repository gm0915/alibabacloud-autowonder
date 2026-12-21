package com.aliyun.autowonder.integration.wecom;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.time.Duration;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.atomic.AtomicBoolean;

/** JDK WebSocket transport; the default URL is the platform WeCom endpoint and is configurable. */
public class JdkWecomSocketTransport implements WecomSocketTransport {
    private final String url;
    private final WecomWebSocketOpener opener;
    private volatile Adapter opening;
    private volatile WebSocket socket;

    public JdkWecomSocketTransport(String url) {
        this(url, defaultOpener());
    }

    JdkWecomSocketTransport(String url, WecomWebSocketOpener opener) {
        this.url = url;
        this.opener = opener;
    }

    private static WecomWebSocketOpener defaultOpener() {
        HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
        return (uri, listener) -> http.newWebSocketBuilder()
                .connectTimeout(Duration.ofSeconds(10))
                .buildAsync(uri, listener)
                .get();
    }

    @Override
    public void connect(Listener listener) throws Exception {
        Adapter adapter = new Adapter(listener);
        opening = adapter;
        opener.open(URI.create(url), adapter);
    }

    private synchronized boolean acceptOpen(Adapter adapter, WebSocket webSocket) {
        if (opening != adapter) {
            return false;
        }
        opening = null;
        socket = webSocket;
        return true;
    }

    @Override
    public void send(String frame) throws Exception {
        WebSocket current = socket;
        if (current == null) {
            throw new IllegalStateException("WeCom socket is not connected");
        }
        current.sendText(frame, true).get();
    }

    @Override
    public void close() {
        WebSocket current;
        synchronized (this) {
            opening = null;
            current = socket;
            socket = null;
        }
        if (current != null) {
            current.sendClose(WebSocket.NORMAL_CLOSURE, "close");
        }
    }

    /**
     * Forwards fragments in order. The listener must only enqueue work: the JDK delivers the next
     * frame only after this method returns, so blocking here would stop acknowledgement and
     * heartbeat processing too.
     */
    final class Adapter implements WebSocket.Listener {
        private final Listener listener;
        private final StringBuilder buffer = new StringBuilder();
        private final AtomicBoolean terminated = new AtomicBoolean();

        Adapter(Listener listener) {
            this.listener = listener;
        }

        @Override
        public void onOpen(WebSocket webSocket) {
            // The JDK can call onOpen before open returns, and the listener subscribes immediately.
            if (!acceptOpen(this, webSocket)) {
                webSocket.abort();
                return;
            }
            listener.onOpen();
            webSocket.request(1);
        }

        @Override
        public CompletionStage<?> onText(WebSocket webSocket, CharSequence data, boolean last) {
            buffer.append(data);
            if (last) {
                String frame = buffer.toString();
                buffer.setLength(0);
                listener.onText(frame);
            }
            webSocket.request(1);
            return null;
        }

        @Override
        public void onError(WebSocket webSocket, Throwable error) {
            if (terminated.compareAndSet(false, true)) {
                listener.onFailure(error);
            }
        }

        @Override
        public CompletionStage<?> onClose(WebSocket webSocket, int statusCode, String reason) {
            if (terminated.compareAndSet(false, true)) {
                listener.onClose(statusCode, reason);
            }
            return null;
        }
    }
}
