package com.aliyun.autowonder.integration.feishu;

import com.lark.oapi.event.EventDispatcher;

import java.util.function.Consumer;

/**
 * The Lark SDK dispatches persistent-connection events as the same JSON body used by the HTTP
 * callback. This dispatcher hands those bytes to the shared Feishu processing path and bypasses
 * the HTTP-only signature/decrypt validation, which the SDK has already performed on the socket.
 */
final class FeishuRawEventDispatcher extends EventDispatcher {
    private final Consumer<byte[]> eventSink;

    FeishuRawEventDispatcher(Consumer<byte[]> eventSink) {
        super(new EventDispatcher.Builder("", ""));
        this.eventSink = eventSink;
    }

    @Override
    public Object doWithoutValidation(byte[] payload) throws Throwable {
        eventSink.accept(payload);
        return null;
    }
}