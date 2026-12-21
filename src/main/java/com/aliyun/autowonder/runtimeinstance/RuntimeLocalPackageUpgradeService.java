package com.aliyun.autowonder.runtimeinstance;

import com.aliyun.autowonder.common.error.BizException;
import com.aliyun.autowonder.common.error.ErrorCode;
import com.aliyun.autowonder.storage.ObjectStorage;
import com.aliyun.autowonder.storage.OssProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.Set;
import java.util.HexFormat;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.Semaphore;
import java.util.regex.Pattern;

/** Instance-scoped, operator-selected npm archives. Never changes the fleet recommendation. */
@Service
public class RuntimeLocalPackageUpgradeService {
    static final int MAX_PACKAGE_BYTES = 128 * 1024 * 1024;
    private static final Pattern LOCAL_VERSION = Pattern.compile(
            "(?:0|[1-9][0-9]*)\\.(?:0|[1-9][0-9]*)\\.(?:0|[1-9][0-9]*)-local\\.([1-9][0-9]*)\\.([1-9][0-9]*)\\.([a-f0-9]{64})");
    private final RuntimeManagementService management;
    private final RuntimeInstanceService instances;
    private final RuntimeInstanceOperationService operations;
    private final RuntimeInstanceOperationDao operationDao;
    private final NpmRuntimeReleaseReader reader;
    private final ObjectStorage storage;
    private final String bucket;
    private final ObjectMapper json = new ObjectMapper();
    private final Semaphore transfers = new Semaphore(1);

    public record Request(String requestId, String targetRelease, String packageSha256,
            long packageSize, String sourceFingerprint) {}
    public record Upload(String targetRelease, String sourceFingerprint, String uploadUrl, int maxBytes) {
        @Override public String toString() { return "RuntimeLocalUpload[REDACTED]"; }
    }
    // Package-private construction: only the verified full-archive path can enter the operation service.
    record Verified(long tenantId, long runtimeId, String sourceFingerprint,
            RuntimeReleaseController.SignedManifest manifest, Map<String, Object> evidence) {}

    public RuntimeLocalPackageUpgradeService(RuntimeManagementService management, RuntimeInstanceService instances,
            RuntimeInstanceOperationService operations, RuntimeInstanceOperationDao operationDao,
            NpmRuntimeReleaseReader reader, ObjectStorage storage, OssProperties properties) {
        this.management = management; this.instances = instances; this.operations = operations;
        this.operationDao = operationDao; this.reader = reader; this.storage = storage;
        this.bucket = properties.getArtifactBucket() == null ? "autowonder-artifact-daily" : properties.getArtifactBucket();
    }

    public Upload prepare(RuntimeInstanceService.AuthenticatedPrincipal actor, long id, Request request) {
        var row = management.require(actor, id);
        RuntimeInstanceService.validRequestId(request.requestId());
        var existing = operationDao.findByRequest(actor.tenantId(), id, operationRequestId(request.requestId()));
        if (existing != null) {
            String version = existing.getTargetRelease();
            if (request.targetRelease() != null && !version.equals(request.targetRelease())) throw changed();
            if (request.packageSha256() != null) {
                requirePackage(request);
                requireSameUpload(existing, new Request(request.requestId(), version, request.packageSha256(),
                        request.packageSize(), request.sourceFingerprint()));
            }
            return new Upload(version, fingerprint(row), null, MAX_PACKAGE_BYTES);
        }
        String version = nextVersion(row, actor.tenantId(), id, request.requestId());
        if (request.targetRelease() != null && !version.equals(request.targetRelease())) throw invalid();
        requireTarget(actor.tenantId(), id, request.requestId(), version);
        String url = null;
        if (request.packageSha256() != null) {
            requirePackage(request);
            url = storage.presignPut(bucket, uploadKey(actor.tenantId(), id, request), Duration.ofMinutes(15));
        }
        return new Upload(version, fingerprint(row), url, MAX_PACKAGE_BYTES);
    }

