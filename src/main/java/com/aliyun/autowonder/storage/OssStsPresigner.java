package com.aliyun.autowonder.storage;

import com.aliyun.oss.OSS;
import com.aliyun.oss.OSSClientBuilder;
import com.aliyun.oss.model.GeneratePresignedUrlRequest;
import org.springframework.util.StringUtils;
import java.net.URL;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Date;
import java.util.function.Function;

/** One immutable credential/client generation, with signing and retirement under the same lock. */
final class OssStsPresigner implements AutoCloseable {
    private static final Duration SAFETY = Duration.ofSeconds(60);
    private static final Duration FAILURE_COOLDOWN = Duration.ofSeconds(5);

    record Credentials(String accessKeyId, String accessKeySecret, String securityToken, Instant expiration) {
        @Override public String toString() { return "STS credentials [redacted]"; }
        boolean covers(Instant expiry) {
            return StringUtils.hasText(accessKeyId) && StringUtils.hasText(accessKeySecret)
                    && StringUtils.hasText(securityToken) && expiration != null && !expiration.isBefore(expiry.plus(SAFETY));
        }
    }

    @FunctionalInterface
    interface Loader extends AutoCloseable {
        Credentials load();
        @Override default void close() { }
    }

    /** Only locally constructed, credential-free diagnostics may cross the SDK boundary. */
    static final class Failure extends IllegalStateException {
        Failure(String message) { super(message); }
    }

    private final Loader loader;
    private final Clock clock;
    private final Function<Credentials, OSS> clientFactory;
    private Credentials credentials;
    private OSS client;
    private Instant retryAfter = Instant.MIN;
    private Failure lastFailure;
    private boolean closed;

    OssStsPresigner(String endpoint, Loader loader, Clock clock) {
        this(loader, clock, value -> new OSSClientBuilder().build(endpoint,
                value.accessKeyId(), value.accessKeySecret(), value.securityToken()));
    }

    OssStsPresigner(Loader loader, Clock clock, Function<Credentials, OSS> clientFactory) {
        this.loader = loader; this.clock = clock; this.clientFactory = clientFactory;
    }

    synchronized URL sign(GeneratePresignedUrlRequest request, Duration ttl) {
        if (closed) throw new IllegalStateException("OSS STS presigner is closed");
        if (ttl == null || ttl.isNegative() || ttl.isZero()) throw new IllegalArgumentException("Presign TTL must be positive");
        Instant now = clock.instant();
        if (credentials == null || !credentials.covers(now.plus(ttl))) {
            if (now.isBefore(retryAfter)) throw lastFailure;
            try {
                Credentials fresh = loader.load();
                now = clock.instant(); // STS latency must not consume the advertised URL lifetime.
                if (fresh == null || !fresh.covers(now.plus(ttl))) throw unavailable();
                OSS replacement = clientFactory.apply(fresh);
                OSS previous = client;
                client = replacement; credentials = fresh;
                if (previous != null) previous.shutdown();
                retryAfter = Instant.MIN;
                lastFailure = null;
            } catch (RuntimeException failure) {
                retryAfter = clock.instant().plus(FAILURE_COOLDOWN);
                // SDK exceptions can include request URLs and credentials. Do not attach the raw cause.
                lastFailure = failure instanceof Failure safe ? safe : unavailable();
                throw lastFailure;
            }
        }
        Instant expiry = clock.instant().plus(ttl);
        if (!credentials.covers(expiry)) throw unavailable();
        request.setExpiration(Date.from(expiry));
        try { return client.generatePresignedUrl(request); }
        catch (RuntimeException failure) { throw new Failure("OSS STS URL signing failed; check the public endpoint and signing configuration"); }
    }

    private static Failure unavailable() {
        return new Failure("OSS STS presigning unavailable: cannot obtain credentials covering the requested URL lifetime; check STS access, role permissions and session duration");
    }

    @Override public synchronized void close() {
        if (closed) return;
        closed = true;
        try { if (client != null) client.shutdown(); }
        finally { credentials = null; client = null; loader.close(); }
    }
}
