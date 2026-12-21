package com.aliyun.autowonder.integration.wecom;

import com.aliyun.autowonder.im.PlatformImChannelConfigDO;
import com.aliyun.autowonder.im.PlatformImChannelConfigService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RestController;

import javax.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;

/** WeCom smart bot URL mode. Only the signed, encrypted JSON protocol is accepted here. */
@RestController
public class WecomCallbackController {
    private static final Logger log = LoggerFactory.getLogger(WecomCallbackController.class);
    private static final int MAX_BODY = 256 * 1024;

    private final PlatformImChannelConfigService configs;
    private final WecomInboundService inbound;
    private final WecomInbox inbox;
    private final WecomCallbackStreams streams;

    public WecomCallbackController(PlatformImChannelConfigService configs, WecomInboundService inbound,
                                   WecomInbox inbox, WecomCallbackStreams streams) {
        this.configs = configs;
        this.inbound = inbound;
        this.inbox = inbox;
        this.streams = streams;
    }

    @RequestMapping(value = "/api/integrations/wecom/callback", method = {RequestMethod.GET, RequestMethod.POST})
    public ResponseEntity<String> callback(HttpServletRequest request) {
        try {
            var config = configs.findNotify("WECOM");
            if (config == null || !"WECOM".equals(config.getProvider())
                    || !Integer.valueOf(1).equals(config.getEnabled())
                    || PlatformImChannelConfigService.isLongConnection(config)
                    || !"WECOM".equals(configs.selectedProvider())) {
                return ResponseEntity.notFound().build();
            }
            String time = request.getParameter("timestamp");
            String nonce = request.getParameter("nonce");
            String signature = request.getParameter("msg_signature");
            long now = Instant.now().getEpochSecond();
            long seconds = Long.parseLong(time);
            if (seconds < now - 300 || seconds > now + 300 || nonce == null || nonce.isBlank()
                    || nonce.length() > 256 || signature == null || signature.length() != 40) {
                return ResponseEntity.status(403).build();
            }
            boolean verify = "GET".equals(request.getMethod());
            String encrypted;
            if (verify) {
                encrypted = request.getParameter("echostr");
            } else {
                byte[] bytes = request.getInputStream().readNBytes(MAX_BODY + 1);
                if (bytes.length > MAX_BODY) {
                    return ResponseEntity.status(413).build();
                }
                JsonNode envelope = WecomProtocol.parse(new String(bytes, StandardCharsets.UTF_8));
                if (envelope == null || !envelope.path("encrypt").isTextual()) {
                    return ResponseEntity.badRequest().build();
                }
                encrypted = envelope.get("encrypt").textValue();
            }
            var credentials = configs.decryptNotifyCredentials(config);
            if (credentials == null) {
                return ResponseEntity.notFound().build();
            }
            var crypto = new WecomCallbackCrypto(credentials.verificationToken(), credentials.encryptKey());
            String plain = crypto.decrypt(signature, time, nonce, encrypted);
            if (verify) {
                // A signed POST envelope must not be usable as a plaintext echo challenge.
                if (plain.stripLeading().startsWith("{")) {
                    return ResponseEntity.status(403).build();
                }
                return ResponseEntity.ok().contentType(MediaType.TEXT_PLAIN).body(plain);
            }
            JsonNode event = WecomProtocol.parse(plain);
            if (event == null || !event.isObject()) {
                return ResponseEntity.badRequest().build();
            }
            String bot = field(event, "aibotid", 128);
            if (config.getAppKey() != null && !config.getAppKey().isBlank() && !config.getAppKey().equals(bot)) {
                return ResponseEntity.status(403).build();
            }
            var reply = receive(config, event, bot, seconds);
            if (reply == null) {
                return ResponseEntity.ok().build();
            }
            var json = JsonNodeFactory.instance.objectNode().put("msgtype", "stream");
            json.putObject("stream").put("id", reply.id()).put("finish", reply.finish()).put("content", reply.content());
            return ResponseEntity.ok().contentType(MediaType.APPLICATION_JSON)
                    .body(crypto.encrypt(json.toString(), Long.toString(now), nonce));
        } catch (IllegalArgumentException denied) {
            return ResponseEntity.status(403).build();
        } catch (IOException | RuntimeException unavailable) {
            log.warn("WeCom callback processing unavailable errorType={}", unavailable.getClass().getSimpleName());
            return ResponseEntity.status(503).build();
        }
    }

    private WecomCallbackStreams.Reply receive(PlatformImChannelConfigDO config, JsonNode event,
                                               String bot, long seconds) {
        String type = event.path("msgtype").asText();
        if (!"text".equals(type) && !"stream".equals(type)) {
            return null;
        }
        String chatType = field(event, "chattype", 12);
        String user = field(event.path("from"), "userid", 256);
        boolean group = "group".equals(chatType);
        if (!group && !"single".equals(chatType)) {
            return null;
        }
        String chat = group ? field(event, "chatid", 256) : user;
        if ("stream".equals(type)) {
            String id = field(event.path("stream"), "id", 64);
            if (!group || !id.matches("[0-9a-f]{64}")) {
                return null;
            }
            return streams.refresh(config, id, bot, chat, user);
        }
        String msgId = field(event, "msgid", 128);
        String content = event.path("text").path("content").textValue();
        if (content == null || content.isBlank()) {
            return null;
        }
        // The URL protocol delivers group text only when the bot was addressed. Some clients strip the mention.
        var message = new WecomProtocol.Inbound(msgId, chat, chatType, user, content, seconds * 1000, group);
        var action = inbound.decide(config, message);
        if (action == null) {
            return null;
        }
        String id = WecomCallbackStreams.id(chat, msgId, user);
        if (action.reply() != null) {
            return new WecomCallbackStreams.Reply(id, true, action.reply());
        }
        streams.begin(config, id, bot, chat, user, action.binding());
        if (!inbox.accept(config, message, action.command())) {
            return null;
        }
        return streams.refresh(config, id, bot, chat, user);
    }

    private static String field(JsonNode node, String name, int maxLength) {
        String value = node.path(name).textValue();
        if (value == null || value.isBlank() || value.length() > maxLength || value.indexOf(0) >= 0) {
            throw new IllegalArgumentException();
        }
        return value;
    }
}