    public RuntimeInstanceOperationDO commit(RuntimeInstanceService.AuthenticatedPrincipal actor, long id, Request request) {
        var row = management.require(actor, id);
        requireTarget(actor.tenantId(), id, request.requestId(), request.targetRelease());
        requirePackage(request);
        String operationId = operationRequestId(request.requestId());
        var existing = operationDao.findByRequest(actor.tenantId(), id, operationId);
        if (existing != null) {
            requireSameUpload(existing, request);
            return existing;
        }
        if (!Objects.equals(request.sourceFingerprint(), fingerprint(row))) throw changed();
        if (!request.targetRelease().equals(nextVersion(row, actor.tenantId(), id, request.requestId()))) throw invalid();
        if (!transfers.tryAcquire()) throw invalid();
        try {
            byte[] bytes = storage.get(bucket + "/" + uploadKey(actor.tenantId(), id, request), MAX_PACKAGE_BYTES);
            if (bytes == null || bytes.length != request.packageSize()
                    || !request.packageSha256().equals(hash("SHA-256", bytes))) throw invalid();
            var initial = instances.manifest(row);
            try (var verified = reader.verifyLocalPackage(bytes, request.targetRelease(), initial.os(), initial.arch())) {
                var manifest = verified.manifest();
                String innerKey = "runtime-local-upgrades/" + actor.tenantId() + "/" + id + "/runtime/" + manifest.digest() + ".tar.gz";
                var saved = storage.putFile(bucket, innerKey, verified.artifact().path());
                if (!Objects.equals(saved.getOssRef(), bucket + "/" + innerKey)) throw invalid();
                Map<String, Object> evidence = Map.of("kind", "ADMIN_SELECTED_NPM_ARCHIVE_V1",
                        "packageSha256", request.packageSha256(), "packageSize", request.packageSize(),
                        "packageSha512", hash("SHA-512", bytes), "artifactOssRef", saved.getOssRef(),
                        "artifactSize", Files.size(verified.artifact().path()));
                var result = operations.requestLocalPackageUpgrade(actor, id, operationId,
                        new Verified(actor.tenantId(), id, request.sourceFingerprint(), manifest, evidence));
                requireSameUpload(result, request);
                return result;
            }
        } catch (BizException failure) {
            throw failure;
        } catch (Exception failure) {
            throw BizException.keyed(ErrorCode.PARAM_INVALID, "runtime.local_upgrade.invalid", new Object[0],
                    "local runtime package verification failed", failure);
        } finally { transfers.release(); }
    }

    /** Public binary download, same policy as the regular runtime artifact gateway. No credentials in archives. */
    byte[] artifact(String version, String os, String arch) {
        var match = LOCAL_VERSION.matcher(version);
        if (!match.matches()) throw new IllegalArgumentException("not a local runtime release");
        long tenant = Long.parseLong(match.group(1)), runtime = Long.parseLong(match.group(2));
        var op = operationDao.findByRequest(tenant, runtime, "local-package-" + match.group(3));
        if (op == null || !Objects.equals(op.getTenantId(), tenant) || !Objects.equals(op.getRuntimeInstanceId(), runtime)
                || !"UPGRADE".equals(op.getOperationType()) || !version.equals(op.getTargetRelease())
                || op.getFrozenInventory() == null) throw new IllegalArgumentException("local runtime release unavailable");
        if (!transfers.tryAcquire()) throw new ManagedCompatibilityGate.Unavailable("local artifact reader busy");
        try {
            var frozen = json.readTree(op.getFrozenInventory());
            var m = json.treeToValue(frozen.get("manifest"), RuntimeReleaseController.SignedManifest.class);
            var proof = frozen.path("localPackage");
            if (!"ADMIN_SELECTED_NPM_ARCHIVE_V1".equals(proof.path("kind").asText())
                    || !os.equals(m.os()) || !arch.equals(m.arch()) || !version.equals(m.releaseKey())
                    || !op.getTargetDigest().equals(m.digest())) throw new IllegalArgumentException("local artifact target mismatch");
            String ref = bucket + "/runtime-local-upgrades/" + tenant + "/" + runtime + "/runtime/" + m.digest() + ".tar.gz";
            if (!ref.equals(proof.path("artifactOssRef").asText())) throw new IllegalArgumentException("local artifact scope mismatch");
            byte[] bytes = storage.get(ref, MAX_PACKAGE_BYTES);
            if (bytes == null || bytes.length != proof.path("artifactSize").asLong()
                    || !m.digest().equals(hash("SHA-256", bytes))) throw new IllegalArgumentException("local artifact integrity mismatch");
            return bytes;
        } catch (java.io.IOException failure) { throw new IllegalArgumentException("local artifact unavailable", failure); }
        finally { transfers.release(); }
    }

