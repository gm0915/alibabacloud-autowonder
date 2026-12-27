package com.aliyun.autowonder.dispatch;

import com.aliyun.autowonder.memory.store.ManagedMemoryContinuationService;
import com.aliyun.autowonder.runtimeinstance.ManagedProtocol.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.util.ReflectionTestUtils;
import java.time.Clock;
import java.time.Instant;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class RetiredQcaContinuationTest {
    @ParameterizedTest
    @ValueSource(strings={"valid","missing-stop","changed-stop","unclosed-stop","deleted-runtime","foreign-installation",
            "foreign-token","changed-generation","wrong-provider","deleted-dispatch","changed-owner","wrong-digest","wrong-cursor"})
    void retiredReadbackRequiresExactAcceptedStop(String mode) throws Exception {
        var db=new DriverManagerDataSource("jdbc:h2:mem:"+UUID.randomUUID()+";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1","sa","");
        // H2 supports the same row lookup with FOR UPDATE; native MySQL lock semantics are covered separately.
        var jdbc=new JdbcTemplate(db) {
            @Override public <T> List<T> query(String sql, RowMapper<T> mapper, Object... args) {
                return super.query(sql.replace(" FOR SHARE"," FOR UPDATE"),mapper,args);
            }
        };
        jdbc.execute("CREATE TABLE executor(id BIGINT,tenant_id BIGINT,management_mode VARCHAR,provider_id VARCHAR,runtime_instance_id BIGINT,worker_generation BIGINT,token_ref VARCHAR,is_deleted INT)");
        jdbc.execute("CREATE TABLE runtime_instance(id BIGINT,workspace_id BIGINT,installation_id VARCHAR,lifecycle_state VARCHAR)");
        jdbc.execute("CREATE TABLE dispatch(id BIGINT,tenant_id BIGINT,executor_id BIGINT,owner_worker_generation BIGINT,execution_epoch BIGINT,attempt INT,is_deleted INT,execution_authority VARCHAR,source_type VARCHAR,workitem_id BIGINT,agent_id BIGINT,sdlc_step_id BIGINT)");
        jdbc.update("INSERT INTO executor VALUES(20,7,'managed','qca',10,3,'original-token',1)");
        jdbc.update("INSERT INTO runtime_instance VALUES(10,7,'installation-A','DEGRADED')");
        var instance=new InstanceRef("installation-A",Decimal.of(10),Decimal.of(7),Decimal.of(7));
        var fence=new ExecutionFence(Decimal.of(20),Decimal.of(3),Decimal.of(5),Decimal.of(30),null,Decimal.of(1));
        var scope=new ExecutionOwnershipService.ExecutionScope("reservation-A","/owned/task","operation-A");
        var unit=new ExecutionOwnershipService.WorkerUnit("worker.service","invocation-A","boot-A","birth-A","/worker",List.of());
        var signer=new ManagedExecutionGrant(new byte[32],Clock.systemUTC());
        var origin=new ManagedResultOrigin(instance,fence,scope,null,null,"a".repeat(64));
        String capsule=signer.issueResultOrigin(origin);
        var json=new ObjectMapper().setSerializationInclusion(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL);
        var authority=json.createObjectNode();
        authority.put("resultOriginCapsule",capsule); authority.put("reservationId",scope.reservationId());
        authority.set("ownerUnit",json.valueToTree(unit)); authority.set("ownerScope",json.valueToTree(scope));
        authority.set("preparation",json.valueToTree(Map.of("state","CONSUMED","instanceRef",instance,"fence",fence)));
        var stop=new ExecutionOwnershipService.StopReceipt("stop-A",fence,unit,"CONFIRMED_STOPPED",false,false,List.of(),Instant.now().toString(),scope,true,true,true,"b".repeat(64));
        authority.set("stopReceipt",json.valueToTree(stop));
        switch(mode) {
            case "missing-stop" -> authority.remove("stopReceipt");
            case "changed-stop" -> ((com.fasterxml.jackson.databind.node.ObjectNode)authority.get("stopReceipt").get("fence")).put("executionEpoch","6");
            case "unclosed-stop" -> ((com.fasterxml.jackson.databind.node.ObjectNode)authority.get("stopReceipt")).put("operationsStopped",false);
            case "deleted-runtime" -> jdbc.update("UPDATE runtime_instance SET lifecycle_state='DELETED'");
            case "foreign-installation" -> jdbc.update("UPDATE runtime_instance SET installation_id='another'");
            case "foreign-token" -> jdbc.update("UPDATE executor SET token_ref='rotated'");
            case "changed-generation" -> jdbc.update("UPDATE executor SET worker_generation=4");
            case "wrong-provider" -> jdbc.update("UPDATE executor SET provider_id='qodercli'");
        }
        jdbc.update("INSERT INTO dispatch VALUES(30,7,20,3,5,1,0,?,'SCHEDULED_TASK_RUN',NULL,NULL,NULL)",json.writeValueAsString(authority));
        if(mode.equals("deleted-dispatch")) jdbc.update("UPDATE dispatch SET is_deleted=1");
        if(mode.equals("changed-owner")) jdbc.update("UPDATE dispatch SET executor_id=21");
        var verifier=new ExecutionFenceVerifier(jdbc,signer,new com.aliyun.autowonder.runtimeinstance.ManagedCompatibilityGate(true,()->true,Set.of("v1")));
        ReflectionTestUtils.setField(verifier,"authoritySchemaReady",true);
        var service=new ExecutionOwnershipService(jdbc,new DataSourceTransactionManager(db),verifier,signer,Clock.systemUTC(),90);
        var memory=mock(ManagedMemoryContinuationService.class);
        ReflectionTestUtils.setField(service,"memoryContinuations",memory);
        var page=new ManagedMemoryContinuationService.ContinuationPage(List.of(),"0",false);
        when(memory.readback(origin,0)).thenReturn(page);
        var worker=new ExecutionWorkerAuthFilter.WorkerPrincipal(7,20,10,3,"original-token");
        String digest=mode.equals("wrong-digest")?"f".repeat(64):ManagedGenerationReceiptVerifier.sha(capsule);
        String cursor=mode.equals("wrong-cursor")?"-1":"0";
        if(mode.equals("valid")) {
            assertSame(page,service.continuations(worker,null,cursor,fence,digest));
            verify(memory).readback(origin,0);
        } else {
            if(mode.equals("wrong-cursor")) assertThrows(IllegalArgumentException.class,()->service.continuations(worker,null,cursor,fence,digest));
            else assertThrows(SecurityException.class,()->service.continuations(worker,null,cursor,fence,digest));
            verifyNoInteractions(memory);
        }
    }
}
