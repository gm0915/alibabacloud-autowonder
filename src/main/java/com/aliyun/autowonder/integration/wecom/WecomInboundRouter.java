package com.aliyun.autowonder.integration.wecom;

import com.aliyun.autowonder.im.PlatformImChannelConfigDO;
import org.springframework.stereotype.Component;

/**
 * One-way dispatch seam: the connection manager publishes inbound frames here and the inbound
 * service registers itself, so the manager never depends on delivery code (no bean cycle).
 */
@Component
public class WecomInboundRouter {
    private volatile WecomInboundService handler;

    public void register(WecomInboundService service) {
        this.handler = service;
    }

    public void route(PlatformImChannelConfigDO config, WecomProtocol.Inbound message) {
        WecomInboundService current = handler;
        if (current != null) {
            current.handle(config, message);
        }
    }
}