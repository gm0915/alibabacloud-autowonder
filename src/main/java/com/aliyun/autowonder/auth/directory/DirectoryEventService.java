package com.aliyun.autowonder.auth.directory;

import static com.aliyun.autowonder.auth.directory.NativeDirectoryPullService.*;

import com.aliyun.autowonder.auth.directory.dto.DirectoryConfigurationRequest;
import com.aliyun.autowonder.json.JSON;
import com.aliyun.autowonder.security.crypto.SecretCrypto;

import org.springframework.context.ApplicationContext;
import org.springframework.context.event.ContextClosedEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.w3c.dom.Document;
import org.xml.sax.InputSource;

import java.io.StringReader;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;

/** 先验签、租户绑定和同源去重，再入库重读；通知不直接覆盖人员属性。 */
@Service
public class DirectoryEventService {
    private static final org.slf4j.Logger LOG =
            org.slf4j.LoggerFactory.getLogger(DirectoryEventService.class);

    @org.springframework.beans.factory.annotation.Autowired
    private DirectoryScheduleService scheduling;

    private final DirectoryEventDao dao;
    private final DirectorySourceService sources;
    private final DirectoryConfigurationService configs;
    private final SecretCrypto keys;
    private final DirectorySyncService sync;
    private final DirectoryPublishService publisher;
    private final DirectoryAuditService audits;

    public DirectoryEventService(
            DirectoryEventDao dao,
            DirectorySourceService sources,
            DirectoryConfigurationService configs,
            SecretCrypto keys,
            DirectorySyncService sync,
            DirectoryPublishService publisher,
            DirectoryAuditService audits) {
        this.dao = dao;
        this.sources = sources;
        this.configs = configs;
        this.keys = keys;
        this.sync = sync;
        this.publisher = publisher;
        this.audits = audits;
    }

    @Transactional
    public Map<String, Object> credentials(
            Long sourceId, Long version, String token, String encryptKey, boolean clear) {
        var source = sources.findRequired(sourceId);
        if (!Set.of("DINGTALK", "FEISHU", "WECOM").contains(source.getSourceType()))
            throw DirectoryMappingService.invalid();
        if (!clear
                && (token == null || token.isBlank() || encryptKey == null || encryptKey.isBlank()))
            throw DirectoryMappingService.invalid();
        if (!clear
                && !"FEISHU".equals(source.getSourceType())
                && !encryptKey.matches("[A-Za-z0-9+/]{43}"))
            throw DirectoryMappingService.invalid();
        var request = new DirectoryConfigurationRequest();
        request.setExpectedVersion(version);
        configs.save(sourceId, request);
        if (clear) dao.revoke(sourceId);
        else {
            var row = new DirectoryEventCredentialDO();
            row.setSourceId(sourceId);
            row.setTokenRef(keys.encrypt(token));
            row.setEncryptKeyRef(keys.encrypt(encryptKey));
            dao.credentialSave(row);
        }
        audits.write(
                sourceId,
                null,
                configs.required(sourceId).getVersion(),
                clear ? "EVENT_CREDENTIAL_REVOKED" : "EVENT_CREDENTIAL_UPDATED",
                null,
                null,
                null,
                null);
        return Map.of("configured", !clear, "version", configs.required(sourceId).getVersion());
    }

    public String challenge(Long sourceId, Map<String, String> query) {
        var source = sources.findRequired(sourceId);
        if (!"WECOM".equals(source.getSourceType())) throw DirectoryMappingService.invalid();
        var credential = requiredCredential(sourceId);
        String token = keys.decrypt(credential.getTokenRef()),
                key = keys.decrypt(credential.getEncryptKeyRef());
        String timestamp = required(query, "timestamp"),
                nonce = required(query, "nonce"),
                encrypted = required(query, "echostr");
        DirectoryEventCrypto.timestamp(timestamp);
        DirectoryEventCrypto.check(
                DirectoryEventCrypto.signature("SHA-1", token, timestamp, nonce, encrypted),
                query.get("msg_signature"));
        return DirectoryEventCrypto.decryptCorporate(encrypted, key, source.getTenantScope());
    }

