package com.aliyun.autowonder.runtimeinstance;

import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import java.util.List;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.*;
import static com.aliyun.autowonder.runtimeinstance.ManagedProtocol.*;

class NativeProviderReadinessTest {
    RuntimeReadinessVerifier.Readiness nativeProof(FreshReadinessTest f, boolean windows) throws Exception {
        f.committed.setFrozenInventory(f.json.writeValueAsString(Map.of("manifest", Map.of("os", windows ? "windows" : "linux"))));
        String endpoint = windows ? "\\\\.\\pipe\\autowonder-" + "a".repeat(64) : "/owned/provider/control.sock";
        var owner = f.json.valueToTree(Map.of("protocol", 2, "installationId", "install", "endpoint", endpoint,
                "nativeTransportProtocol", "qoder-native-credits-v1", "processGeneration", "native-owner-1",
                "owner", f.proof.proxy().path("owner")));
        var applied = f.proof.workers().getFirst(); var old = applied.snapshot();
        var worker = new WorkerSnapshot(old.executorId(), old.generation(), old.unitId(), old.processBirthId(),
                windows ? "C:\\owned\\worker20" : old.canonicalDataRoot(), old.storageRevision(), old.state(),
                old.executions(), old.pins(), old.proxyScope());
        return new RuntimeReadinessVerifier.Readiness(f.proof.instanceRef(), f.proof.controlFence(), f.proof.bootRecord(),
                List.of(new RuntimeReadinessVerifier.AppliedWorker(worker, applied.configVersion(), applied.configRef(), applied.configSha256())),
                f.proof.resources(), owner);
    }

    @Test void pureGoLocalOwnerNeedsNoCertificateOrForwardingEndpoint() throws Exception {
        for (boolean windows : new boolean[]{false, true}) {
            var f = new FreshReadinessTest(); f.setup();
            var proof = nativeProof(f, windows);
            assertFalse(proof.proxy().has("caPath"));
            assertEquals("OPEN", f.report(proof).admissionState());
        }
    }

    @Test void rejectsNetworkEndpointsAndForeignOrIncompleteOwner() throws Exception {
        for (String field : List.of("endpoint", "installationId", "nativeTransportProtocol", "processGeneration", "owner")) {
            var f = new FreshReadinessTest(); f.setup();
            var proof = nativeProof(f, false); var descriptor = (ObjectNode)proof.proxy();
            if (field.equals("endpoint")) descriptor.put(field, "http://127.0.0.1:1234");
            else if (field.equals("installationId")) descriptor.put(field, "foreign");
            else descriptor.remove(field);
            assertEquals("CLOSED", f.report(proof).admissionState(), field);
        }
    }

    @Test void nativeDescriptorCannotClaimMitmFieldsOrUnsafeLocalPath() throws Exception {
        for (String field : List.of("caPath", "caFingerprint", "caGeneration", "httpForward", "nativeDenialProtocol")) {
            var f = new FreshReadinessTest(); f.setup(); var proof = nativeProof(f, false);
            ((ObjectNode)proof.proxy()).put(field, "unexpected");
            assertEquals("CLOSED", f.report(proof).admissionState(), field);
        }
        for (String path : List.of("relative/control.sock", "/owned/../foreign.sock", "/owned/..")) {
            var f = new FreshReadinessTest(); f.setup(); var proof = nativeProof(f, false);
            ((ObjectNode)proof.proxy()).put("endpoint", path);
            assertEquals("CLOSED", f.report(proof).admissionState(), path);
        }
    }
}
