package com.aliyun.autowonder.runtimeinstance;

import static org.junit.jupiter.api.Assertions.*;
import com.aliyun.autowonder.dispatch.ExecutionOwnershipService.WorkerUnit;
import org.junit.jupiter.api.Test;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;

class ManagedWorkerObservationTest {
    @Test void customWorkspaceUsesTheObservedHostPathSyntax() {
        assertTrue(ManagedWorkerObservation.validWorkspaceTarget("/srv/default","/data/new workspace"));
        assertFalse(ManagedWorkerObservation.validWorkspaceTarget("/srv/default","../relative"));
        assertFalse(ManagedWorkerObservation.validWorkspaceTarget("/srv/default","/"));
        assertFalse(ManagedWorkerObservation.validWorkspaceTarget("/srv/default","/data/../elsewhere"));
        assertTrue(ManagedWorkerObservation.validWorkspaceTarget("C:\\runtime","D:\\new workspace"));
        assertFalse(ManagedWorkerObservation.validWorkspaceTarget("C:\\runtime","/unix/workspace"));
    }

    @Test void windowsClosureRequiresExactScmUnitAndNativeBirths() {
        String name="autowonder-install-worker-20-1.service";
        String host="01dd7c0866ecea4e", worker="01dd7c0866f16942", boot="a".repeat(32);
        assertTrue(RuntimeWorkerLifecycleService.sourceContainment("windows",
                new WorkerUnit(name,host,boot,worker,"/windows/"+name,List.of())));
        assertFalse(RuntimeWorkerLifecycleService.sourceContainment("windows",
                new WorkerUnit(name,host,boot,worker,"/windows/"+name+"/native-child",List.of())));
        assertFalse(RuntimeWorkerLifecycleService.sourceContainment("windows",
                new WorkerUnit(name,host,boot,worker,"/windows/autowonder-foreign-worker-20-1.service",List.of())));
        assertFalse(RuntimeWorkerLifecycleService.sourceContainment("windows",
                new WorkerUnit(name,host,"unknown",worker,"/windows/"+name,List.of())));
    }
    @Test void acceptedRootSurvivesControlEpochOnlyWhileOriginalSourceIdentityStaysExact() throws Exception {
        var f=new FreshReadinessTest();f.setup();ManagedWorkerObservation.roots(f.row,f.proof.workers());
        assertEquals("/owned/worker20",ManagedWorkerObservation.root(f.row,f.binding));
        f.row.setLifecycleState("STOPPED");f.row.setManagerEpoch(2L);
        assertTrue(ManagedWorkerObservation.started(f.row,f.binding));
        assertEquals("/owned/worker20",ManagedWorkerObservation.root(f.row,f.binding));
        String original=f.row.getCapabilities();var json=new ObjectMapper();
        for(String field:java.util.List.of("unitId","processBirthId","storageRevision","canonicalDataRoot")) {
            var broken=json.readTree(original);((com.fasterxml.jackson.databind.node.ObjectNode)broken.path("autowonder.managed.v1").path("observedWorkerRoots").path("bindings").path("20")).remove(field);
            f.row.setCapabilities(broken.toString());assertNull(ManagedWorkerObservation.root(f.row,f.binding),field);assertFalse(ManagedWorkerObservation.started(f.row,f.binding),field);
        }
        f.row.setCapabilities(original);f.row.setCommitRevision(3L);assertNull(ManagedWorkerObservation.root(f.row,f.binding));f.row.setCommitRevision(2L);
        f.binding.setWorkerGeneration(2L);assertNull(ManagedWorkerObservation.root(f.row,f.binding));f.binding.setWorkerGeneration(1L);
        f.binding.setTenantId(8L);assertNull(ManagedWorkerObservation.root(f.row,f.binding));f.binding.setTenantId(7L);
        f.binding.setRuntimeInstanceId(11L);assertNull(ManagedWorkerObservation.root(f.row,f.binding));f.binding.setRuntimeInstanceId(10L);
        f.row.setTenantId(8L);assertNull(ManagedWorkerObservation.root(f.row,f.binding));
    }
}
