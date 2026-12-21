package com.aliyun.autowonder.storage;

import com.aliyun.oss.OSS;
import com.aliyun.oss.OSSClientBuilder;
import com.aliyun.oss.HttpMethod;
import com.aliyun.oss.model.GeneratePresignedUrlRequest;
import org.junit.jupiter.api.Test;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class OssStsPresignerTest {
    private static final String ENDPOINT = "https://oss-cn-beijing.aliyuncs.com";
    private static final Instant START = Instant.parse("2026-12-10T00:00:00Z");
    private static class MutableClock extends Clock {
        volatile Instant now = START;
        public ZoneId getZone() { return ZoneOffset.UTC; }
        public Clock withZone(ZoneId zone) { return this; }
        public Instant instant() { return now; }
    }
    private static OssStsPresigner.Credentials credentials(Instant expiry) {
        return new OssStsPresigner.Credentials("test-sts-id", "test-sts-secret", "test-sts-token", expiry);
    }
    private static GeneratePresignedUrlRequest request() { return new GeneratePresignedUrlRequest("bucket", "key"); }

    @Test void preservesFullTtlsAndUsesCachedTemporaryCredentials() {
        var clock = new MutableClock(); var calls = new AtomicInteger();
        try (var signer = new OssStsPresigner(ENDPOINT, () -> { calls.incrementAndGet(); return credentials(clock.instant().plusSeconds(7200)); }, clock)) {
            for (int ttl : new int[]{600, 1200, 3600}) {
                var req = request(); String url = signer.sign(req, Duration.ofSeconds(ttl)).toString();
                assertTrue(url.contains("OSSAccessKeyId=test-sts-id"));
                assertTrue(url.contains("security-token=test-sts-token"));
                assertEquals(START.plusSeconds(ttl), req.getExpiration().toInstant());
            }
            assertEquals(1, calls.get());
        }
    }

    @Test void refreshesBeforeAFullHourNoLongerFitsAndSamplesTimeAfterRefresh() {
        var clock = new MutableClock(); var calls = new AtomicInteger();
        try (var signer = new OssStsPresigner(ENDPOINT, () -> {
            if (calls.incrementAndGet() > 1) clock.now = clock.now.plusSeconds(3);
            return credentials(clock.instant().plusSeconds(7200));
        }, clock)) {
            signer.sign(request(), Duration.ofHours(1));
            clock.now = START.plusSeconds(3540); // exactly 3600 + 60 seconds remain
            signer.sign(request(), Duration.ofHours(1)); assertEquals(1, calls.get());
            clock.now = clock.now.plusSeconds(1);
            var req = request(); signer.sign(req, Duration.ofHours(1));
            assertEquals(2, calls.get()); assertEquals(clock.now.plusSeconds(3600), req.getExpiration().toInstant());
        }
    }

    @Test void concurrentRefreshLoadsOnlyOneGeneration() throws Exception {
        var clock = new MutableClock(); var calls = new AtomicInteger();
        try (var signer = new OssStsPresigner(ENDPOINT, () -> { calls.incrementAndGet(); return credentials(clock.instant().plusSeconds(7200)); }, clock);
             var pool = Executors.newFixedThreadPool(8)) {
            signer.sign(request(), Duration.ofHours(1)); clock.now = START.plusSeconds(4000);
            var start = new CountDownLatch(1); var futures = new ArrayList<Future<String>>();
            for (int i = 0; i < 24; i++) futures.add(pool.submit(() -> { start.await(); return signer.sign(request(), Duration.ofHours(1)).toString(); }));
            start.countDown(); for (var future : futures) assertTrue(future.get(10, TimeUnit.SECONDS).contains("security-token="));
            assertEquals(2, calls.get());
        }
    }

    @Test void shortExpiredAndMalformedCredentialsFailClosed() {
        for (var credential : List.of(credentials(START.minusSeconds(1)), credentials(START.plusSeconds(3659)),
                new OssStsPresigner.Credentials("id", "secret", "", START.plusSeconds(7200)))) {
            try (var signer = new OssStsPresigner(ENDPOINT, () -> credential, new MutableClock())) {
                assertThrows(IllegalStateException.class, () -> signer.sign(request(), Duration.ofHours(1)));
            }
        }
    }

    @Test void failedRefreshNeverReusesInsufficientCredentialsAndCoalescesFailures() {
        var clock = new MutableClock(); var calls = new AtomicInteger();
        try (var signer = new OssStsPresigner(ENDPOINT, () -> {
            if (calls.incrementAndGet() > 1) throw new IllegalStateException("secret-token-in-remote-error");
            return credentials(clock.now.plusSeconds(7200));
        }, clock)) {
            signer.sign(request(), Duration.ofHours(1)); clock.now = START.plusSeconds(7100);
            for (int i = 0; i < 4; i++) {
                var error = assertThrows(IllegalStateException.class, () -> signer.sign(request(), Duration.ofHours(1)));
                assertFalse(error.toString().contains("secret-token")); assertNull(error.getCause());
            }
            assertEquals(2, calls.get());
        }
    }

    @Test void realGzipSignatureMatchesHeaderAndServiceOperationsStayIndependent() {
        var service = mock(OSS.class);
        var signer = new OssStsPresigner(ENDPOINT, () -> credentials(START.plusSeconds(7200)), new MutableClock());
        try (var storage = new AliyunOssObjectStorage(service, signer)) {
            String actual = storage.presignPut("bucket", "key", Duration.ofMinutes(20), "application/gzip");
            OSS expectedSigner = new OSSClientBuilder().build(ENDPOINT, "test-sts-id", "test-sts-secret", "test-sts-token");
            try {
                var req = request(); req.setMethod(HttpMethod.PUT); req.setExpiration(Date.from(START.plusSeconds(1200))); req.setContentType("application/gzip");
                assertEquals(expectedSigner.generatePresignedUrl(req).toString(), actual);
                var untyped = request(); untyped.setMethod(HttpMethod.PUT); untyped.setExpiration(req.getExpiration());
                assertNotEquals(expectedSigner.generatePresignedUrl(untyped).toString(), actual);
            } finally { expectedSigner.shutdown(); }
            storage.put("bucket", "key", new byte[]{1}); storage.exists("bucket/key"); storage.delete("bucket/key");
            verify(service).putObject(eq("bucket"), eq("key"), any(java.io.InputStream.class));
            verify(service).doesObjectExist("bucket", "key"); verify(service).deleteObject("bucket", "key");
        }
        verify(service).shutdown();
    }

    @Test void rotationRetiresClientsAndCloseIsIdempotent() throws Exception {
        var clock = new MutableClock(); var first = mock(OSS.class); var second = mock(OSS.class);
        when(first.generatePresignedUrl(any())).thenReturn(new java.net.URL("https://example.com/first"));
        when(second.generatePresignedUrl(any())).thenReturn(new java.net.URL("https://example.com/second"));
        var loader = mock(OssStsPresigner.Loader.class);
        when(loader.load()).thenAnswer(call -> credentials(clock.now.plusSeconds(7200)));
        var index = new AtomicInteger();
        var signer = new OssStsPresigner(loader, clock, credential -> index.getAndIncrement() == 0 ? first : second);
        signer.sign(request(), Duration.ofHours(1)); clock.now = START.plusSeconds(4000);
        signer.sign(request(), Duration.ofHours(1)); verify(first).shutdown(); verify(second, never()).shutdown();
        signer.close(); signer.close(); verify(first).shutdown(); verify(second).shutdown(); verify(loader).close();
        assertThrows(IllegalStateException.class, () -> signer.sign(request(), Duration.ofMinutes(10)));
        assertFalse(credentials(START).toString().contains("test-sts"));
    }
}
