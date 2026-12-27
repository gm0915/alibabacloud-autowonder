package com.aliyun.autowonder.dispatch;

import com.aliyun.autowonder.runtimeinstance.ManagedProtocol.*;
import com.aliyun.autowonder.runtimeinstance.ManagedCompatibilityGate;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Instant;
import java.util.Base64;
import java.util.Objects;

/** Platform-only, scope-separated proof. R1's structural DTO alone grants no authority. */
@Component
public final class ManagedExecutionGrant {
    private static final int MAX_PROOF_BYTES = 8192;
    private static final String SCOPE = "execution/v1";
    private volatile byte[] key;
    private final ManagedExecutionSigningKey keySource;
    private final Clock clock;
    private final java.util.concurrent.ConcurrentMap<String,byte[]> resultVerificationKeys;
    private static final int MAX_RESULT_ORIGIN_BYTES=16384;
    private final ObjectMapper json = new ObjectMapper().setSerializationInclusion(
            com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL);

    public record Verified(InstanceRef instanceRef, ExecutionGrant grant, String reservationId, String resultOriginCapsule) {
        public Verified(InstanceRef instanceRef, ExecutionGrant grant, String reservationId) { this(instanceRef,grant,reservationId,null); }
        @Override public String toString() { return "VerifiedExecution[REDACTED]"; }
    }
    private record Claims(String scope, InstanceRef instanceRef, ExecutionFence fence,
                          String reservationId, String expiresAt) {}

    @Autowired
    public ManagedExecutionGrant(@Value("${autowonder.runtime.execution-signing-key-file:}") String keyFile,
            @Value("${autowonder.runtime.result-verification-key-files:}") String retainedFiles,
            ManagedExecutionSigningKey keySource) {
        this(readKey(keyFile), Clock.systemUTC(), readRetained(retainedFiles), keySource);
    }
    public ManagedExecutionGrant(String keyFile, String retainedFiles) {
        this(keyFile, retainedFiles, null);
    }
    ManagedExecutionGrant(byte[] key, Clock clock) { this(key,clock,java.util.List.of()); }
    ManagedExecutionGrant(byte[] key, Clock clock, java.util.List<byte[]> retained) {
        this(key, clock, retained, null);
    }
    private ManagedExecutionGrant(byte[] key, Clock clock, java.util.List<byte[]> retained, ManagedExecutionSigningKey keySource) {
        this.keySource = keySource;
        this.key = key == null ? null : key.clone();
        if (key != null && key.length < 32) throw new IllegalArgumentException("execution signing key too short");
        this.clock = Objects.requireNonNull(clock);
        if(retained.size()>16) throw new IllegalArgumentException("too many retained result verification keys");
        var keys=new java.util.HashMap<String,byte[]>();
        if(this.key!=null) keys.put(fingerprint(this.key),this.key);
        for(byte[] prior:retained) {
            if(prior==null || prior.length<32 || prior.length>4096) throw new IllegalArgumentException("invalid retained result verification key");
            keys.put(fingerprint(prior),prior.clone());
        }
        resultVerificationKeys=new java.util.concurrent.ConcurrentHashMap<>(keys);
    }
    private static java.util.List<byte[]> readRetained(String files) {
        if(files==null || files.isBlank()) return java.util.List.of();
        String[] paths=files.split(",",-1);
        if(paths.length>16) throw new IllegalArgumentException("too many retained result verification keys");
        var keys=new java.util.ArrayList<byte[]>();
        for(String path:paths) { if(path.isBlank()) throw new IllegalArgumentException("invalid retained result verification key configuration"); keys.add(readKey(path.trim())); }
        return keys;
    }
    private static byte[] readKey(String file) {
        if (file == null || file.isBlank()) return null;
        try {
            if (Files.size(Path.of(file)) > 4096) throw new IllegalArgumentException("execution signing key too large");
            return Files.readAllBytes(Path.of(file));
        } catch (java.io.IOException e) {
            throw new ManagedCompatibilityGate.Unavailable("execution signing key unavailable");
        }
    }
    public ExecutionGrant issue(InstanceRef instance, ExecutionFence fence, String reservationId, Instant expiresAt) {
        return issueAt(instance, fence, reservationId, expiresAt, clock.instant());
    }

    ExecutionGrant issueForAdmittedLease(InstanceRef instance, ExecutionFence fence, String reservationId, Instant databaseExpiry) {
        Instant now = clock.instant();
        Instant ceiling = now.plusSeconds(90);
        return issueAt(instance, fence, reservationId, databaseExpiry.isAfter(ceiling) ? ceiling : databaseExpiry, now);
    }

