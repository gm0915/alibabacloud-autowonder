package com.aliyun.autowonder.integration.wecom;

import com.aliyun.autowonder.im.ImChannelAdmissionService;
import com.aliyun.autowonder.im.ImGroupChatCredentials;
import com.aliyun.autowonder.im.PlatformImChannelConfigDO;
import com.aliyun.autowonder.im.PlatformImChannelConfigService;
import com.aliyun.autowonder.redis.RedisManager;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Instant;
import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.setup.MockMvcBuilders.standaloneSetup;

class WecomCallbackControllerTest {
    private static final String PATH = "/api/integrations/wecom/callback";
    private static final String KEY = "AAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8";
    private static final String NOW = Long.toString(Instant.now().getEpochSecond());
    private static final ObjectMapper JSON = new ObjectMapper();
    private final WecomCallbackCrypto crypto = new WecomCallbackCrypto("testToken", KEY);
    private final PlatformImChannelConfigService configs = mock(PlatformImChannelConfigService.class);
    private final PlatformImChannelConfigDO config = new PlatformImChannelConfigDO();
    private final WecomBindingService bindings = mock(WecomBindingService.class);
    private final WecomInbox inbox = mock(WecomInbox.class);
    private final WecomOutboundSender outbound = mock(WecomOutboundSender.class);
    private final Map<String, String> cache = new HashMap<>();
    private final RedisManager redis = mock(RedisManager.class);
    private WecomCallbackStreams streams;
    private MockMvc mvc;

    @BeforeEach
    void setup() {
        config.setId(9L);
        config.setProvider("WECOM");
        config.setEnabled(1);
        config.setSubscriptionMode("HTTP");
        config.setRouteVersion(2L);
        config.setAppKey("bot");
        when(configs.selectedProvider()).thenReturn("WECOM");
        when(configs.findNotify("WECOM")).thenReturn(config);
        when(configs.decryptNotifyCredentials(config)).thenReturn(new ImGroupChatCredentials(null, "testToken", KEY));
        var admission = mock(ImChannelAdmissionService.class);
        when(admission.allowsManagement("WECOM")).thenReturn(true);
        var inbound = new WecomInboundService(bindings, inbox, admission, outbound, new WecomInboundRouter());
        inbound.setDeduplicator(mock(WecomInboundDeduplicator.class));
        when(redis.setIfAbsent(anyString(), anyString(), anyLong())).thenAnswer(i ->
                cache.putIfAbsent(i.getArgument(0), i.getArgument(1)) == null);
        when(redis.getString(anyString())).thenAnswer(i -> cache.get(i.getArgument(0)));
        streams = new WecomCallbackStreams(redis, bindings);
        mvc = standaloneSetup(new WecomCallbackController(configs, inbound, inbox, streams)).build();
    }

    @Test
    void challengeIsPlainTextAndOnlyTheSelectedEnabledCallbackMayHandleMessages() throws Exception {
        var envelope = JSON.readTree(crypto.encrypt("123+echo", NOW, "0123"));
        var challenge = get(PATH).param("timestamp", NOW).param("nonce", "0123")
                .param("msg_signature", envelope.path("msgsignature").asText())
                .param("echostr", envelope.path("encrypt").asText());
        var response = mvc.perform(challenge).andReturn().getResponse();
        assertEquals(200, response.getStatus());
        assertEquals("123+echo", response.getContentAsString());
        config.setEnabled(0);
        assertEquals(404, mvc.perform(challenge).andReturn().getResponse().getStatus());
        config.setEnabled(1);
        config.setSubscriptionMode("LONG_CONNECTION");
        send(text("single", "我的ID"), 404);
        config.setSubscriptionMode("HTTP");
        when(configs.selectedProvider()).thenReturn("FEISHU");
        send(text("group", "@bot 群信息"), 404);
        verifyNoInteractions(bindings, inbox, outbound);
    }

