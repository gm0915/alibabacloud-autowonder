package com.aliyun.autowonder.integration.feishu;

import com.aliyun.autowonder.im.PlatformImChannelConfigDO;
import com.lark.oapi.event.EventDispatcher;
import com.lark.oapi.ws.Client;
import org.springframework.stereotype.Component;

import java.util.function.Consumer;

/** Creates the official Lark Java SDK WebSocket client for the shared group-chat application. */
@Component
public class FeishuSdkLongConnectionClientFactory implements FeishuLongConnectionClientFactory {

    @Override
    public FeishuLongConnectionClient create(PlatformImChannelConfigDO config, String appSecret,
                                             Consumer<byte[]> eventSink, Runnable onReconnecting,
                                             Runnable onReconnected) {
        EventDispatcher dispatcher = new FeishuRawEventDispatcher(eventSink);
        Client.Builder builder = new Client.Builder(config.getAppKey(), appSecret)
                .eventHandler(dispatcher)
                .autoReconnect(true)
                .onReconnecting(onReconnecting)
                .onReconnected(onReconnected);
        String domain = domain(config.getBaseUrl());
        if (domain != null) {
            builder.domain(domain);
        }
        Client client = builder.build();
        return new FeishuLongConnectionClient() {
            @Override
            public void start(long handshakeTimeoutMs) throws Exception {
                client.start();
                client.awaitReady(handshakeTimeoutMs);
            }

            @Override
            public void close() {
                client.close();
            }
        };
    }

    /** The SDK expects the host root; the stored API base URL ends with the default path. */
    static String domain(String baseUrl) {
        if (baseUrl == null || baseUrl.isBlank()) {
            return null;
        }
        String value = baseUrl.trim();
        while (value.endsWith("/")) {
            value = value.substring(0, value.length() - 1);
        }
        String suffix = "/open-apis";
        if (value.endsWith(suffix)) {
            value = value.substring(0, value.length() - suffix.length());
        }
        return value.isBlank() || "https://open.feishu.cn".equals(value) ? null : value;
    }
}