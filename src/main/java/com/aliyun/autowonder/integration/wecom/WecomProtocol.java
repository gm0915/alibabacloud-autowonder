package com.aliyun.autowonder.integration.wecom;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Wire codec for the WeCom smart-bot long connection. Only documented protocol fields are used and
 * all helper methods are pure so the framing can be unit-tested without a socket.
 */
public final class WecomProtocol {
    public static final String CMD_SUBSCRIBE = "aibot_subscribe";
    public static final String CMD_SEND = "aibot_send_msg";
    public static final String CMD_PING = "ping";
    public static final String CMD_MESSAGE_CALLBACK = "aibot_msg_callback";
    public static final int CHAT_TYPE_SINGLE = 1;
    public static final int CHAT_TYPE_GROUP = 2;

    private static final ObjectMapper JSON = new ObjectMapper();

    private WecomProtocol() {
    }

    public record Inbound(String msgId, String chatId, String chatType, String userId, String text,
                          long createdAt, boolean mentioned) {
        /** Compatibility constructor: a leading "@" is the visible mention signal. */
        public Inbound(String msgId, String chatId, String chatType, String userId, String text,
                       long createdAt) {
            this(msgId, chatId, chatType, userId, text, createdAt,
                    text != null && text.trim().startsWith("@"));
        }

        public boolean group() {
            return CHAT_TYPE_GROUP == parseChatType(chatType);
        }

        public boolean single() {
            return CHAT_TYPE_SINGLE == parseChatType(chatType);
        }
    }

    public record Ack(String requestId, Integer errorCode) {
    }

    public static String subscribeFrame(String botId, String secret) {
        return frame(CMD_SUBSCRIBE, Map.of("bot_id", botId, "secret", secret), newRequestId());
    }

    public static String pingFrame() {
        return frame(CMD_PING, Map.of(), newRequestId());
    }

    public static String sendTextFrame(String chatId, int chatType, String content) {
        return sendTextFrame(chatId, chatType, content, newRequestId());
    }

    public static String sendTextFrame(String chatId, int chatType, String content,
                                       String requestId) {
        // aibot_send_msg routes by chatid (userid for a direct message). The incoming
        // chattype and text fields do not belong to the active Markdown send format.
        return frame(CMD_SEND, Map.of(
                "chatid", chatId,
                "msgtype", "markdown",
                "markdown", Map.of("content", content)), requestId);
    }

    public static String newRequestId() {
        return UUID.randomUUID().toString().replace("-", "");
    }

    static String frame(String command, Map<String, Object> body) {
        return frame(command, body, newRequestId());
    }

    static String frame(String command, Map<String, Object> body, String requestId) {
        Map<String, Object> headers = new LinkedHashMap<>();
        headers.put("req_id", requestId);
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("cmd", command);
        root.put("headers", headers);
        root.put("body", body);
        try {
            return JSON.writeValueAsString(root);
        } catch (Exception e) {
            throw new IllegalStateException("无法编码企业微信协议帧", e);
        }
    }

    public static JsonNode parse(String frame) {
        if (frame == null || frame.isBlank()) {
            return null;
        }
        try {
            return JSON.readTree(frame);
        } catch (Exception e) {
            return null;
        }
    }

    /** Returns the inbound text message, or null for acknowledgements and unsupported events. */
    public static Inbound parseInbound(String frame) {
        return inboundMessage(parse(frame), 0L);
    }

    static Inbound inboundMessage(JsonNode root, long receivedAt) {
        if (root == null || !CMD_MESSAGE_CALLBACK.equals(root.path("cmd").asText())) {
            return null;
        }
        JsonNode body = root.path("body");
        if (!"text".equals(body.path("msgtype").asText())) {
            return null;
        }
        String msgId = text(body, "msgid");
        String chatType = text(body, "chattype");
        String userId = text(body.path("from"), "userid");
        String chatId = text(body, "chatid");
        // WeCom can omit chatid for direct messages. Never redirect a group reply to its sender.
        if (chatId == null && parseChatType(chatType) == CHAT_TYPE_SINGLE) {
            chatId = userId;
        }
        if (msgId == null || chatId == null) {
            return null;
        }
        String content = body.path("text").path("content").asText();
        // WeCom can omit create_time. Only then use the socket receipt time, before async dispatch.
        // An explicit invalid or stale timestamp must still fail the shared admission checks.
        long createdAt = body.has("create_time") ? body.path("create_time").asLong(0L) : receivedAt;
        if (body.has("create_time") && createdAt >= 1_000_000_000L && createdAt < 10_000_000_000L) {
            createdAt *= 1000L;
        }
        return new Inbound(msgId, chatId, chatType, userId,
                blankToNull(content), createdAt, mentioned(body, content));
    }

    /** True when the callback says the bot was addressed, by mention list or text prefix. */
    static boolean mentioned(JsonNode body, String content) {
        if (content != null && content.trim().startsWith("@")) {
            return true;
        }
        JsonNode mentions = body.path("mentions");
        if (mentions.isArray() && mentions.size() > 0) {
            return true;
        }
        JsonNode mentionedList = body.path("mentioned_list");
        return mentionedList.isArray() && mentionedList.size() > 0;
    }

    /** Parses an acknowledgement carrying errcode/req_id; null when the frame is a message. */
    public static Ack parseAck(String frame) {
        JsonNode root = parse(frame);
        if (root == null || CMD_MESSAGE_CALLBACK.equals(root.path("cmd").asText())) {
            return null;
        }
        JsonNode errorCode = root.has("errcode") ? root.path("errcode") : root.path("body").path("errcode");
        if (!errorCode.isIntegralNumber()) {
            return null;
        }
        String requestId = text(root.path("headers"), "req_id");
        return new Ack(requestId, errorCode.asInt());
    }

    /** Removes the leading mention token WeCom keeps in group text. */
    public static String stripMention(String text) {
        if (text == null) {
            return null;
        }
        String value = text.trim();
        if (value.startsWith("@")) {
            int separator = value.indexOf(' ');
            if (separator > 0) {
                value = value.substring(separator + 1).trim();
            } else {
                value = "";
            }
        }
        return value.isBlank() ? null : value;
    }

    private static int parseChatType(String value) {
        if ("group".equalsIgnoreCase(value) || "2".equals(value)) {
            return CHAT_TYPE_GROUP;
        }
        if ("single".equalsIgnoreCase(value) || "1".equals(value)) {
            return CHAT_TYPE_SINGLE;
        }
        return 0;
    }

    private static String text(JsonNode node, String field) {
        return blankToNull(node.path(field).asText());
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value;
    }
}