    @Test
    void rejectsTamperingStaleTimestampsAndWrongBotsWithoutDispatch() throws Exception {
        var envelope = JSON.readTree(crypto.encrypt(text("single", "我的ID"), NOW, "456"));
        for (String bad : new String[]{"broken", "0".repeat(40)}) {
            var response = mvc.perform(post(PATH).param("timestamp", NOW).param("nonce", "456")
                    .param("msg_signature", bad).contentType("application/json")
                    .content(envelope.toString())).andReturn().getResponse();
            assertEquals(403, response.getStatus());
            assertEquals("", response.getContentAsString());
        }
        send(text("group", "@bot hi").replace("\"bot\"", "\"other\""), 403);
        send(text("group", "@bot hi"), 403, "1500000000");
        send("{", 400);
        send("{\"aibotid\":\"bot\",\"msgtype\":\"event\"}", 200);
        verifyNoInteractions(bindings, inbox, outbound);
    }

    @Test
    void commandsReturnEncryptedFinalStreamsWithoutOutboundNetworkCalls() throws Exception {
        config.setAppKey(null);
        JsonNode direct = send(text("single", "我的ID"), 200);
        assertTrue(direct.path("finish").asBoolean());
        assertTrue(direct.path("content").asText().contains("user-1"));
        assertEquals(direct, send(text("single", "我的ID"), 200));
        JsonNode group = send(text("group", "@bot 群信息"), 200);
        assertTrue(group.path("content").asText().contains("group-1"));
        assertFalse(group.path("content").asText().contains("user-1"));
        assertTrue(group.path("finish").asBoolean());
        assertTrue(cache.isEmpty());
        verifyNoInteractions(inbox, outbound);
    }

    @Test
    void boundGroupWaitsForItsOwnAnswerAndCannotReadAnotherRouteOrSender() throws Exception {
        var binding = new WecomBinding();
        binding.setId(77L);
        binding.setRouteVersion(2L);
        binding.setStatus("ENABLED");
        when(bindings.findShared(9L, "group-1")).thenReturn(binding);
        when(inbox.accept(eq(config), any(), eq("原样 + test"))).thenReturn(true);
        JsonNode first = send(text("group", "@bot 原样 + test"), 200);
        String id = first.path("id").asText();
        assertFalse(id.isBlank());
        assertFalse(first.path("finish").asBoolean());
        verify(inbox).accept(eq(config), argThat(m -> m.createdAt() == Long.parseLong(NOW) * 1000L
                && m.mentioned() && m.msgId().equals("m1")), eq("原样 + test"));
        String poll = JSON.writeValueAsString(Map.of("aibotid", "bot", "msgtype", "stream",
                "msgid", "poll-id", "chatid", "group-1", "chattype", "group",
                "from", Map.of("userid", "user-1"), "stream", Map.of("id", id)));
        assertEquals(first, send(poll, 200));
        streams.finish(config, "group-1", "m1", "user-1", "AI 原始答复");
        var done = send(poll, 200);
        assertTrue(done.path("finish").asBoolean());
        assertEquals("AI 原始答复", done.path("content").asText());
        streams.finish(config, "group-1", "m1", "user-1", "different retry");
        assertEquals(done, send(poll, 200));
        assertNotEquals(done, send(poll.replace("user-1", "user-2"), 200));
        assertNotEquals(done, send(poll.replace("group-1", "group-2"), 200));
        binding.setRouteVersion(3L);
        var expired = send(poll, 200);
        assertTrue(expired.path("finish").asBoolean());
        assertNotEquals(done, expired);
        binding.setRouteVersion(2L);
        binding.setStatus("DISABLED");
        assertEquals(expired, send(poll, 200));
        when(bindings.findShared(9L, "group-1")).thenReturn(null);
        assertEquals(expired, send(poll, 200));
        config.setRouteVersion(3L);
        assertNotEquals(done, send(poll, 200));
        assertEquals("callbackExpired", assertThrows(WecomDeliveryFailure.class,
                () -> streams.finish(config, "group-1", "m1", "user-1", "late")).getCode());
        verifyNoInteractions(outbound);
    }