    static boolean isLocalVersion(String version) { return version != null && LOCAL_VERSION.matcher(version).matches(); }
    static String fingerprint(RuntimeInstanceDO row) {
        return sha(row.getInstallationId() + "|" + row.getManagerEpoch() + "|" + row.getDesiredRevision()
                + "|" + row.getCommitRevision() + "|" + row.getObservedRelease());
    }
    private String nextVersion(RuntimeInstanceDO row, long tenant, long runtime, String request) {
        String observed = Objects.toString(row.getObservedRelease(), "");
        // Degraded older Managers report the proven active digest while a failed
        // upgrade replaces their success journal. Resolve that digest through
        // retained, scoped release evidence; a desired label alone is not proof.
        if (observed.matches("[a-f0-9]{64}")) {
            String desired = Objects.toString(row.getDesiredRelease(), "");
            var local = LOCAL_VERSION.matcher(desired);
            if (local.matches() && local.group(1).equals(Long.toString(tenant)) && local.group(2).equals(Long.toString(runtime))) {
                var source = operationDao.findByRequest(tenant, runtime, "local-package-" + local.group(3));
                if (source != null && Objects.equals(source.getTenantId(), tenant) && Objects.equals(source.getRuntimeInstanceId(), runtime)
                        && "UPGRADE".equals(source.getOperationType()) && desired.equals(source.getTargetRelease())
                        && observed.equals(source.getTargetDigest()) && Set.of("COMMITTED", "SUCCEEDED").contains(source.getPhase())) observed = desired;
            } else {
                var source = instances.manifest(row);
                if (source != null && observed.equals(source.digest())) observed = source.releaseKey();
            }
        }
        String base = observed.replaceFirst("^v", "").split("-", 2)[0];
        if (!base.matches("(?:0|[1-9][0-9]*)\\.(?:0|[1-9][0-9]*)\\.(?:0|[1-9][0-9]*)")) throw invalid();
        var parts = base.split("\\.");
        return parts[0] + "." + parts[1] + "." + new java.math.BigInteger(parts[2]).add(java.math.BigInteger.ONE)
                + "-local." + tenant + "." + runtime + "." + sha(request);
    }
    private void requireSameUpload(RuntimeInstanceOperationDO op, Request request) {
        try {
            var p = json.readTree(op.getFrozenInventory()).path("localPackage");
            if (!request.targetRelease().equals(op.getTargetRelease())
                    || !request.packageSha256().equals(p.path("packageSha256").asText())
                    || request.packageSize() != p.path("packageSize").asLong()) throw changed();
        } catch (java.io.IOException | NullPointerException invalid) { throw changed(); }
    }
    private static void requirePackage(Request request) {
        if (request.packageSha256() == null || !request.packageSha256().matches("[a-f0-9]{64}")
                || request.packageSize() < 1 || request.packageSize() > MAX_PACKAGE_BYTES) throw invalid();
    }
    private static void requireTarget(long tenant, long runtime, String request, String version) {
        RuntimeInstanceService.validRequestId(request);
        var m = LOCAL_VERSION.matcher(Objects.toString(version, ""));
        if (!m.matches() || version.length() > 128 || !m.group(1).equals(Long.toString(tenant))
                || !m.group(2).equals(Long.toString(runtime)) || !m.group(3).equals(sha(request))) throw invalid();
    }
    private static String uploadKey(long tenant, long runtime, Request request) {
        return "runtime-local-upgrades/" + tenant + "/" + runtime + "/uploads/" + sha(request.requestId()) + "/" + request.packageSha256() + ".tgz";
    }
    static String operationRequestId(String request) { return "local-package-" + sha(request); }
    private static String sha(String value) { return hash("SHA-256", value.getBytes(StandardCharsets.UTF_8)); }
    private static String hash(String algorithm, byte[] bytes) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance(algorithm).digest(bytes)); }
        catch (java.security.NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }
    private static BizException invalid() { return BizException.keyed(ErrorCode.PARAM_INVALID,
            "runtime.local_upgrade.invalid", new Object[0], "invalid instance-scoped local runtime package"); }
    static BizException changed() { return BizException.keyed(ErrorCode.CONFLICT,
            "runtime.client_maintenance.target_changed", new Object[0], "runtime local upgrade source or target changed"); }
}