    private ExecutionGrant issueAt(InstanceRef instance, ExecutionFence fence, String reservationId, Instant expiresAt, Instant now) {
        requireKey();
        expiresAt = expiresAt.truncatedTo(java.time.temporal.ChronoUnit.MILLIS);
        com.aliyun.autowonder.runtimeinstance.ManagedProtocol.managed("instanceRef/v1", instance);
        com.aliyun.autowonder.runtimeinstance.ManagedProtocol.managed("executionFence/v1", fence);
        if (expiresAt.isAfter(now.plusSeconds(90))) throw new IllegalArgumentException("execution lease exceeds bound");
        if (!expiresAt.isAfter(now) || reservationId == null || reservationId.isBlank()
                || reservationId.length() > 128) throw new IllegalArgumentException("invalid execution grant");
        try {
            var claims = new Claims(SCOPE, instance, fence, reservationId, expiresAt.toString());
            String body = Base64.getUrlEncoder().withoutPadding().encodeToString(json.writeValueAsBytes(claims));
            String token = "awex1." + body + "." + signature(body);
            if (token.length() > MAX_PROOF_BYTES) throw new IllegalArgumentException("execution proof too large");
            return new ExecutionGrant(fence, expiresAt.toString(), token);
        } catch (java.io.IOException e) { throw new IllegalStateException("execution signing unavailable", e); }
    }
    public Verified verify(ExecutionGrant grant) { return verify(grant, false); }
    /** Signature parsing only; caller MUST reauthenticate Worker and lock the unchanged current owner. */
    public Verified verifyForRenewal(ExecutionGrant grant) { return verify(grant, true); }
    private Verified verify(ExecutionGrant grant, boolean renewal) {
        requireKey();
        try {
            if (grant == null || grant.credentialRef() == null || grant.credentialRef().length() > MAX_PROOF_BYTES)
                throw denied();
            String[] parts = grant.credentialRef().split("\\.", -1);
            if (parts.length != 3 || !parts[0].equals("awex1") || !MessageDigest.isEqual(
                    signature(parts[1]).getBytes(StandardCharsets.US_ASCII), parts[2].getBytes(StandardCharsets.US_ASCII)))
                throw denied();
            Claims claims = json.readValue(Base64.getUrlDecoder().decode(parts[1]), Claims.class);
            if (!SCOPE.equals(claims.scope()) || !Objects.equals(claims.fence(), grant.fence())
                    || !Instant.parse(claims.expiresAt()).equals(Instant.parse(grant.expiresAt()))
                    || (!renewal && !Instant.parse(claims.expiresAt()).isAfter(clock.instant()))) throw denied();
            return new Verified(claims.instanceRef(), grant, claims.reservationId());
        } catch (Exception invalid) { throw denied(); }
    }
    // Separate purpose and token prefix: these proofs are never accepted by verify(ExecutionGrant).
    private record NativeClaims(String schema,String purpose,NativeTransportProtocol.NativeLifetimeRef nativeLifetimeRef,
                                String issuedAt,String expiresAt) {}
    private static final ObjectMapper NATIVE_JSON=new ObjectMapper()
            .configure(com.fasterxml.jackson.databind.MapperFeature.SORT_PROPERTIES_ALPHABETICALLY,true)
            .enable(com.fasterxml.jackson.core.JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
            .enable(com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    public NativeTransportProtocol.NativeTransportPermit issueNativeTransport(NativeTransportProtocol.NativeLifetimeRef ref) {
        requireKey();
        Instant now=clock.instant().truncatedTo(java.time.temporal.ChronoUnit.MILLIS);
        try {
            var claims=new NativeClaims(NativeTransportProtocol.SCHEMA,NativeTransportProtocol.PURPOSE,Objects.requireNonNull(ref),now.toString(),now.plusSeconds(90).toString());
            String body=Base64.getUrlEncoder().withoutPadding().encodeToString(NATIVE_JSON.writeValueAsBytes(claims));
            String message="awnt1."+body;
            String seal=message+"."+mac(key,message);
            if(seal.length()>12288) throw NativeTransportProtocol.invalid();
            return new NativeTransportProtocol.NativeTransportPermit(claims.schema(),claims.purpose(),ref,seal,claims.issuedAt(),claims.expiresAt(),now.toString());
        } catch(java.io.IOException invalid) { throw new IllegalStateException("native transport encoding failed",invalid); }
    }
    /** Expiry is deliberately ignored for identity evidence; never call this to authorize forwarding.
     * The caller must reauthenticate the unchanged Worker/provider binding and the local registry
     * must re-adopt the exact still-owned process birth before publishing a fresh short permit. */
    public NativeTransportProtocol.NativeLifetimeRef verifyNativeTransportIdentity(NativeTransportProtocol.NativeLifetimeRef ref,String seal) {
        requireKey();
        try {
            if(ref==null || seal==null || seal.length()>12288) throw NativeTransportProtocol.invalid();
            String[] parts=seal.split("\\.",-1);
            if(parts.length!=3 || !"awnt1".equals(parts[0]) || !MessageDigest.isEqual(
                    mac(key,parts[0]+"."+parts[1]).getBytes(StandardCharsets.US_ASCII),parts[2].getBytes(StandardCharsets.US_ASCII))) throw NativeTransportProtocol.invalid();
            byte[] bytes=Base64.getUrlDecoder().decode(parts[1]);
            NativeClaims claims=NATIVE_JSON.readValue(bytes,NativeClaims.class);
            if(!NativeTransportProtocol.SCHEMA.equals(claims.schema()) || !NativeTransportProtocol.PURPOSE.equals(claims.purpose())
                    || !Objects.equals(ref,claims.nativeLifetimeRef()) || !java.util.Arrays.equals(bytes,NATIVE_JSON.writeValueAsBytes(claims))) throw NativeTransportProtocol.invalid();
            Instant issued=Instant.parse(claims.issuedAt()), expires=Instant.parse(claims.expiresAt());
            if(!issued.truncatedTo(java.time.temporal.ChronoUnit.MILLIS).toString().equals(claims.issuedAt())
                    || !expires.equals(issued.plusSeconds(90)) || !expires.toString().equals(claims.expiresAt())) throw NativeTransportProtocol.invalid();
            return ref;
        } catch(Exception invalid) { throw NativeTransportProtocol.invalid(); }
    }
    private record ResultClaims(String scope,ManagedResultOrigin origin) { }
    public String issueResultOrigin(ManagedResultOrigin origin) {
        requireKey();
        try {
            String kid=fingerprint(key);
            String body=Base64.getUrlEncoder().withoutPadding().encodeToString(json.writeValueAsBytes(new ResultClaims("result-origin/v1",origin)));
            String message="awro1."+kid+"."+body;
            String capsule=message+"."+mac(key,message);
            if(capsule.getBytes(StandardCharsets.UTF_8).length>MAX_RESULT_ORIGIN_BYTES) throw new IllegalArgumentException("result origin too large");
            return capsule;
        } catch(java.io.IOException invalid) { throw new IllegalStateException("result origin encoding failed",invalid); }
    }
    public ManagedResultOrigin verifyResultOrigin(String capsule) {
        try {
            if(capsule==null || capsule.length()>MAX_RESULT_ORIGIN_BYTES || capsule.getBytes(StandardCharsets.UTF_8).length>MAX_RESULT_ORIGIN_BYTES) throw denied();
            String[] parts=capsule.split("\\.",-1);
            if(parts.length!=4 || !"awro1".equals(parts[0]) || !parts[1].matches("[a-f0-9]{64}")) throw denied();
            byte[] verification=resultVerificationKeys.get(parts[1]);
            if(verification==null && keySource!=null) {
                if(key==null) requireKey();
                verification=resultVerificationKeys.get(parts[1]);
            }
            if(verification==null || !MessageDigest.isEqual(mac(verification,parts[0]+"."+parts[1]+"."+parts[2]).getBytes(StandardCharsets.US_ASCII),parts[3].getBytes(StandardCharsets.US_ASCII))) throw denied();
            var strict=new ObjectMapper().enable(com.fasterxml.jackson.core.JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
                    .enable(com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
            ResultClaims claims=strict.readValue(Base64.getUrlDecoder().decode(parts[2]),ResultClaims.class);
            if(!"result-origin/v1".equals(claims.scope()) || claims.origin()==null) throw denied();
            return claims.origin();
        } catch(Exception invalid) { throw new SecurityException("invalid result origin capsule"); }
    }
    private static String fingerprint(byte[] key) {
        try { return java.util.HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(key)); }
        catch(java.security.GeneralSecurityException impossible) { throw new IllegalStateException(impossible); }
    }
    private static String mac(byte[] key,String message) {
        try { Mac mac=Mac.getInstance("HmacSHA256"); mac.init(new SecretKeySpec(key,"HmacSHA256")); return Base64.getUrlEncoder().withoutPadding().encodeToString(mac.doFinal(message.getBytes(StandardCharsets.US_ASCII))); }
        catch(java.security.GeneralSecurityException impossible) { throw new IllegalStateException(impossible); }
    }
    Instant now() { return clock.instant(); }

    private void requireKey() {
        if (key != null) return;
        synchronized (this) {
            if (key == null) {
                if (keySource == null) throw new ManagedCompatibilityGate.Unavailable("execution signing key unavailable");
                byte[] loaded = keySource.load();
                if (loaded == null || loaded.length != 32)
                    throw new ManagedCompatibilityGate.Unavailable("execution signing key unavailable");
                byte[] current = loaded.clone();
                // Publish the verification entry before the volatile signing key.
                resultVerificationKeys.put(fingerprint(current), current);
                key = current;
            }
        }
    }
    private String signature(String body) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key, "HmacSHA256"));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(
                    mac.doFinal(("awex1." + body).getBytes(StandardCharsets.US_ASCII)));
        } catch (java.security.GeneralSecurityException e) { throw new IllegalStateException(e); }
    }
    private static SecurityException denied() { return new SecurityException("invalid execution proof"); }
}