    @Test
    void expiredStreamsStopBeforeThePollingDeadlineAndRejectLateReplies() throws Exception {
        var binding = new WecomBinding();
        binding.setId(78L);
        binding.setStatus("ENABLED");
        when(bindings.findShared(9L, "group-1")).thenReturn(binding);
        when(inbox.accept(eq(config), any(), anyString())).thenReturn(true);
        String id = send(text("group", "hello"), 200).path("id").asText();
        verify(redis).setIfAbsent(endsWith(id), anyString(), longThat(ttl -> ttl > 300 && ttl < 360));
        cache.clear();
        var expired = streams.refresh(config, id, "bot", "group-1", "user-1");
        assertTrue(expired.finish());
        assertTrue(expired.content().contains("超时"));
        assertThrows(WecomDeliveryFailure.class,
                () -> streams.finish(config, "group-1", "m1", "user-1", "late"));
    }

    @Test
    void verifiesTheCallbackConfigExistsEnabledAndSelectedBeforeProcessing() throws Exception {
        var challenge = get(PATH).param("timestamp", NOW).param("nonce", "123")
                .param("msg_signature", "0".repeat(40)).param("echostr", "anything");
        when(configs.findNotify("WECOM")).thenReturn(null);
        assertEquals(404, mvc.perform(challenge).andReturn().getResponse().getStatus());
        when(configs.findNotify("WECOM")).thenReturn(config);
        config.setProvider("FEISHU");
        assertEquals(404, mvc.perform(challenge).andReturn().getResponse().getStatus());
        config.setProvider("WECOM");
        config.setEnabled(null);
        assertEquals(404, mvc.perform(challenge).andReturn().getResponse().getStatus());
        config.setEnabled(1);
        when(configs.decryptNotifyCredentials(config)).thenReturn(null);
        assertEquals(404, mvc.perform(challenge).andReturn().getResponse().getStatus());
        assertEquals(404, mvc.perform(post(PATH).param("timestamp", NOW).param("nonce", "123")
                        .param("msg_signature", "0".repeat(40)).contentType("application/json")
                        .content("{\"encrypt\":\"x\"}"))
                .andReturn().getResponse().getStatus());
    }

    @Test
    void rejectsInvalidQueryParametersOversizedAndMalformedBodies() throws Exception {
        long now = Instant.now().getEpochSecond();
        assertEquals(403, mvc.perform(get(PATH).param("timestamp", Long.toString(now + 1000))
                        .param("nonce", "123").param("msg_signature", "0".repeat(40))
                        .param("echostr", "x"))
                .andReturn().getResponse().getStatus());
        assertEquals(403, mvc.perform(get(PATH).param("timestamp", NOW)
                        .param("msg_signature", "0".repeat(40)).param("echostr", "x"))
                .andReturn().getResponse().getStatus());
        assertEquals(403, mvc.perform(get(PATH).param("timestamp", NOW).param("nonce", " ")
                        .param("msg_signature", "0".repeat(40)).param("echostr", "x"))
                .andReturn().getResponse().getStatus());
        assertEquals(403, mvc.perform(get(PATH).param("timestamp", NOW).param("nonce", "n".repeat(257))
                        .param("msg_signature", "0".repeat(40)).param("echostr", "x"))
                .andReturn().getResponse().getStatus());
        assertEquals(403, mvc.perform(get(PATH).param("timestamp", NOW).param("nonce", "123")
                        .param("echostr", "x"))
                .andReturn().getResponse().getStatus());
        byte[] oversized = new byte[256 * 1024 + 1];
        java.util.Arrays.fill(oversized, (byte) 'a');
        assertEquals(413, mvc.perform(post(PATH).param("timestamp", NOW).param("nonce", "123")
                        .param("msg_signature", "0".repeat(40)).contentType("application/json")
                        .content(oversized))
                .andReturn().getResponse().getStatus());
        assertEquals(400, mvc.perform(post(PATH).param("timestamp", NOW).param("nonce", "123")
                        .param("msg_signature", "0".repeat(40)).contentType("application/json")
                        .content("not-json"))
                .andReturn().getResponse().getStatus());
        assertEquals(400, mvc.perform(post(PATH).param("timestamp", NOW).param("nonce", "123")
                        .param("msg_signature", "0".repeat(40)).contentType("application/json")
                        .content("{\"other\":1}"))
                .andReturn().getResponse().getStatus());
        send("[]", 400);
    }

