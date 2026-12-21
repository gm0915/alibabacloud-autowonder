package com.aliyun.autowonder.runtimeinstance;

import com.aliyun.autowonder.common.error.BizException;
import com.aliyun.autowonder.storage.ObjectStorage;
import com.aliyun.autowonder.storage.OssProperties;
import com.aliyun.autowonder.storage.StoredObject;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import java.util.zip.GZIPOutputStream;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class RuntimeLocalPackageUpgradeServiceTest {
    final ObjectMapper json = new ObjectMapper();
    final RuntimeInstanceService.AuthenticatedPrincipal actor = new RuntimeInstanceService.AuthenticatedPrincipal(100L, 100L);
    RuntimeManagementService management;
    RuntimeInstanceService instances;
    RuntimeInstanceOperationService operations;
    RuntimeInstanceOperationDao dao;
    ObjectStorage storage;
    RuntimeLocalPackageUpgradeService service;
    RuntimeInstanceDO row;
    final AtomicReference<RuntimeInstanceOperationDO> saved = new AtomicReference<>();
    final byte[] runtime = "verified inner runtime".getBytes(java.nio.charset.StandardCharsets.UTF_8);
    String version, source;
    byte[] archive;
    RuntimeLocalPackageUpgradeService.Request request;

    @BeforeEach void setup() throws Exception {
        management = mock(RuntimeManagementService.class); instances = mock(RuntimeInstanceService.class);
        operations = mock(RuntimeInstanceOperationService.class); dao = mock(RuntimeInstanceOperationDao.class);
        storage = mock(ObjectStorage.class);
        var props = new OssProperties(); props.setArtifactBucket("private-bucket");
        var reader = new NpmRuntimeReleaseReader("", "", "", uri -> { throw new AssertionError("local upload consulted registry"); });
        service = new RuntimeLocalPackageUpgradeService(management, instances, operations, dao, reader, storage, props);
        row = new RuntimeInstanceDO(); row.setId(91L); row.setTenantId(100L); row.setInstallationId("retained-installation");
        row.setObservedRelease("0.4.3"); row.setManagerEpoch(4L); row.setDesiredRevision(12L); row.setCommitRevision(3L);
        when(management.require(actor, 91L)).thenReturn(row);
        when(instances.manifest(row)).thenReturn(new RuntimeReleaseController.SignedManifest(1, "0.4.3", "linux", "arm64",
                "/api/runtime-artifacts/linux/arm64/0.4.3", "a".repeat(64), "runtime", 1, "local-install-v1", List.of(), "signature"));
        var plan = service.prepare(actor, 91L, new RuntimeLocalPackageUpgradeService.Request("fix-1", null, null, 0, null));
        version = plan.targetRelease(); source = plan.sourceFingerprint();
        archive = archive(version, hash(runtime));
        request = new RuntimeLocalPackageUpgradeService.Request("fix-1", version, hash(archive), archive.length, source);
        when(storage.presignPut(anyString(), anyString(), any())).thenReturn("https://upload.example/secret-put-ticket");
        when(storage.get(contains("/uploads/"), eq(RuntimeLocalPackageUpgradeService.MAX_PACKAGE_BYTES))).thenReturn(archive);
        when(storage.get(contains("/runtime/"), eq(RuntimeLocalPackageUpgradeService.MAX_PACKAGE_BYTES))).thenReturn(runtime);
        when(storage.putFile(eq("private-bucket"), anyString(), any())).thenAnswer(call ->
                new StoredObject("private-bucket/" + call.getArgument(1), "md5", Files.size(call.getArgument(2))));
        when(dao.findByRequest(eq(100L), eq(91L), anyString())).thenAnswer(call -> saved.get());
        when(operations.requestLocalPackageUpgrade(eq(actor), eq(91L), anyString(), any())).thenAnswer(call -> {
            RuntimeLocalPackageUpgradeService.Verified verified = call.getArgument(3);
            var op = new RuntimeInstanceOperationDO(); op.setId(55L); op.setTenantId(100L); op.setRuntimeInstanceId(91L);
            op.setRequestId(call.getArgument(2)); op.setOperationType("UPGRADE"); op.setPhase("REQUESTED");
            op.setTargetRelease(verified.manifest().releaseKey()); op.setTargetDigest(verified.manifest().digest());
            op.setFrozenInventory(json.writeValueAsString(Map.of("manifest", verified.manifest(), "localPackage", verified.evidence())));
            saved.set(op); return op;
        });
    }

    @Test void uploadAndCommitAreInstanceScopedAndKeepOriginalInstallation() {
        var plan = service.prepare(actor, 91L, request);
        assertEquals(version, plan.targetRelease()); assertEquals(source, plan.sourceFingerprint());
        assertTrue(plan.uploadUrl().contains("secret-put-ticket")); assertFalse(plan.toString().contains("secret-put-ticket"));
        var op = service.commit(actor, 91L, request);
        assertEquals(hash(runtime), op.getTargetDigest());
        assertSame(op, service.commit(actor, 91L, request));
        assertEquals("retained-installation", row.getInstallationId());
        verify(storage, times(1)).putFile(eq("private-bucket"), contains("/91/runtime/"), any());
        verify(operations, times(1)).requestLocalPackageUpgrade(eq(actor), eq(91L), anyString(), any());
        assertArrayEquals(runtime, service.artifact(version, "linux", "arm64"));
        assertThrows(IllegalArgumentException.class, () -> service.artifact(version, "darwin", "arm64"));
        assertThrows(IllegalArgumentException.class, () -> service.artifact(version.replace(".91.", ".92."), "linux", "arm64"));
    }

    @Test void changedSourceAndDifferentUploadCannotSilentlyReuseAnOperation() {
        row.setManagerEpoch(5L);
        assertThrows(BizException.class, () -> service.commit(actor, 91L, request));
        verifyNoInteractions(operations);
        row.setManagerEpoch(4L); service.commit(actor, 91L, request);
        assertThrows(BizException.class, () -> service.commit(actor, 91L,
                new RuntimeLocalPackageUpgradeService.Request("fix-1", version, "f".repeat(64), archive.length, source)));
        verify(operations, times(1)).requestLocalPackageUpgrade(eq(actor), eq(91L), anyString(), any());
    }

    @Test void wrongOuterHashAndBakedInnerDigestRejectBeforeUpgrade() throws Exception {
        assertThrows(BizException.class, () -> service.commit(actor, 91L,
                new RuntimeLocalPackageUpgradeService.Request("fix-1", version, "f".repeat(64), archive.length, source)));
        byte[] altered = archive(version, "e".repeat(64));
        when(storage.get(contains("/uploads/"), anyInt())).thenReturn(altered);
        assertThrows(BizException.class, () -> service.commit(actor, 91L,
                new RuntimeLocalPackageUpgradeService.Request("fix-1", version, hash(altered), altered.length, source)));
        verifyNoInteractions(operations);
        verify(storage, never()).putFile(anyString(), anyString(), any());
    }

    @Test void sizeTargetAndDownloadIntegrityAreChecked() {
        for (var invalid : List.of(
                new RuntimeLocalPackageUpgradeService.Request("fix-1", "0.4.3", hash(archive), archive.length, source),
                new RuntimeLocalPackageUpgradeService.Request("fix-1", version, hash(archive), 0, source),
                new RuntimeLocalPackageUpgradeService.Request("fix-1", version, hash(archive), 1L + RuntimeLocalPackageUpgradeService.MAX_PACKAGE_BYTES, source),
                new RuntimeLocalPackageUpgradeService.Request("fix-1", version.replace(".91.", ".92."), hash(archive), archive.length, source))) {
            assertThrows(BizException.class, () -> service.prepare(actor, 91L, invalid));
        }
        service.commit(actor, 91L, request);
        when(storage.get(contains("/runtime/"), anyInt())).thenReturn("tampered".getBytes());
        assertThrows(IllegalArgumentException.class, () -> service.artifact(version, "linux", "arm64"));
    }

    @Test void degradedDigestCanRetryUsingOnlyTheExactCommittedScopedSource() {
        row.setDesiredRelease(version);row.setObservedRelease("a".repeat(64));
        var source=new RuntimeInstanceOperationDO();source.setTenantId(100L);source.setRuntimeInstanceId(91L);
        source.setOperationType("UPGRADE");source.setTargetRelease(version);source.setTargetDigest("a".repeat(64));source.setPhase("COMMITTED");
        when(dao.findByRequest(100L,91L,RuntimeLocalPackageUpgradeService.operationRequestId("fix-1"))).thenReturn(source);
        var retry=new RuntimeLocalPackageUpgradeService.Request("fix-2",null,null,0,null);
        assertTrue(service.prepare(actor,91L,retry).targetRelease().startsWith("0.4.5-local.100.91."));
        source.setPhase("FAILED");assertThrows(BizException.class,()->service.prepare(actor,91L,retry));
        source.setPhase("COMMITTED");source.setTargetDigest("b".repeat(64));assertThrows(BizException.class,()->service.prepare(actor,91L,retry));
        source.setTargetDigest("a".repeat(64));source.setRuntimeInstanceId(92L);assertThrows(BizException.class,()->service.prepare(actor,91L,retry));
    }

    byte[] archive(String target, String digest) throws Exception {
        var manifest = new RuntimeReleaseController.UnsignedManifest(1, target, "linux", "arm64",
                "/api/runtime-artifacts/linux/arm64/" + target, digest, "runtime", 1, "npm-integrity-v1",
                List.of(new RuntimeReleaseController.ComponentDigest("runtime", hash(runtime))));
        byte[] metadata = json.writeValueAsBytes(Map.of("name", "@alicloud/autowonder-managed-linux-arm64",
                "version", target, "autowonderManifest", manifest));
        var bytes = new ByteArrayOutputStream();
        try (var gzip = new GZIPOutputStream(bytes); var tar = new TarArchiveOutputStream(gzip)) {
            for (var file : Map.of("package/package.json", metadata, "package/runtime.tar.gz", runtime).entrySet()) {
                var e = new TarArchiveEntry(file.getKey()); e.setSize(file.getValue().length);
                tar.putArchiveEntry(e); tar.write(file.getValue()); tar.closeArchiveEntry();
            }
        }
        return bytes.toByteArray();
    }
    static String hash(byte[] bytes) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)); }
        catch (Exception impossible) { throw new AssertionError(impossible); }
    }
}
