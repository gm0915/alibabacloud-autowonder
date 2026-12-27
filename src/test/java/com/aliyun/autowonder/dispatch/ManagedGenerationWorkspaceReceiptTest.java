package com.aliyun.autowonder.dispatch;

import com.aliyun.autowonder.runtimeinstance.ManagedProtocol.BootRecord;
import com.aliyun.autowonder.runtimeinstance.ManagedProtocol.Decimal;
import com.aliyun.autowonder.runtimeinstance.ManagedProtocol.WorkerSnapshot;
import com.aliyun.autowonder.runtimeinstance.RuntimeInstanceOperationDO;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class ManagedGenerationWorkspaceReceiptTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String OLD = "/workspace/default";
    private static final String NEW = "/workspace/custom path";

    private RuntimeInstanceOperationDO committed(String candidateRoot) throws Exception {
        var source = new WorkerSnapshot(Decimal.of(20), Decimal.of(1), "worker-20-1.service", "birth-one",
                OLD, Decimal.of(1), "STOPPED", List.of(), List.of(), "installation-A");
        var candidate = new WorkerSnapshot(Decimal.of(20), Decimal.of(2), "worker-20-2.service", "birth-two",
                candidateRoot, Decimal.of(1), "IDLE", List.of(), List.of(), "installation-A");
        var closed = List.of(Map.of("source",source,"unitInactive",true,"nativeProducersClosed",true,"usageTransferred",true));
        var boot = new BootRecord(Decimal.of(1),"sha256:"+"d".repeat(64),"sha256:"+"d".repeat(64),null,"CLOSED");
        var op = new RuntimeInstanceOperationDO();
        op.setPhase("COMMITTED");
        op.setOperationType("RESTART");
        op.setFrozenInventory(JSON.writeValueAsString(Map.of(
                "workerTransition",Map.of("targetExecutorId","20","expectedGeneration","1","expectedConfigVersion","3"),
                "deployments",List.of(Map.of("executorId","20","workerGeneration","1","configVersion","3",
                        "launchConfig",JSON.writeValueAsString(Map.of("workspaceRoot",NEW)))))));
        op.setReceipt(JSON.writeValueAsString(Map.of("workerPreparation",closed,"retainedResults",List.of(),
                "retainedOrigins",List.of(),"sourceBootRecord",boot,"ack",Map.of("workerGeneration","2"),
                "completion",Map.of("workers",List.of(candidate),"closedWorkers",closed,"actualBootRecord",boot))));
        return op;
    }

    @Test void confirmedRestartKeepsAuthorizedNewRoot() throws Exception {
        var op = committed(NEW);
        assertNotNull(ManagedGenerationReceiptVerifier.transition(op,20));
        assertNull(ManagedGenerationReceiptVerifier.transition(op,21));
        op.setPhase("DRAINING");
        assertNull(ManagedGenerationReceiptVerifier.transition(op,20));
        op.setPhase("COMMITTED");
        op.setOperationType("RECOVER");
        assertNull(ManagedGenerationReceiptVerifier.transition(op,20));
        assertNull(ManagedGenerationReceiptVerifier.transition(committed(OLD),20));
        assertNull(ManagedGenerationReceiptVerifier.transition(committed("/workspace/unrequested"),20));
    }

    @Test void differentFrozenOwnerRevisionOrSourceCannotAuthorizeChange() throws Exception {
        for (String field : List.of("executorId","workerGeneration","configVersion")) {
            var op = committed(NEW);
            var frozen = JSON.readTree(op.getFrozenInventory());
            ((ObjectNode)frozen.at("/deployments/0")).put(field,"99");
            op.setFrozenInventory(frozen.toString());
            assertNull(ManagedGenerationReceiptVerifier.transition(op,20),field);
        }
        for (String root : List.of("/workspace/forged",NEW)) {
            var op = committed(NEW);
            var receipt = JSON.readTree(op.getReceipt());
            ((ObjectNode)receipt.at("/workerPreparation/0/source")).put("canonicalDataRoot",root);
            op.setReceipt(receipt.toString());
            assertNull(ManagedGenerationReceiptVerifier.transition(op,20));
        }
    }

    @Test void historicReceiptWithoutFrozenDeploymentOnlyKeepsExistingRoot() throws Exception {
        for (String root : List.of(OLD,NEW)) {
            var op = committed(root);
            var frozen = (ObjectNode)JSON.readTree(op.getFrozenInventory());
            frozen.remove("deployments");
            op.setFrozenInventory(frozen.toString());
            assertEquals(root.equals(OLD),ManagedGenerationReceiptVerifier.transition(op,20)!=null);
        }
    }
}
