package com.aliyun.autowonder.taskpackage;

import com.aliyun.autowonder.artifact.DaemonUploadAuthenticator;
import com.aliyun.autowonder.dispatch.*;
import com.aliyun.autowonder.storage.InMemoryObjectStorage;
import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.core.Logger;
import org.apache.logging.log4j.core.LogEvent;
import org.apache.logging.log4j.core.appender.AbstractAppender;
import org.apache.logging.log4j.core.config.Property;
import org.apache.logging.log4j.core.layout.PatternLayout;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class TaskPackageUrlLoggingTest {
    @Test void buildAndRefreshReturnFullUrlWithoutLoggingCredentials() {
        String signedUrl = "https://example.com/package?OSSAccessKeyId=fake-key&security-token=fake-token&Signature=fake-signature";
        var storage = new InMemoryObjectStorage() {
            @Override public String presignGet(String ref, int ttl) { return signedUrl; }
        };
        List<String> messages = new ArrayList<>();
        var appender = new AbstractAppender("package-url-safety", null, PatternLayout.createDefaultLayout(), true, Property.EMPTY_ARRAY) {
            @Override public void append(LogEvent event) { messages.add(event.getMessage().getFormattedMessage()); }
        };
        var loggers = List.of((Logger) LogManager.getLogger(TaskPackager.class), (Logger) LogManager.getLogger(DaemonTaskPackageController.class));
        var levels = loggers.stream().map(Logger::getLevel).toList(); appender.start();
        for (var logger : loggers) { logger.setLevel(Level.INFO); logger.addAppender(appender); }
        try {
            var ctx = new PackageContext(); ctx.setTenantId(7L); ctx.setWorkitemId(11L); ctx.setDispatchId(30L);
            ctx.setWorkitemTitle("task"); ctx.setWorkitemContentMd("body");
            var result = new TaskPackager(storage, "packages", "https://example.com/mcp").build(ctx);
            assertEquals(signedUrl, result.getDownloadUrl());
            var auth = mock(DaemonUploadAuthenticator.class); var dao = mock(DispatchDao.class);
            when(auth.authenticate(30L, "test-token")).thenReturn(DaemonUploadAuthenticator.AuthResult.success(7L, 20L, 9L));
            var dispatch = new DispatchDO(); dispatch.setId(30L); dispatch.setStatus(DispatchStatus.RUNNING); dispatch.setPackageOssRef(result.getOssRef());
            when(dao.findById(30L)).thenReturn(dispatch);
            var response = new DaemonTaskPackageController(auth, dao, storage).refresh(30L, "test-token");
            assertEquals(signedUrl, ((Map<?, ?>) response.getBody()).get("downloadUrl"));
            assertTrue(messages.stream().anyMatch(message -> message.contains("ttlSeconds=600")));
            for (String message : messages) {
                assertFalse(message.contains(signedUrl)); assertFalse(message.contains("fake-token"));
                assertFalse(message.contains("fake-key")); assertFalse(message.contains("fake-signature"));
            }
        } finally {
            for (int i = 0; i < loggers.size(); i++) { loggers.get(i).removeAppender(appender); loggers.get(i).setLevel(levels.get(i)); }
            appender.stop();
        }
    }
}