    public Object receive(
            Long sourceId, String body, Map<String, String> query, Map<String, String> headers) {
        if (body == null || body.length() > 1024 * 1024) throw DirectoryMappingService.invalid();
        var source = sources.findRequired(sourceId);
        var credential = requiredCredential(sourceId);
        String token = keys.decrypt(credential.getTokenRef()),
                key = keys.decrypt(credential.getEncryptKeyRef());
        return switch (source.getSourceType()) {
            case "DINGTALK" -> ding(source, credential, token, key, body, query);
            case "FEISHU" -> {
                Map<String, String> normalizedHeaders =
                        new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
                normalizedHeaders.putAll(headers);
                yield feishu(source, credential, token, key, body, normalizedHeaders);
            }
            case "WECOM" -> wecom(source, credential, token, key, body, query);
            default -> throw DirectoryMappingService.invalid();
        };
    }

    private Object ding(
            DirectorySourceDO source,
            DirectoryEventCredentialDO credential,
            String token,
            String key,
            String body,
            Map<String, String> query) {
        String timestamp = required(query, "timestamp"),
                nonce = required(query, "nonce"),
                encrypted = required(map(JSON.parseObject(body)), "encrypt");
        DirectoryEventCrypto.timestamp(timestamp);
        DirectoryEventCrypto.check(
                DirectoryEventCrypto.signature("SHA-1", token, timestamp, nonce, encrypted),
                query.get("signature"));
        var settings = configs.config(configs.required(source.getId()));
        String receiver = text(settings.getOrDefault("eventReceiverId", settings.get("appId")));
        if (receiver == null) throw DirectoryMappingService.invalid();
        var payload =
                map(
                        JSON.parseObject(
                                DirectoryEventCrypto.decryptCorporate(encrypted, key, receiver)));
        String type = required(payload, "EventType");
        if (!"check_url".equals(type)) {
            if (!source.getTenantScope().equals(required(payload, "CorpId")))
                throw DirectoryMappingService.invalid();
            Object ids = payload.get("UserId");
            Collection<?> members =
                    ids instanceof Collection<?> c ? c : ids == null ? List.of("") : List.of(ids);
            for (Object userId : members)
                enqueue(
                        source,
                        credential,
                        text(
                                payload.getOrDefault(
                                        "EventId",
                                        DirectoryConfigurationService.digest(
                                                JSON.toJSONString(payload)))),
                        "user_leave_org".equals(type) ? "EXPLICIT_DISABLE" : "REREAD",
                        userId.toString());
        }
        String now = Long.toString(Instant.now().getEpochSecond()),
                responseNonce = UUID.randomUUID().toString(),
                response = DirectoryEventCrypto.encryptCorporate("success", key, receiver);
        return Map.of(
                "msg_signature",
                DirectoryEventCrypto.signature("SHA-1", token, now, responseNonce, response),
                "timeStamp",
                now,
                "nonce",
                responseNonce,
                "encrypt",
                response);
    }

    private Object feishu(
            DirectorySourceDO source,
            DirectoryEventCredentialDO credential,
            String token,
            String key,
            String body,
            Map<String, String> headers) {
        // Feishu URL verification can omit signing headers. Authenticate signed bodies
        // before decoding, and never let a failed signature fall back to that exception.
        boolean signed = headers.containsKey("x-lark-signature");
        if (signed) {
            DirectoryEventCrypto.feishuSignature(
                    required(headers, "x-lark-request-timestamp"),
                    required(headers, "x-lark-request-nonce"),
                    key,
                    body,
                    required(headers, "x-lark-signature"));
        }
        var envelope = map(JSON.parseObject(body));
        String encrypted = required(envelope, "encrypt");
        var payload = map(JSON.parseObject(DirectoryEventCrypto.decryptFeishu(encrypted, key)));
        if ("url_verification".equals(text(payload.get("type")))) {
            constantToken(token, text(payload.get("token")));
            return Map.of("challenge", required(payload, "challenge"));
        }
        if (!signed) throw DirectoryMappingService.invalid();
        var header = map(payload.get("header"));
        constantToken(token, text(header.get("token")));
        if (!source.getTenantScope().equals(required(header, "tenant_key")))
            throw DirectoryMappingService.invalid();
        var config = configs.config(configs.required(source.getId()));
        if (!Objects.equals(text(config.get("appId")), required(header, "app_id")))
            throw DirectoryMappingService.invalid();
        String eventType = required(header, "event_type");
        var event = map(payload.get("event"));
        String userId = text(map(event.get("object")).get("user_id"));
        if (userId == null) userId = text(event.get("user_id"));
        enqueue(
                source,
                credential,
                required(header, "event_id"),
                "contact.user.deleted_v3".equals(eventType) ? "EXPLICIT_DISABLE" : "REREAD",
                userId);
        return Map.of("code", 0);
    }

