package com.aliyun.autowonder.integration.wecom;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WecomProtocolTest {

    @Test
    void buildsSubscribeFrameWithBotIdentityAndSecret() {
        JsonNode frame = WecomProtocol.parse(WecomProtocol.subscribeFrame("bot-1", "secret-1"));

        assertEquals(WecomProtocol.CMD_SUBSCRIBE, frame.path("cmd").asText());
        assertEquals("bot-1", frame.path("body").path("bot_id").asText());
        assertEquals("secret-1", frame.path("body").path("secret").asText());
        assertFalse(frame.path("headers").path("req_id").asText().isBlank());
    }

    @Test
    void sendsMarkdownToTheGroupChatIdWithTheOriginalRequestId() {
        JsonNode frame = WecomProtocol.parse(
                WecomProtocol.sendTextFrame("wr-group", WecomProtocol.CHAT_TYPE_GROUP,
                        "hello", "req-1"));

        assertEquals(WecomProtocol.CMD_SEND, frame.path("cmd").asText());
        assertEquals("req-1", frame.path("headers").path("req_id").asText());
        assertEquals("wr-group", frame.path("body").path("chatid").asText());
        assertEquals("markdown", frame.path("body").path("msgtype").asText());
        assertEquals("hello", frame.path("body").path("markdown").path("content").asText());
        assertFalse(frame.path("body").has("text"));
        assertFalse(frame.path("body").has("chattype"));
    }

    @Test
    void personalNotificationPreservesTheRecipientAndMarkdownExactly() {
        String content = "## 测试通知\n\n内容 **原样** + 😃";
        JsonNode frame = WecomProtocol.parse(
                WecomProtocol.sendTextFrame("MemberA", WecomProtocol.CHAT_TYPE_SINGLE, content, "req-2"));
        assertEquals("aibot_send_msg", frame.path("cmd").asText());
        assertEquals("req-2", frame.path("headers").path("req_id").asText());
        JsonNode body = frame.path("body");
        assertEquals("MemberA", body.path("chatid").asText());
        assertEquals("markdown", body.path("msgtype").asText());
        assertEquals(content, body.path("markdown").path("content").asText());
        assertFalse(body.has("text"));
    }

    @Test
    void onlyDirectMessagesMayOmitTheChatId() {
        String frame = """
                {"cmd":"aibot_msg_callback","body":{"msgid":"m","chattype":%d,"from":{"userid":"%s"},
                 "msgtype":"text","text":{"content":"我的ID"}}}
                """;
        var direct = WecomProtocol.parseInbound(frame.formatted(1, "u1"));
        assertNotNull(direct);
        assertEquals("u1", direct.chatId());
        assertNull(WecomProtocol.parseInbound(frame.formatted(2, "u1")));
        assertNull(WecomProtocol.parseInbound(frame.formatted(0, "u1")));
        assertNull(WecomProtocol.parseInbound(frame.formatted(1, " ")));
    }

    @Test
    void parsesGroupAndSingleInboundMessages() {
        String group = "{\"cmd\":\"aibot_msg_callback\",\"body\":{\"msgid\":\"m1\","
                + "\"chatid\":\"wr-1\",\"chattype\":\"group\",\"msgtype\":\"text\","
                + "\"text\":{\"content\":\"@bot 群信息\"},\"from\":{\"userid\":\"u1\"},"
                + "\"create_time\":1730000000000}}";

        WecomProtocol.Inbound message = WecomProtocol.parseInbound(group);

        assertNotNull(message);
        assertEquals("m1", message.msgId());
        assertEquals("wr-1", message.chatId());
        assertEquals("u1", message.userId());
        assertEquals(1730000000000L, message.createdAt());
        assertTrue(message.group());
        assertFalse(message.single());
        assertTrue(message.mentioned());

        assertTrue(WecomProtocol.parseInbound(
                "{\"cmd\":\"aibot_msg_callback\",\"body\":{\"msgid\":\"m2\",\"chatid\":\"c2\","
                        + "\"chattype\":\"single\",\"msgtype\":\"text\",\"text\":{\"content\":\"hi\"}}}")
                .single());
    }

    @Test
    void groupMentionIsDetectedFromTheMentionListOrTheTextPrefix() {
        WecomProtocol.Inbound listed = WecomProtocol.parseInbound(
                "{\"cmd\":\"aibot_msg_callback\",\"body\":{\"msgid\":\"m3\",\"chatid\":\"c3\","
                        + "\"chattype\":\"group\",\"msgtype\":\"text\","
                        + "\"text\":{\"content\":\"群信息\"},\"mentions\":[{\"userid\":\"bot\"}]}}");
        assertTrue(listed.mentioned());

        WecomProtocol.Inbound mentionedList = WecomProtocol.parseInbound(
                "{\"cmd\":\"aibot_msg_callback\",\"body\":{\"msgid\":\"m6\",\"chatid\":\"c6\","
                        + "\"chattype\":\"group\",\"msgtype\":\"text\","
                        + "\"text\":{\"content\":\"群信息\"},\"mentioned_list\":[\"bot\"]}}");
        assertTrue(mentionedList.mentioned());

        WecomProtocol.Inbound emptyList = WecomProtocol.parseInbound(
                "{\"cmd\":\"aibot_msg_callback\",\"body\":{\"msgid\":\"m7\",\"chatid\":\"c7\","
                        + "\"chattype\":\"group\",\"msgtype\":\"text\","
                        + "\"text\":{\"content\":\"群信息\"},\"mentioned_list\":[]}}");
        assertFalse(emptyList.mentioned());

        WecomProtocol.Inbound plain = WecomProtocol.parseInbound(
                "{\"cmd\":\"aibot_msg_callback\",\"body\":{\"msgid\":\"m4\",\"chatid\":\"c4\","
                        + "\"chattype\":\"group\",\"msgtype\":\"text\","
                        + "\"text\":{\"content\":\"随便聊聊\"}}}");
        assertFalse(plain.mentioned());

        WecomProtocol.Inbound prefixed = WecomProtocol.parseInbound(
                "{\"cmd\":\"aibot_msg_callback\",\"body\":{\"msgid\":\"m5\",\"chatid\":\"c5\","
                        + "\"chattype\":\"group\",\"msgtype\":\"text\","
                        + "\"text\":{\"content\":\"@bot 群信息\"}}}");
        assertTrue(prefixed.mentioned());
    }

    @Test
    void ignoresUnsupportedInboundEvents() {
        assertNull(WecomProtocol.parseInbound("not-json"));
        assertNull(WecomProtocol.parseInbound("{\"cmd\":\"aibot_msg_callback\",\"body\":"
                + "{\"msgid\":\"m\",\"chatid\":\"c\",\"msgtype\":\"image\"}}"));
        assertNull(WecomProtocol.parseInbound("{\"cmd\":\"aibot_msg_callback\",\"body\":"
                + "{\"chatid\":\"c\",\"msgtype\":\"text\"}}"));
        assertNull(WecomProtocol.parseInbound("{\"cmd\":\"ping\"}"));
    }

    @Test
    void parsesAcknowledgementsFromTopLevelOrBody() {
        WecomProtocol.Ack top = WecomProtocol.parseAck(
                "{\"errcode\":0,\"headers\":{\"req_id\":\"r1\"}}");
        assertEquals("r1", top.requestId());
        assertEquals(0, top.errorCode());

        WecomProtocol.Ack nested = WecomProtocol.parseAck(
                "{\"cmd\":\"aibot_send_msg\",\"body\":{\"errcode\":93000}}");
        assertEquals(93000, nested.errorCode());
        assertNull(nested.requestId());

        assertNull(WecomProtocol.parseAck("{\"cmd\":\"ping\"}"));
        assertNull(WecomProtocol.parseAck("{\"cmd\":\"aibot_msg_callback\",\"errcode\":0}"));
    }

    @Test
    void stripsOnlyTheLeadingMentionToken() {
        assertEquals("群信息", WecomProtocol.stripMention("@AutoWonder 群信息"));
        assertEquals("群信息", WecomProtocol.stripMention(" 群信息 "));
        assertNull(WecomProtocol.stripMention("@AutoWonder"));
        assertNull(WecomProtocol.stripMention("   "));
        assertNull(WecomProtocol.stripMention(null));
    }

    @Test
    void handlesAdditionalWireShapes() {
        assertTrue(WecomProtocol.parse(" ")==null);
        assertEquals(WecomProtocol.CMD_PING, WecomProtocol.parse(WecomProtocol.pingFrame()).path("cmd").asText());
        assertFalse(WecomProtocol.sendTextFrame("c", 1, "t").contains("req_id\" : \"\""));

        WecomProtocol.Inbound numericGroup = WecomProtocol.parseInbound(
                "{\"cmd\":\"aibot_msg_callback\",\"body\":{\"msgid\":\"m\",\"chatid\":\"c\","
                        + "\"chattype\":2,\"msgtype\":\"text\",\"text\":{\"content\":\"hi\"}}}");
        assertTrue(numericGroup.group());

        assertNull(WecomProtocol.parseAck("{\"errcode\":\"x\"}"));
        assertNull(WecomProtocol.parseAck("{}"));
    }

    @Test
    void coversBlankAndNumericVariants() {
        assertEquals(WecomProtocol.CHAT_TYPE_SINGLE, WecomProtocol.parseInbound(
                "{\"cmd\":\"aibot_msg_callback\",\"body\":{\"msgid\":\"m\",\"chatid\":\"c\","
                        + "\"chattype\":\"1\",\"msgtype\":\"text\",\"text\":{}}}").chatType().equals("1") ? 1 : 0);

        WecomProtocol.Inbound blankText = WecomProtocol.parseInbound(
                "{\"cmd\":\"aibot_msg_callback\",\"body\":{\"msgid\":\"m\",\"chatid\":\"c\","
                        + "\"chattype\":\"group\",\"msgtype\":\"text\",\"text\":{\"content\":\"  \"},"
                        + "\"from\":{}}}");
        assertNull(blankText.text());
        assertNull(blankText.userId());
        assertNull(WecomProtocol.parseAck(null));
        assertNull(WecomProtocol.parseAck("{\"errcode\":0.5}"));
        assertNull(WecomProtocol.stripMention(""));
        assertEquals(0, WecomProtocol.parseAck("{\"errcode\":0}").errorCode() == null ? 1 : 0);
    }
}