    @Test
    void ignoresEventsWithoutADispatchableCommandAndReturns503OnProcessingFailures() throws Exception {
        var binding = new WecomBinding();
        binding.setId(77L);
        binding.setRouteVersion(2L);
        binding.setStatus("ENABLED");
        config.setAppKey(" ");
        JsonNode single = send(text("single", "我的ID"), 200);
        assertTrue(single.path("finish").asBoolean());
        config.setAppKey("bot");

        send("{\"aibotid\":\"bot\",\"msgid\":\"m1\",\"msgtype\":\"text\",\"chattype\":\"solo\","
                + "\"chatid\":\"group-1\",\"from\":{\"userid\":\"user-1\"},"
                + "\"text\":{\"content\":\"hi\"}}", 200);
        send("{\"aibotid\":\"bot\",\"msgid\":\"m1\",\"msgtype\":\"stream\",\"chattype\":\"single\","
                + "\"chatid\":\"group-1\",\"from\":{\"userid\":\"user-1\"},"
                + "\"stream\":{\"id\":\"" + "a".repeat(64) + "\"}}", 200);
        send("{\"aibotid\":\"bot\",\"msgid\":\"m1\",\"msgtype\":\"stream\",\"chattype\":\"group\","
                + "\"chatid\":\"group-1\",\"from\":{\"userid\":\"user-1\"},"
                + "\"stream\":{\"id\":\"short\"}}", 200);
        send("{\"aibotid\":\"bot\",\"msgid\":\"m1\",\"msgtype\":\"text\",\"chattype\":\"group\","
                + "\"chatid\":\"group-1\",\"from\":{\"userid\":\"user-1\"},"
                + "\"text\":{\"content\":\" \"}}", 200);
        send("{\"aibotid\":\"bot\",\"msgid\":\"m1\",\"msgtype\":\"text\",\"chattype\":\"group\","
                + "\"chatid\":\"group-1\",\"from\":{\"userid\":\"user-1\"},"
                + "\"text\":{\"content\":\"@bot\"}}", 200);
        send(text("single", "hello"), 200);
        verifyNoInteractions(bindings, inbox, outbound);

        when(bindings.findShared(9L, "group-1")).thenReturn(binding);
        assertNull(send(text("group", "@bot hello"), 200));
        verify(inbox).accept(eq(config), any(), eq("hello"));

        when(inbox.accept(eq(config), any(), eq("boom"))).thenThrow(new IllegalStateException("inbox down"));
        send(text("group", "@bot boom"), 503);
        verifyNoInteractions(outbound);
    }

    @Test
    void rejectsEventsWithMissingOrMalformedFields() throws Exception {
        config.setAppKey(null);
        send("{\"msgid\":\"m1\",\"msgtype\":\"text\",\"chattype\":\"single\","
                + "\"from\":{\"userid\":\"u\"},\"text\":{\"content\":\"我的ID\"}}", 403);
        send("{\"aibotid\":\" \",\"msgid\":\"m1\",\"msgtype\":\"text\",\"chattype\":\"single\","
                + "\"from\":{\"userid\":\"u\"},\"text\":{\"content\":\"我的ID\"}}", 403);
        send("{\"aibotid\":\"" + "a".repeat(129) + "\",\"msgid\":\"m1\",\"msgtype\":\"text\","
                + "\"chattype\":\"single\",\"from\":{\"userid\":\"u\"},"
                + "\"text\":{\"content\":\"我的ID\"}}", 403);
        send("{\"aibotid\":\"a\\u0000b\",\"msgid\":\"m1\",\"msgtype\":\"text\","
                + "\"chattype\":\"single\",\"from\":{\"userid\":\"u\"},"
                + "\"text\":{\"content\":\"我的ID\"}}", 403);
        send("{\"aibotid\":\"bot\",\"msgid\":\"m1\",\"msgtype\":\"text\","
                + "\"chattype\":\"" + "x".repeat(13) + "\",\"from\":{\"userid\":\"u\"},"
                + "\"text\":{\"content\":\"我的ID\"}}", 403);
        send("{\"aibotid\":\"bot\",\"msgid\":\"m1\",\"msgtype\":\"text\","
                + "\"chattype\":\"single\",\"from\":{\"userid\":\"" + "u".repeat(257) + "\"},"
                + "\"text\":{\"content\":\"我的ID\"}}", 403);
        send("{\"aibotid\":\"bot\",\"msgid\":\"" + "m".repeat(129) + "\",\"msgtype\":\"text\","
                + "\"chattype\":\"single\",\"from\":{\"userid\":\"u\"},"
                + "\"text\":{\"content\":\"我的ID\"}}", 403);
        verifyNoInteractions(bindings, inbox, outbound);
    }