    private Object wecom(
            DirectorySourceDO source,
            DirectoryEventCredentialDO credential,
            String token,
            String key,
            String body,
            Map<String, String> query) {
        String timestamp = required(query, "timestamp"),
                nonce = required(query, "nonce"),
                encrypted = xml(body, "Encrypt");
        DirectoryEventCrypto.timestamp(timestamp);
        DirectoryEventCrypto.check(
                DirectoryEventCrypto.signature("SHA-1", token, timestamp, nonce, encrypted),
                query.get("msg_signature"));
        String clear =
                DirectoryEventCrypto.decryptCorporate(encrypted, key, source.getTenantScope());
        if (!source.getTenantScope().equals(xml(clear, "ToUserName")))
            throw DirectoryMappingService.invalid();
        String eventType = xml(clear, "ChangeType"), userId = optionalXml(clear, "UserID");
        enqueue(
                source,
                credential,
                DirectoryConfigurationService.digest(clear),
                "delete_user".equals(eventType) ? "EXPLICIT_DISABLE" : "REREAD",
                userId);
        return "success";
    }

    private void enqueue(
            DirectorySourceDO source,
            DirectoryEventCredentialDO credential,
            String eventId,
            String type,
            String externalId) {
        if (externalId != null && externalId.length() > 255)
            throw DirectoryMappingService.invalid();
        var event = new DirectoryEventDO();
        event.setSourceId(source.getId());
        event.setCredentialVersion(credential.getVersion());
        event.setEventId(
                DirectoryConfigurationService.digest(
                        eventId + ":" + Objects.toString(externalId, "")));
        event.setEventType(type);
        event.setExternalId(externalId == null || externalId.isBlank() ? null : externalId);
        event.setStatus(
                Integer.valueOf(1).equals(source.getEnabled()) ? "PENDING" : "IGNORED_PAUSED");
        dao.receive(event);
    }

    public java.util.List<Map<String, Object>> list(Long sourceId) {
        sources.findRequired(sourceId);
        return dao.list(sourceId);
    }

    @Transactional
    public void retry(Long sourceId, Long eventId, Long expectedVersion) {
        var source = sources.findRequired(sourceId);
        var config = configs.required(sourceId);
        var credential = requiredCredential(sourceId);
        var event = dao.find(sourceId, eventId);
        if (!Integer.valueOf(1).equals(source.getEnabled())
                || !Objects.equals(expectedVersion, config.getVersion())
                || event == null
                || !Objects.equals(credential.getVersion(), event.getCredentialVersion())
                || dao.retry(sourceId, eventId) != 1) throw DirectoryMappingService.invalid();
        audits.write(
                sourceId,
                null,
                config.getVersion(),
                "EVENT_RETRY",
                "event:" + eventId,
                null,
                null,
                null);
    }

    @org.springframework.beans.factory.annotation.Autowired
    private ApplicationContext applicationContext;

    private final ReentrantLock consumer = new ReentrantLock();
    private volatile boolean closing;

