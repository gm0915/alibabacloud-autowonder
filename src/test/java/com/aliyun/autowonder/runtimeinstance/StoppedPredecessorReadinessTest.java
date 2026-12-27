package com.aliyun.autowonder.runtimeinstance;

import com.aliyun.autowonder.executor.ExecutorDispatchSnapshot;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static com.aliyun.autowonder.runtimeinstance.ManagedProtocol.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class StoppedPredecessorReadinessTest {
    private final FreshReadinessTest fixture = new FreshReadinessTest();
    private final Map<String,Object> original = new HashMap<>();
    private ObjectNode authority;
    private static final String QUERY = "SELECT id,attempt,execution_epoch,owner_worker_generation,status,execution_authority";

    @BeforeEach void setUp() throws Exception {
        fixture.setup();
        fixture.json.setSerializationInclusion(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL);
        fixture.binding.setWorkerGeneration(2L);
        var fact = fixture.proof.workers().getFirst();
        var old = fact.snapshot();
        var successor = new WorkerSnapshot(old.executorId(), Decimal.of(2), old.unitId(), "second-birth", old.canonicalDataRoot(),
                old.storageRevision(), "BUSY", List.of(), List.of(), old.proxyScope());
        fixture.proof = new RuntimeReadinessVerifier.Readiness(fixture.proof.instanceRef(), fixture.proof.controlFence(),
                fixture.proof.bootRecord(), List.of(new RuntimeReadinessVerifier.AppliedWorker(successor,
                fact.configVersion(), fact.configRef(), fact.configSha256())), fixture.proof.resources(), fixture.proof.proxy());
        inventory(Set.of(), Set.of(50L));
        var fence = new ExecutionFence(Decimal.of(20), Decimal.of(1), Decimal.of(1), Decimal.of(50), null, Decimal.of(1));
        var unit = Map.of("unitId","old","bootId","boot","invocationId","invocation","cgroup","/old",
                "processBirthId","birth","childBirthIds",List.of("child"));
        var scope = Map.of("reservationId","reservation","executionRoot","/task","operationRef","op");
        authority = fixture.json.createObjectNode();
        authority.put("reservationId","reservation");
        authority.set("preparation",fixture.json.valueToTree(Map.of("instanceRef",fixture.proof.instanceRef(),
                "state","CONSUMED","fence",fence)));
        authority.set("ownerUnit",fixture.json.valueToTree(unit));
        authority.set("ownerScope",fixture.json.valueToTree(scope));
        var stop = authority.putObject("stopReceipt");
        stop.put("receiptId","stop").put("state","CONFIRMED_STOPPED").put("observedAt","2026-01-01T00:00:00Z")
                .put("registrationsClosed",true).put("streamsDrained",true).put("operationsStopped",true)
                .put("registrationViewDigest","a".repeat(64));
        stop.putArray("stoppedChildBirthIds").add("child");
        stop.set("fence",fixture.json.valueToTree(fence)); stop.set("unit",fixture.json.valueToTree(unit)); stop.set("scope",fixture.json.valueToTree(scope));
        original.putAll(Map.of("id",50L,"attempt",1L,"execution_epoch",1L,"owner_worker_generation",1L,"status","RUNNING"));
        when(fixture.jdbc.queryForList(startsWith(QUERY),eq(7L),eq(20L),eq(50L))).thenAnswer(call->{
            original.put("execution_authority",authority.toString());
            return List.of(original);
        });
    }

    private void inventory(Set<Long> running, Set<Long> owned) {
        when(fixture.registry.currentDispatchSnapshot(20)).thenReturn(Optional.of(new ExecutorDispatchSnapshot("ws",5,
                true,true,running,owned,Set.of(),Set.of(),null,System.currentTimeMillis(),null,2L)));
    }

    @ParameterizedTest @ValueSource(strings={"CONSUMED","REQUESTED","PREPARED"})
    void exactStoppedOriginAllowsLocalObservationDuringRecovery(String state) {
        ((ObjectNode)authority.path("preparation")).put("state",state);
        if (!state.equals("CONSUMED")) {
            ((ObjectNode)authority.at("/preparation/fence")).put("workerGeneration","2").put("executionEpoch","2");
        }
        assertEquals("OPEN",fixture.report(fixture.proof).admissionState());
    }

    @ParameterizedTest @ValueSource(strings={"foreign-instance","foreign-workspace","foreign-executor","future-generation",
            "same-generation","wrong-attempt","wrong-epoch","terminal","missing-stop","open-registration","wrong-scope",
            "wrong-owner-unit","wrong-preparation-subject","unknown-id","running-without-reservation"})
    void otherOwnershipStillRequiresOriginalReadinessEvidence(String difference) {
        var stop=(ObjectNode)authority.path("stopReceipt");
        switch (difference) {
            case "foreign-instance" -> ((ObjectNode)authority.at("/preparation/instanceRef")).put("runtimeInstanceId","11");
            case "foreign-workspace" -> ((ObjectNode)authority.at("/preparation/instanceRef")).put("workspaceId","8");
            case "foreign-executor" -> ((ObjectNode)stop.path("fence")).put("executorId","21");
            case "future-generation" -> original.put("owner_worker_generation",3L);
            case "same-generation" -> original.put("owner_worker_generation",2L);
            case "wrong-attempt" -> original.put("attempt",2L);
            case "wrong-epoch" -> original.put("execution_epoch",2L);
            case "terminal" -> original.put("status","CANCELED");
            case "missing-stop" -> authority.remove("stopReceipt");
            case "open-registration" -> stop.put("registrationsClosed",false);
            case "wrong-scope" -> ((ObjectNode)stop.path("scope")).put("executionRoot","/foreign");
            case "wrong-owner-unit" -> ((ObjectNode)stop.path("unit")).put("unitId","different");
            case "wrong-preparation-subject" -> ((ObjectNode)authority.at("/preparation/fence")).put("dispatchId","51");
            case "unknown-id" -> inventory(Set.of(),Set.of(51L));
            case "running-without-reservation" -> inventory(Set.of(50L),Set.of(50L));
        }
        assertEquals("CLOSED",fixture.report(fixture.proof).admissionState());
        assertNull(fixture.binding.getObservedConfigVersion());
    }

    @Test void emptyInventoryDoesNotInventAPredecessor() {
        inventory(Set.of(),Set.of());
        assertEquals("OPEN",fixture.report(fixture.proof).admissionState());
        verify(fixture.jdbc,never()).queryForList(startsWith(QUERY),any(Object[].class));
    }
}
