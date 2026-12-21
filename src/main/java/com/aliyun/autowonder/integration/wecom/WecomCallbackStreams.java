package com.aliyun.autowonder.integration.wecom;

import com.aliyun.autowonder.common.i18n.SystemMessages;
import com.aliyun.autowonder.conversation.ConversationEventDisplayBudget;
import com.aliyun.autowonder.im.PlatformImChannelConfigDO;
import com.aliyun.autowonder.redis.RedisManager;
import com.aliyun.autowonder.util.MessageDigestUtil;
import org.springframework.stereotype.Component;

import java.util.Locale;

/** Correlates passive stream refreshes across nodes during WeCom's six-minute polling window. */
@Component
public class WecomCallbackStreams {
    // Leave time for WeCom to collect the terminal timeout reply before its last refresh.
    private static final long TTL_SECONDS = 330;
    private final RedisManager redis;
    private final WecomBindingService bindings;

    public WecomCallbackStreams(RedisManager redis, WecomBindingService bindings) {
        this.redis = redis;
        this.bindings = bindings;
    }

    record Reply(String id, boolean finish, String content) {
    }

    static String id(String chatId, String msgId, String userId) {
        return digest(chatId, msgId, userId);
    }

    private static String digest(String... values) {
        return MessageDigestUtil.sha256Hex(String.join("\0", values));
    }

    private static String key(PlatformImChannelConfigDO config, String id) {
        return "wecom:callback:" + config.getId() + ":" + config.getRouteVersion() + ":" + id;
    }

    private static String owner(String bot, String group, String user, WecomBinding binding) {
        return digest(bot, group, user, String.valueOf(binding.getId()), String.valueOf(binding.getRouteVersion()));
    }

    void begin(PlatformImChannelConfigDO config, String id, String bot, String group, String user,
               WecomBinding binding) {
        String owner = owner(bot, group, user, binding);
        String key = key(config, id);
        if (!redis.setIfAbsent(key, owner, TTL_SECONDS) && !owner.equals(redis.getString(key))) {
            throw new IllegalArgumentException();
        }
    }

    Reply refresh(PlatformImChannelConfigDO config, String id, String bot, String group, String user) {
        String key = key(config, id);
        String owner = redis.getString(key);
        WecomBinding binding = bindings.findShared(config.getId(), group);
        // The group may have been reassigned after the delivery fence stored the answer.
        if (binding == null || !"ENABLED".equals(binding.getStatus())
                || !owner(bot, group, user, binding).equals(owner)) {
            return new Reply(id, true, SystemMessages.render("im.wecom_stream_expired", null,
                    "回复已超时，请重新发送消息。", Locale.CHINA));
        }
        String content = redis.getString(key + ":reply:" + owner);
        return content == null
                ? new Reply(id, false, SystemMessages.render("im.wecom_stream_waiting", null,
                        "正在处理，请稍候…", Locale.CHINA))
                : new Reply(id, true, content);
    }

    void finish(PlatformImChannelConfigDO config, String group, String msgId, String user, String reply) {
        String key = key(config, id(group, msgId, user));
        try {
            String owner = redis.getString(key);
            if (owner == null) {
                throw WecomDeliveryFailure.permanent("callbackExpired");
            }
            // Delivery retries must never replace an answer already seen by the polling client.
            redis.setIfAbsent(key + ":reply:" + owner,
                    ConversationEventDisplayBudget.truncateUtf8(reply, 20480), TTL_SECONDS);
        } catch (WecomDeliveryFailure e) {
            throw e;
        } catch (RuntimeException e) {
            throw WecomDeliveryFailure.retryable("callbackStoreUnavailable");
        }
    }
}
