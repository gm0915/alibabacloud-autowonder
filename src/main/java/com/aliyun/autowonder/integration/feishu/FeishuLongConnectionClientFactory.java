package com.aliyun.autowonder.integration.feishu;

import com.aliyun.autowonder.im.PlatformImChannelConfigDO;

import java.util.function.Consumer;

public interface FeishuLongConnectionClientFactory {
    FeishuLongConnectionClient create(PlatformImChannelConfigDO config, String appSecret,
                                      Consumer<byte[]> eventSink, Runnable onReconnecting,
                                      Runnable onReconnected);
}