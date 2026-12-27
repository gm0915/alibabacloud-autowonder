package com.aliyun.autowonder.im.notification;

import com.aliyun.autowonder.configuration.RedisConfig.PollingRedis;
import com.aliyun.autowonder.redis.RedisManager;
import com.aliyun.autowonder.util.MessageDigestUtil;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Component;
import org.springframework.beans.factory.annotation.Autowired;
import com.aliyun.autowonder.user.UserSettingService;
import redis.clients.jedis.StreamEntry;
import redis.clients.jedis.exceptions.JedisDataException;

import java.nio.charset.StandardCharsets;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

@Component
public class RedisImNotificationQueue implements ImNotificationQueue {
    private static final ObjectMapper OBJECT_MAPPER = createObjectMapper();
    private static final String PAYLOAD_FIELD = "payload";
    private static final String DELIVERED_PREFIX = "autowonder:im-notification:delivered:";

    private final RedisManager redisManager;
    private final RedisManager polling;
    private final ImNotificationProperties properties;
    private volatile boolean consumerGroupEnsured;
    private final UserSettingService userSettingService;

    public RedisImNotificationQueue(RedisManager redisManager, ImNotificationProperties properties) {
        this(redisManager, properties, null);
    }

    public RedisImNotificationQueue(RedisManager redisManager, ImNotificationProperties properties,
            UserSettingService userSettingService) {
        this(redisManager, properties, userSettingService, new PollingRedis(redisManager));
    }

    @Autowired
    public RedisImNotificationQueue(RedisManager redisManager, ImNotificationProperties properties,
            UserSettingService userSettingService, PollingRedis pollingRedis) {
        this.polling = pollingRedis.manager();
        this.userSettingService = userSettingService;
        this.redisManager = redisManager;
        this.properties = properties;
    }

    @Override
    public void enqueue(ImNotificationTask task) {
        ensureConsumerGroupOnce(redisManager);
        if (task.recipientLocale() == null) {
            task = task.withRecipientLocale(userSettingService == null ? "zh-CN"
                    : userSettingService.recipientLocale(task.recipientUserId()).toLanguageTag());
        } else if (!"en-US".equals(task.recipientLocale()) && !"zh-CN".equals(task.recipientLocale())) {
            task = task.withRecipientLocale("zh-CN");
        }
        redisManager.xadd(properties.getStreamKey(),
                Map.of(PAYLOAD_FIELD, serialize(task)),
                properties.getMaxLength());
    }

    /**
     * 读取新消息；消费组丢失时重建一次再读.
     * 重建从流的最新位置开始，已经堆在流里的消息不会补读.
     *
     * @param consumer 消费者名称
     * @param count 最多读取条数
     * @return 读到的通知；没有时返回空列表
     * @throws JedisDataException 不是消费组丢失，或重建后仍然读失败
     */
    @Override
    public List<ImNotificationEnvelope> readNew(String consumer, int count) {
        return toEnvelopes(entriesRecoveringMissingGroup(() -> polling.xreadGroup(
                properties.getStreamKey(),
                properties.getGroup(),
                consumer,
                count,
                properties.getBlockMillis())), false);
    }

    /**
     * 领取超时未确认的消息；消费组丢失时重建一次再领.
     * 重建从流的最新位置开始，已经堆在流里的消息不会补读.
     *
     * @param consumer 接手的消费者名称
     * @param count 最多领取条数
     * @return 领取到的通知；没有时返回空列表
     * @throws JedisDataException 不是消费组丢失，或重建后仍然领取失败
     */
    @Override
    public List<ImNotificationEnvelope> claimStale(String consumer, int count) {
        return toEnvelopes(entriesRecoveringMissingGroup(() -> polling.xautoClaim(
                properties.getStreamKey(),
                properties.getGroup(),
                consumer,
                properties.getClaimIdleMs(),
                count)), true);
    }

    @Override
    public void ack(String messageId) {
        redisManager.xack(properties.getStreamKey(), properties.getGroup(), messageId);
    }

    @Override
    public void sendToDlq(ImNotificationEnvelope envelope, String reason) {
        String payload = envelope.payload();
        if (payload == null && envelope.task() != null) {
            payload = serialize(envelope.task());
        }
        Map<String, String> fields = new LinkedHashMap<>();
        fields.put("messageId", envelope.messageId());
        fields.put("dropReason", reason == null || reason.isBlank() ? "unknown" : reason);
        fields.put("deliveryCount", String.valueOf(envelope.deliveryCount()));
        fields.put("droppedAt", String.valueOf(System.currentTimeMillis()));
        fields.put(PAYLOAD_FIELD, payload == null ? "" : payload);
        redisManager.xadd(properties.getDlqStreamKey(), fields, properties.getDlqMaxLength());
    }

