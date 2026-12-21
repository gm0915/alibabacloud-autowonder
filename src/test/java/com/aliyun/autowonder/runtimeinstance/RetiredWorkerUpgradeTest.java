package com.aliyun.autowonder.runtimeinstance;

import static com.aliyun.autowonder.runtimeinstance.ManagedProtocol.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.util.ReflectionTestUtils;

class RetiredWorkerUpgradeTest {
    @Test void deletedBindingCanCloseAndCommitWithoutRecreatingAWorker() throws Exception {
        var f=new Fixture();String frozen=f.op.getFrozenInventory();
        f.service.prepareWorkers(f.auth,"upgrade",1,f.closed);
        f.service.prepareWorkers(f.auth,"upgrade",1,f.closed);
        assertEquals(1L,f.jdbc.queryForObject("SELECT worker_generation FROM executor WHERE id=20",Long.class));
        assertEquals(frozen,f.op.getFrozenInventory());
        f.op.setPhase("VERIFYING");
        assertEquals("COMMITTED",f.service.confirmProof(f.auth,f.proof(List.of())).phase());
        assertEquals(1,f.jdbc.queryForObject("SELECT is_deleted FROM executor WHERE id=20",Integer.class));
        assertEquals(1L,f.jdbc.queryForObject("SELECT worker_generation FROM executor WHERE id=20",Long.class));
        verify(f.jdbc,never()).update(contains("worker_generation=worker_generation+1"),any(Object[].class));
    }

    @ParameterizedTest
    @CsvSource({"8,10,7,managed,1,1", "7,11,7,managed,1,1", "7,10,8,managed,1,1",
            "7,10,7,legacy,1,1", "7,10,7,managed,0,1", "7,10,7,managed,1,2"})
    void retiredProofRequiresOriginalTenantRuntimeWorkspaceModeAndGeneration(long tenant,long runtime,long workspace,
            String mode,int deleted,long generation) throws Exception {
        var f=new Fixture();
        f.jdbc.update("UPDATE executor SET tenant_id=?,runtime_instance_id=?,management_mode=?,is_deleted=?,worker_generation=? WHERE id=20",tenant,runtime,mode,deleted,generation);
        f.jdbc.update("UPDATE runtime_instance SET workspace_id=? WHERE id=10",workspace);
        assertThrows(SecurityException.class,()->f.service.prepareWorkers(f.auth,"upgrade",1,f.closed));
        verify(f.operations,never()).updatePhase(any(),anyLong(),anyString());
    }

    @Test void retiredProofRejectsDeletedRuntime() throws Exception {
        var f=new Fixture();f.jdbc.update("UPDATE runtime_instance SET lifecycle_state='DELETED' WHERE id=10");
        assertThrows(SecurityException.class,()->f.service.prepareWorkers(f.auth,"upgrade",1,f.closed));
        verify(f.operations,never()).updatePhase(any(),anyLong(),anyString());
    }

    @ParameterizedTest @org.junit.jupiter.params.provider.ValueSource(strings={"dispatch","agent_conversation_turn"})
    void retiredProofStillRequiresEveryExecutionStopReceipt(String table) throws Exception {
        var f=new Fixture();
        doReturn(List.of(Map.of("id",50L))).when(f.jdbc).queryForList(startsWith("SELECT id FROM "+table+" "),eq(7L),eq(20L),eq(1L));
        assertEquals("old execution stop not accepted",assertThrows(IllegalStateException.class,
                ()->f.service.prepareWorkers(f.auth,"upgrade",1,f.closed)).getMessage());
        verify(f.operations,never()).updatePhase(any(),anyLong(),anyString());
    }

    @Test void retiredClosureDoesNotReplaceMissingLiveBindingProof() throws Exception {
        var f=new Fixture();var live=new BindingSpec(Decimal.of(21),Decimal.of(30),Decimal.of(1),"qca","RUNNING","r2","binding:21:1");
        f.op.setFrozenInventory(new ObjectMapper().writeValueAsString(Map.of("bindings",List.of(live))));
        assertEquals("complete frozen Worker stop inventory required",assertThrows(IllegalStateException.class,
                ()->f.service.prepareWorkers(f.auth,"upgrade",1,f.closed)).getMessage());
        verify(f.operations,never()).updatePhase(any(),anyLong(),anyString());
    }

    @Test void retiredBindingCannotBecomeACandidateWorker() throws Exception {
        var f=new Fixture();f.service.prepareWorkers(f.auth,"upgrade",1,f.closed);f.op.setPhase("VERIFYING");
        var candidate=new WorkerSnapshot(Decimal.of(20),Decimal.of(2),"new-unit","new-birth","/owned/root20",Decimal.of(1),"IDLE",List.of(),List.of(),"install");
        assertEquals("new Worker inventory incomplete",assertThrows(IllegalStateException.class,
                ()->f.service.confirmProof(f.auth,f.proof(List.of(candidate)))).getMessage());
    }

