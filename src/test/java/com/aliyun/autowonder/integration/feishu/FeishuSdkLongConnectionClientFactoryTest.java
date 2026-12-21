package com.aliyun.autowonder.integration.feishu;

import com.aliyun.autowonder.im.PlatformImChannelConfigDO;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

class FeishuSdkLongConnectionClientFactoryTest {

    @Test
    void derivesTheSdkDomainFromTheStoredApiBaseUrl() {
        assertNull(FeishuSdkLongConnectionClientFactory.domain(null));
        assertNull(FeishuSdkLongConnectionClientFactory.domain("  "));
        assertNull(FeishuSdkLongConnectionClientFactory.domain("https://open.feishu.cn/open-apis/"));
        assertEquals("https://feishu.example.com",
                FeishuSdkLongConnectionClientFactory.domain(
                        "https://feishu.example.com/open-apis"));
        assertEquals("https://feishu.example.com",
                FeishuSdkLongConnectionClientFactory.domain("https://feishu.example.com"));
    }

    @Test
    void createsAnOfflineSdkClientWrapper() {
        PlatformImChannelConfigDO config = new PlatformImChannelConfigDO();
        config.setId(50L);
        config.setProvider("FEISHU");
        config.setAppKey("cli_shared");
        config.setBaseUrl("https://feishu.example.com/open-apis");
        FeishuSdkLongConnectionClientFactory factory = new FeishuSdkLongConnectionClientFactory();

        FeishuLongConnectionClient client = factory.create(config, "secret",
                payload -> { }, () -> { }, () -> { });

        assertNotNull(client);
    }

    @Test
    void rawDispatcherForwardsEventBytesAndAcknowledges() throws Throwable {
        AtomicReference<byte[]> received = new AtomicReference<>();
        FeishuRawEventDispatcher dispatcher = new FeishuRawEventDispatcher(received::set);
        byte[] payload = "{\"header\":{}}".getBytes(StandardCharsets.UTF_8);

        Object response = dispatcher.doWithoutValidation(payload);

        assertNull(response);
        assertArrayEquals(payload, received.get());
    }
}