    @Override
    public boolean markDelivered(String notificationKey) {
        return redisManager.setIfAbsent(deliveredKey(notificationKey), "1", properties.getDedupeTtlSeconds());
    }

    @Override
    public boolean isDelivered(String notificationKey) {
        return redisManager.exists(deliveredKey(notificationKey));
    }

    /**
     * 读取消费组；Redis 重启丢掉组和流时清掉本进程标记并重建一次.
     *
     * @param read 实际的组读取
     * @return 读到的流条目
     * @throws JedisDataException 不是消费组丢失，或重建后仍然读失败
     */
    private List<StreamEntry> entriesRecoveringMissingGroup(Supplier<List<StreamEntry>> read) {
        ensureConsumerGroupOnce(polling);
        try {
            return read.get();
        } catch (JedisDataException e) {
            final String missingGroupMarker = "NOGROUP";
            if (e.getMessage() == null || !e.getMessage().contains(missingGroupMarker)) {
                throw e;
            }
            consumerGroupEnsured = false;
            ensureConsumerGroupOnce(polling);
            return read.get();
        }
    }

    /**
     * 用指定连接确保消费组只创建一次.
     * 组已确认存在后跳过创建，避免每次轮询都打 Redis.
     *
     * @param connection 执行建组的 Redis 连接
     */
    private void ensureConsumerGroupOnce(RedisManager connection) {
        // Skip xgroupCreate once the group is known to exist: creating on every poll hammered Redis
        // during outages and wasted one connection round-trip per read.
        if (!consumerGroupEnsured) {
            connection.ensureConsumerGroup(properties.getStreamKey(), properties.getGroup());
            consumerGroupEnsured = true;
        }
    }

    private List<ImNotificationEnvelope> toEnvelopes(List<StreamEntry> entries, boolean loadPendingCount) {
        if (entries == null || entries.isEmpty()) {
            return List.of();
        }
        List<ImNotificationEnvelope> envelopes = new ArrayList<>(entries.size());
        for (StreamEntry entry : entries) {
            String messageId = entry.getID().toString();
            long deliveryCount = loadPendingCount
                    ? polling.xpendingDeliveryCount(properties.getStreamKey(), properties.getGroup(), messageId)
                    : 1L;
            String payload = entry.getFields().get(PAYLOAD_FIELD);
            ParsedPayload parsed = parsePayload(payload);
            long safeDeliveryCount = Math.max(1L, deliveryCount);
            if (parsed.task() == null) {
                envelopes.add(ImNotificationEnvelope.invalid(
                        messageId, safeDeliveryCount, parsed.reason(), parsed.summary(), payload));
            } else {
                envelopes.add(new ImNotificationEnvelope(messageId, parsed.task(), safeDeliveryCount, payload));
            }
        }
        return envelopes;
    }

    private String serialize(ImNotificationTask task) {
        try {
            return OBJECT_MAPPER.writeValueAsString(task);
        } catch (JsonProcessingException e) {
            throw new IllegalArgumentException("IM notification payload serialization failed", e);
        }
    }

    private ParsedPayload parsePayload(String payload) {
        if (payload == null || payload.isBlank()) {
            return new ParsedPayload(null, "malformed payload: missing payload", payloadSummary(payload));
        }
        try {
            return new ParsedPayload(OBJECT_MAPPER.readValue(payload, ImNotificationTask.class), null, null);
        } catch (JsonProcessingException e) {
            // Jackson messages may echo payload tokens, so only the exception type reaches logs;
            // the full payload is retained in the DLQ for audit and manual resend.
            return new ParsedPayload(null,
                    "malformed payload: " + e.getClass().getSimpleName(),
                    payloadSummary(payload));
        }
    }

    static String payloadSummary(String payload) {
        if (payload == null || payload.isEmpty()) {
            return "len=0";
        }
        try {
            return "len=" + payload.length()
                    + " md5=" + MessageDigestUtil.getMD5(payload.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException e) {
            return "len=" + payload.length();
        }
    }

    private record ParsedPayload(ImNotificationTask task, String reason, String summary) {
    }

    private static String deliveredKey(String notificationKey) {
        return DELIVERED_PREFIX + notificationKey;
    }

    private static ObjectMapper createObjectMapper() {
        ObjectMapper mapper = new ObjectMapper();
        mapper.configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);
        return mapper;
    }

    static ObjectMapper objectMapper() {
        return OBJECT_MAPPER;
    }
}