    // ContextClosedEvent precedes singleton destruction, including Hikari shutdown.
    @EventListener
    public void stopConsuming(ContextClosedEvent event) {
        if (event.getApplicationContext() != applicationContext) return;
        closing = true;
        try {
            if (consumer.tryLock(10, TimeUnit.SECONDS)) {
                consumer.unlock();
            } else {
                LOG.warn("Directory event consumer still active after shutdown grace period");
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    @Scheduled(fixedDelay = 1000, initialDelay = 10000)
    public void consume() {
        if (!consumer.tryLock()) return;
        try {
            if (!closing) consumeBatch();
        } finally {
            consumer.unlock();
        }
    }

    private void consumeBatch() {
        dao.recover();
        if (closing) return;
        Set<Long> reread = new HashSet<>();
        for (var event : dao.pending()) {
            if (closing) return;
            if (dao.claim(event.getId()) != 1) continue;
            try {
                var source = sources.findRequired(event.getSourceId());
                var credential = dao.credential(source.getId());
                if (!Integer.valueOf(1).equals(source.getEnabled())
                        || credential == null
                        || credential.getTokenRef() == null
                        || credential.getTokenRef().isBlank()
                        || !Objects.equals(credential.getVersion(), event.getCredentialVersion())) {
                    dao.finish(event.getId(), "IGNORED_STALE");
                    continue;
                }
                if ("EXPLICIT_DISABLE".equals(event.getEventType())
                        && event.getExternalId() != null)
                    publisher.disableFromTrustedEvent(source.getId(), event.getExternalId());
                if (!reread.contains(source.getId())) {
                    var run = sync.run(source.getId(), false, null);
                    if ("FAILED".equals(run.getStatus())) {
                        var retryAt = scheduling.nextRetry(source.getId());
                        if (retryAt != null) {
                            dao.deferUntil(event.getId(), retryAt);
                            continue;
                        }
                        throw DirectoryMappingService.invalid();
                    }
                    if ("PENDING_REVIEW".equals(run.getStatus())) {
                        dao.finish(event.getId(), "REVIEW_REQUIRED");
                        continue;
                    }
                    reread.add(source.getId());
                }
                dao.finish(event.getId(), "SUCCEEDED");
            } catch (DirectoryLeaseUnavailableException leased) {
                dao.defer(event.getId());
            } catch (RuntimeException exception) {
                dao.finish(
                        event.getId(),
                        event.getAttempts() != null && event.getAttempts() >= 4 ? "DLQ" : "RETRY");
                LOG.warn(
                        "Directory event processing failed: sourceId={}, eventId={}, category={}",
                        event.getSourceId(),
                        event.getId(),
                        exception.getClass().getSimpleName());
            }
        }
    }

    private DirectoryEventCredentialDO requiredCredential(Long id) {
        var row = dao.credential(id);
        if (row == null || row.getTokenRef() == null || row.getTokenRef().isBlank())
            throw DirectoryMappingService.invalid();
        return row;
    }

    private void constantToken(String expected, String actual) {
        if (actual == null
                || !java.security.MessageDigest.isEqual(
                        expected.getBytes(java.nio.charset.StandardCharsets.UTF_8),
                        actual.getBytes(java.nio.charset.StandardCharsets.UTF_8)))
            throw DirectoryMappingService.invalid();
    }

    private String xml(String body, String field) {
        String value = optionalXml(body, field);
        if (value == null) throw DirectoryMappingService.invalid();
        return value;
    }

    private String optionalXml(String body, String field) {
        try {
            var factory = DocumentBuilderFactory.newInstance();
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            factory.setFeature("http://xml.org/sax/features/external-general-entities", false);
            factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
            factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
            factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
            Document document =
                    factory.newDocumentBuilder().parse(new InputSource(new StringReader(body)));
            var nodes = document.getElementsByTagName(field);
            if (nodes.getLength() > 1) throw DirectoryMappingService.invalid();
            return nodes.getLength() == 0 ? null : nodes.item(0).getTextContent();
        } catch (Exception exception) {
            throw DirectoryMappingService.invalid();
        }
    }
}
