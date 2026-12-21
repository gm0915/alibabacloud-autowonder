package com.aliyun.autowonder.runtimeinstance;

import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.*;
import java.time.*;
import java.util.*;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * Scope-separated opaque bearer credentials. State is stored only through SecretCrypto, never in
 * snapshots.
 */
@Service
public class RuntimeCredentialService {
    public enum Scope {
        REGISTRATION,
        BOOTSTRAP,
        MANAGER
    }

    public record State(
            String registration,
            String bootstrap,
            String manager,
            String previousManager,
            long issuedAt,
            long managerIssuedAt,
            long previousUntil,
            boolean exchanged) {
        @Override
        public String toString() {
            return "RuntimeCredentialState[REDACTED]";
        }
    }

    /** Single future Manager key, never accepted by ordinary authentication. */
    public record ManagerKey(String key, long issuedAt) {
        @Override
        public String toString() {
            return "ManagerKey[REDACTED]";
        }
    }

    public ManagerKey prepareManager() {
        return new ManagerKey(secret(), clock.instant().getEpochSecond());
    }

    public State activateManager(State current, ManagerKey next) {
        return new State(
                current.registration,
                current.bootstrap,
                next.key,
                current.manager,
                current.issuedAt,
                next.issuedAt,
                clock.instant().getEpochSecond() + 300,
                current.exchanged);
    }

    public String issuePending(
            State current, ManagerKey next, long tenant, long instance, long workspace) {
        return issue(activateManager(current, next), tenant, instance, workspace, Scope.MANAGER);
    }

    /** Only the exact activation route may use this verifier; ordinary authenticate never does. */
    public InstanceAuth authenticatePending(State current, ManagerKey next, String token) {
        InstanceAuth auth = authenticate(activateManager(current, next), token);
        if (auth.scope != Scope.MANAGER || !Objects.equals(auth.credentialKeyId, keyId(next.key)))
            throw denied();
        return auth;
    }

    public boolean pendingAuthorized(ManagerKey next, InstanceAuth auth) {
        return auth.scope == Scope.MANAGER
                && auth.credentialExpiresAt > clock.instant().getEpochSecond()
                && next.issuedAt + 2592000 > clock.instant().getEpochSecond()
                && Objects.equals(auth.credentialKeyId, keyId(next.key));
    }

    public record InstanceAuth(
            long tenantId,
            long instanceId,
            long workspaceId,
            Scope scope,
            String credentialKeyId,
            boolean previousManager,
            long credentialExpiresAt) {
        public InstanceAuth(long tenantId, long instanceId, long workspaceId, Scope scope) {
            this(tenantId, instanceId, workspaceId, scope, null, false, Long.MAX_VALUE);
        }
    }

    private final Clock clock;

    public RuntimeCredentialService() {
        this(Clock.systemUTC());
    }

    public RuntimeCredentialService(Clock clock) {
        this.clock = clock;
    }

    public State create() {
        long now = clock.instant().getEpochSecond();
        return new State(secret(), secret(), secret(), null, now, now, 0, false);
    }

    public State exchanged(State s) {
        return new State(
                s.registration,
                s.bootstrap,
                s.manager,
                s.previousManager,
                s.issuedAt,
                s.managerIssuedAt,
                s.previousUntil,
                true);
    }

    public State rotateManager(State s) {
        long now = clock.instant().getEpochSecond();
        return new State(
                s.registration,
                s.bootstrap,
                secret(),
                s.manager,
                s.issuedAt,
                now,
                now + 300,
                s.exchanged);
    }

    public State revokePreviousManager(State s) {
        return new State(
                s.registration,
                s.bootstrap,
                s.manager,
                null,
                s.issuedAt,
                s.managerIssuedAt,
                0,
                s.exchanged);
    }