    @Test void incompleteRetiredClosureIsRejectedBeforeAnyStateChange() throws Exception {
        var f=new Fixture();
        for(var closed:List.of(new RuntimeInstanceOperationService.ClosedWorker(f.source,false,true,true),
                new RuntimeInstanceOperationService.ClosedWorker(f.source,true,false,true),
                new RuntimeInstanceOperationService.ClosedWorker(f.source,true,true,false)))
            assertThrows(IllegalStateException.class,()->f.service.prepareWorkers(f.auth,"upgrade",1,List.of(closed)));
        verify(f.operations,never()).updatePhase(any(),anyLong(),anyString());
    }

    private static class Fixture {
        final RuntimeInstanceDao instances=mock(RuntimeInstanceDao.class);
        final RuntimeInstanceOperationDao operations=mock(RuntimeInstanceOperationDao.class);
        final RuntimeInstanceService control=mock(RuntimeInstanceService.class);
        final JdbcTemplate jdbc=spy(new JdbcTemplate(new DriverManagerDataSource("jdbc:h2:mem:"+UUID.randomUUID()+";DB_CLOSE_DELAY=-1")));
        final RuntimeInstanceOperationService service=new RuntimeInstanceOperationService(instances,operations,control,mock(RuntimeReleaseController.class));
        final RuntimeCredentialService.InstanceAuth auth=new RuntimeCredentialService.InstanceAuth(7,10,7,RuntimeCredentialService.Scope.MANAGER);
        final RuntimeInstanceDO row=new RuntimeInstanceDO();
        final RuntimeInstanceOperationDO op=new RuntimeInstanceOperationDO();
        final WorkerSnapshot source=new WorkerSnapshot(Decimal.of(20),Decimal.of(1),"old-unit","old-birth","/owned/root20",Decimal.of(1),"STOPPED",List.of(),List.of(),"install");
        final List<RuntimeInstanceOperationService.ClosedWorker> closed=List.of(new RuntimeInstanceOperationService.ClosedWorker(source,true,true,true));
        Fixture() {
            // docs/autowonder-schema.sql: executor owns tenant_id; workspace_id belongs to runtime_instance.
            jdbc.execute("CREATE TABLE executor(id BIGINT,tenant_id BIGINT,runtime_instance_id BIGINT,management_mode VARCHAR,is_deleted INT,worker_generation BIGINT)");
            jdbc.execute("CREATE TABLE runtime_instance(id BIGINT,workspace_id BIGINT,lifecycle_state VARCHAR)");
            jdbc.update("INSERT INTO executor VALUES(20,7,10,'managed',1,1)");
            jdbc.update("INSERT INTO runtime_instance VALUES(10,7,'DEGRADED')");
            for(String table:List.of("dispatch","agent_conversation_turn"))
                doReturn(List.of()).when(jdbc).queryForList(startsWith("SELECT id FROM "+table+" "),eq(7L),eq(20L),eq(1L));
            ReflectionTestUtils.setField(service,"jdbc",jdbc);
            row.setId(10L);row.setTenantId(7L);row.setManagerEpoch(1L);row.setDesiredRevision(3L);row.setCommitRevision(2L);row.setActiveOperationId(100L);
            when(control.require(auth,true)).thenReturn(row);
            op.setId(100L);op.setTenantId(7L);op.setRuntimeInstanceId(10L);op.setRequestId("upgrade");op.setOperationType("UPGRADE");op.setTargetRelease("r2");op.setTargetDigest("b".repeat(64));op.setPhase("DRAINING");op.setOpVersion(0L);
            // Existing operations have no tombstone list; their immutable inventory must remain readable.
            op.setFrozenInventory("{\"bindings\":[]}");
            when(operations.findByRequest(7L,10L,"upgrade")).thenReturn(op);
            when(operations.updatePhase(any(),anyLong(),anyString())).thenReturn(1);
            when(instances.compareAndSetActiveOperation(7L,10L,1L,100L,null)).thenReturn(1);
            var prior=new RuntimeInstanceOperationDO();prior.setTargetDigest("a".repeat(64));when(operations.findLatestCommittedUpgrade(7L,10L)).thenReturn(prior);
        }
        RuntimeInstanceOperationService.CommitProof proof(List<WorkerSnapshot> candidates) {
            var before=new BootRecord(Decimal.of(3),"a".repeat(64),null,new BootPending("upgrade","b".repeat(64),"VERIFYING",List.of(source)),"CLOSED");
            var after=new BootRecord(Decimal.of(4),"b".repeat(64),"a".repeat(64),new BootPending("upgrade","b".repeat(64),"COMMITTED",List.of(source)),"CLOSED");
            var receipt=new RuntimeInstanceOperationService.CandidateReceipt("upgrade","b".repeat(64),Decimal.of(4),after,List.of(source),closed,candidates,before);
            return new RuntimeInstanceOperationService.CommitProof("upgrade",Decimal.of(1),receipt);
        }
    }
}
