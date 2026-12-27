package com.aliyun.autowonder.integration.feishu;

/** Thin wrapper over the Lark WebSocket client so the manager stays testable without network. */
public interface FeishuLongConnectionClient {
    void start(long handshakeTimeoutMs) throws Exception;

    void close();
}