    public String issue(State s, long tenant, long instance, long workspace, Scope scope) {
        if (tenant <= 0 || instance <= 0 || workspace <= 0)
            throw new IllegalArgumentException("invalid instance identity");
        long expiry =
                switch (scope) {
                    case REGISTRATION -> s.issuedAt + 600;
                    case BOOTSTRAP -> s.issuedAt + 31536000;
                    case MANAGER -> s.managerIssuedAt + 2592000;
                };
        String payload = tenant + ":" + instance + ":" + workspace + ":" + scope + ":" + expiry;
        String body =
                Base64.getUrlEncoder()
                        .withoutPadding()
                        .encodeToString(payload.getBytes(StandardCharsets.UTF_8));
        return "awrt1." + body + "." + sign(key(s, scope), body);
    }

    /**
     * Untrusted addressing is used only for the bounded tenant/id lookup; authenticate must follow.
     */
    public InstanceAuth address(String token) {
        return parse(token).auth;
    }

    public InstanceAuth authenticate(State s, String token) {
        Parsed p = parse(token);
        if (p.expiry <= clock.instant().getEpochSecond()) throw denied();
        String usedKey = key(s, p.auth.scope);
        boolean previous = false;
        boolean valid = equal(sign(usedKey, p.body), p.signature);
        if (!valid
                && p.auth.scope == Scope.MANAGER
                && s.previousManager != null
                && clock.instant().getEpochSecond() < s.previousUntil) {
            usedKey = s.previousManager;
            valid = equal(sign(usedKey, p.body), p.signature);
            previous = valid;
        }
        if (!valid) throw denied();
        return new InstanceAuth(
                p.auth.tenantId,
                p.auth.instanceId,
                p.auth.workspaceId,
                p.auth.scope,
                keyId(usedKey),
                previous,
                p.expiry);
    }

    public boolean stillAuthorized(State state, InstanceAuth auth) {
        if (auth.credentialExpiresAt <= clock.instant().getEpochSecond()) return false;
        if (Objects.equals(auth.credentialKeyId, keyId(key(state, auth.scope)))) return true;
        return auth.scope == Scope.MANAGER
                && state.previousManager != null
                && clock.instant().getEpochSecond() < state.previousUntil
                && Objects.equals(auth.credentialKeyId, keyId(state.previousManager));
    }

    public String managerKeyId(State state) {
        return keyId(state.manager);
    }

    private static String keyId(String key) {
        try {
            return HexFormat.of()
                    .formatHex(
                            MessageDigest.getInstance("SHA-256")
                                    .digest(Base64.getUrlDecoder().decode(key)));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    private record Parsed(InstanceAuth auth, long expiry, String body, String signature) {}

    private Parsed parse(String token) {
        try {
            if (token == null || token.length() > 1024) throw denied();
            String[] t = token.split("\\.", -1);
            if (t.length != 3 || !t[0].equals("awrt1")) throw denied();
            String[] v =
                    new String(Base64.getUrlDecoder().decode(t[1]), StandardCharsets.UTF_8)
                            .split(":", -1);
            if (v.length != 5) throw denied();
            for (int i : new int[] {0, 1, 2, 4})
                if (!v[i].matches("[1-9][0-9]{0,18}")) throw denied();
            return new Parsed(
                    new InstanceAuth(
                            Long.parseLong(v[0]),
                            Long.parseLong(v[1]),
                            Long.parseLong(v[2]),
                            Scope.valueOf(v[3])),
                    Long.parseLong(v[4]),
                    t[1],
                    t[2]);
        } catch (RuntimeException e) {
            throw denied();
        }
    }

    private static String key(State s, Scope scope) {
        return switch (scope) {
            case REGISTRATION -> s.registration;
            case BOOTSTRAP -> s.bootstrap;
            case MANAGER -> s.manager;
        };
    }

    private static String secret() {
        byte[] b = new byte[32];
        new SecureRandom().nextBytes(b);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(b);
    }

    private static String sign(String key, String body) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(Base64.getUrlDecoder().decode(key), "HmacSHA256"));
            return Base64.getUrlEncoder()
                    .withoutPadding()
                    .encodeToString(mac.doFinal(body.getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("credential signing unavailable", e);
        }
    }

    private static boolean equal(String a, String b) {
        return MessageDigest.isEqual(
                a.getBytes(StandardCharsets.US_ASCII), b.getBytes(StandardCharsets.US_ASCII));
    }

    private static SecurityException denied() {
        return new SecurityException("invalid runtime credential");
    }
}
