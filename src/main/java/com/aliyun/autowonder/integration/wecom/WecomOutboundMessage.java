package com.aliyun.autowonder.integration.wecom;

/** One durable outbound WeCom frame owned by the instance holding the bot connection. */
public record WecomOutboundMessage(Long id, Long platformConfigId, String logicalKey,
                                   String chatId, int chatType, String content,
                                   long routeVersion, String status, int attempts,
                                   String requestId, String errorCode) {
}