    @Test
    void streamsAreIdempotentForTheSameOwnerAndMapStoreOutagesToRetryableFailures() {
        var binding = new WecomBinding();
        binding.setId(77L);
        binding.setRouteVersion(2L);
        binding.setStatus("ENABLED");
        String id = WecomCallbackStreams.id("group-1", "m1", "user-1");

        streams.begin(config, id, "bot", "group-1", "user-1", binding);
        streams.begin(config, id, "bot", "group-1", "user-1", binding);
        cache.put("wecom:callback:9:2:" + id, "other-owner");
        assertThrows(IllegalArgumentException.class,
                () -> streams.begin(config, id, "bot", "group-1", "user-1", binding));

        when(redis.getString(anyString())).thenThrow(new IllegalStateException("redis down"));
        WecomDeliveryFailure failure = assertThrows(WecomDeliveryFailure.class,
                () -> streams.finish(config, "group-1", "m1", "user-1", "reply"));
        assertEquals("callbackStoreUnavailable", failure.getCode());
        assertTrue(failure.isRetryable());
    }

    @Test
    void callbackDoesNotExposeTheOriginalBodyOnTheEchoRoute() throws Exception {
        var frame = JSON.readTree(crypto.encrypt(text("single", "我的ID"), NOW, "123"));
        var response = mvc.perform(get(PATH).param("timestamp", NOW).param("nonce", "123")
                .param("msg_signature", frame.get("msgsignature").asText())
                .param("echostr", frame.get("encrypt").asText())).andReturn().getResponse();
        assertEquals(403, response.getStatus());
        assertEquals("", response.getContentAsString());
    }

    private String text(String type, String content) throws Exception {
        var event = JSON.createObjectNode().put("aibotid", "bot").put("msgid", "m1")
                .put("msgtype", "text").put("chattype", type);
        if (type.equals("group")) event.put("chatid", "group-1");
        event.putObject("from").put("userid", "user-1");
        event.putObject("text").put("content", content);
        return event.toString();
    }

    private JsonNode send(String payload, int expected) throws Exception {
        return send(payload, expected, NOW);
    }

    private JsonNode send(String payload, int expected, String time) throws Exception {
        var req = JSON.readTree(crypto.encrypt(payload, time, "123"));
        var response = mvc.perform(post(PATH).param("timestamp", time).param("nonce", "123")
                .param("msg_signature", req.path("msgsignature").asText()).contentType("application/json")
                .content(JSON.writeValueAsBytes(Map.of("encrypt", req.path("encrypt"))))).andReturn().getResponse();
        assertEquals(expected, response.getStatus());
        if (expected != 200 || response.getContentAsByteArray().length == 0) return null;
        var result = JSON.readTree(response.getContentAsByteArray());
        var plain = crypto.decrypt(result.path("msgsignature").asText(), result.path("timestamp").asText(),
                result.path("nonce").asText(), result.path("encrypt").asText());
        var message = JSON.readTree(plain);
        assertEquals("stream", message.path("msgtype").asText());
        return message.path("stream");
    }
}
