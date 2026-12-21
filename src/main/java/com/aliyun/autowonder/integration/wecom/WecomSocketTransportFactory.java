package com.aliyun.autowonder.integration.wecom;

import org.springframework.stereotype.Component;

@Component
public class WecomSocketTransportFactory {

    public WecomSocketTransport create(String url) {
        return new JdkWecomSocketTransport(url);
    }
}