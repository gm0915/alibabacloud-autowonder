package com.aliyun.autowonder.integration.wecom;

import com.aliyun.autowonder.im.ImRouteSnapshot;

/** Non-secret context needed to deliver an agent reply back to the original WeCom group. */
public record WecomSourceContext(Long bindingId, Long platformConfigId, String groupId,
                                 String messageId, String userId, ImRouteSnapshot route) {
}