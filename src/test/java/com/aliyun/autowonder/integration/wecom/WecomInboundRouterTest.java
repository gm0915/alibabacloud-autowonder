package com.aliyun.autowonder.integration.wecom;

import com.aliyun.autowonder.im.PlatformImChannelConfigDO;
import org.junit.jupiter.api.Test;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

class WecomInboundRouterTest {

    @Test
    void routesToTheRegisteredServiceAndToleratesNoHandler() {
        WecomInboundRouter router = new WecomInboundRouter();
        WecomInboundService service = mock(WecomInboundService.class);
        PlatformImChannelConfigDO config = new PlatformImChannelConfigDO();
        WecomProtocol.Inbound message = new WecomProtocol.Inbound("m", "c", "group", "u", "t", 1L);

        router.route(config, message);

        router.register(service);
        router.route(config, message);
        verify(service).handle(org.mockito.ArgumentMatchers.eq(config), any());
    }
}