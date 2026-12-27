package com.aliyun.autowonder.dispatch;

import com.aliyun.autowonder.dispatch.NativeTransportProtocol.*;
import com.aliyun.autowonder.executor.*;
import com.aliyun.autowonder.runtimeinstance.*;
import com.aliyun.autowonder.runtimeinstance.ManagedProtocol.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import java.time.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

/** Real signer and current-binding verifier, deterministic indexed DAO/JDBC fixtures; no OS claim. */
class NativeTransportServiceTest {
    ObjectMapper json=new ObjectMapper(); JdbcTemplate jdbc; ExecutorDao executors; ProviderBindingPolicy providers;
    ManagedExecutionGrant signer; NativeTransportService service; ExecutorDO binding; NativeLifetimeRef ref;
    ExecutionGrant grant; ExecutionWorkerAuthFilter.WorkerPrincipal worker;
    Map<String,Object> snapshot=new HashMap<>();
    Map<String,Object> runtime,bindingRow,owner; List<String> queries;
    @BeforeEach void setup() throws Exception {
        ref=json.treeToValue(json.readTree(getClass().getResourceAsStream("/native-transport/v1.json")).path("claims").path("nativeLifetimeRef"),NativeLifetimeRef.class);
        snapshot.put("providerIdentity",ref.provider());
        signer=new ManagedExecutionGrant(new byte[32],Clock.fixed(Instant.parse("2026-11-13T00:00:00Z"),ZoneOffset.UTC));
        worker=new ExecutionWorkerAuthFilter.WorkerPrincipal(7,20,10,3,"encrypted-worker");
        grant=signer.issue(ref.instanceRef(),new ExecutionFence(Decimal.of(20),Decimal.of(3),Decimal.of(5),Decimal.of(30),null,Decimal.of(1)),"admitted-reservation",signer.now().plusSeconds(80));
        binding=new ExecutorDO();binding.setId(20L);binding.setProviderId("qoder");binding.setProviderIdentity(json.writeValueAsString(ref.provider()));
        binding.setDesiredState("READY");binding.setConfigVersion(1);binding.setObservedConfigVersion(1L);
        bindingRow=new HashMap<>(Map.of("management_mode","managed","runtime_instance_id",10L,"worker_generation",3L,"token_ref","encrypted-worker","is_deleted",0));
        runtime=new HashMap<>(Map.of("installation_id","installation-test","lifecycle_state","READY","manager_epoch",1L));
        owner=new HashMap<>(Map.of("owner_id",20L,"owner_worker_generation",3L,"execution_epoch",5L,"business_attempt",1L,"lease_expires_at",java.sql.Timestamp.from(signer.now().plusSeconds(80)),"status","RUNNING","is_deleted",0));
        queries=new ArrayList<>();
        jdbc=mock(JdbcTemplate.class,inv->{
            if(inv.getMethod().getName().equals("queryForObject")) return 2;
            if(inv.getMethod().getName().equals("query") || inv.getMethod().getName().equals("queryForList")) {
                String sql=inv.getArgument(0);queries.add(sql);
                if(sql.contains("provider_config_snapshot")) return List.of(Map.of("provider_config_snapshot",json.writeValueAsString(snapshot)));
                if(sql.contains("FROM runtime_instance")) return List.of(runtime);
                if(sql.contains("FROM executor")) return List.of(bindingRow);
                if(sql.contains("FROM dispatch")) return List.of(owner);
                throw new AssertionError(sql);
            }
            return RETURNS_DEFAULTS.answer(inv);
        });
        executors=mock(ExecutorDao.class);when(executors.findById(20L)).thenReturn(binding);
        providers=mock(ProviderBindingPolicy.class);when(providers.verified(ref.provider())).thenReturn(true);
        var gate=new ManagedCompatibilityGate(true,()->true,Set.of("v1"));
        service=new NativeTransportService(new ExecutionFenceVerifier(jdbc,signer,gate),signer,executors,providers,jdbc);
        TransactionSynchronizationManager.setActualTransactionActive(true);
    }
    @AfterEach void cleanup(){TransactionSynchronizationManager.setActualTransactionActive(false);}
    NativeTransportPermit admit(){return service.admit(worker,new AdmitRequest(grant,"admitted-reservation",ref));}
    @Test void admissionIsPureAndRenewalDoesNotConsultBusinessOwnerOrExtendGrant() {
        var permit=admit();var original=Map.copyOf(owner);
        owner.put("status","SUCCEEDED");owner.put("execution_epoch",6L);queries.clear();
        runtime.put("manager_epoch",999L);runtime.put("lifecycle_state","OFFLINE");binding.setDesiredState("NO_NEW_ASSIGNMENTS");
        assertEquals(ref,service.renew(worker,new RenewRequest(ref,permit.identitySeal())).nativeLifetimeRef());
        assertTrue(queries.stream().noneMatch(q->q.contains("FROM dispatch")||q.contains("agent_conversation_turn")));
        assertEquals(original.get("lease_expires_at"),owner.get("lease_expires_at"));
        assertEquals("2026-11-13T00:01:20Z",grant.expiresAt());
        verify(jdbc,never()).update(anyString(),any(Object[].class));
        assertThrows(SecurityException.class,()->admit());
    }
    @Test void retiredCurrentBusinessGrantAllowsColdRebuildWithoutNewBusinessAdmission() {
        var permit=admit();binding.setDesiredState("NO_NEW_ASSIGNMENTS");
        assertEquals(ref,admit().nativeLifetimeRef());
        owner.put("execution_epoch",0L);assertThrows(SecurityException.class,()->admit());owner.put("execution_epoch",5L);
        var later=new ManagedExecutionGrant(new byte[32],Clock.fixed(signer.now().plusSeconds(1000),ZoneOffset.UTC));
        var gate=new ManagedCompatibilityGate(true,()->true,Set.of("v1"));
        var after=new NativeTransportService(new ExecutionFenceVerifier(jdbc,later,gate),later,executors,providers,jdbc);
        assertThrows(SecurityException.class,()->after.admit(worker,new AdmitRequest(grant,"admitted-reservation",ref)));
        var renewed=after.renew(worker,new RenewRequest(ref,permit.identitySeal()));
        assertEquals(later.now().plusSeconds(90).toString(),renewed.expiresAt());
    }
    @Test void signedTransportCanRenewDuringPendingLaunchEditWithoutNewAdmission() {
        binding.setConfigVersion(2);
        binding.setObservedConfigVersion(2L);
        var request=new RenewRequest(ref,admit().identitySeal());
        binding.setConfigVersion(3);
        assertEquals(ref,service.renew(worker,request).nativeLifetimeRef());
        assertThrows(SecurityException.class,this::admit);
        binding.setDesiredState("STOPPED");
        assertThrows(SecurityException.class,()->service.renew(worker,request));
        binding.setDesiredState("READY");
        binding.setProviderId("other");
        assertThrows(SecurityException.class,()->service.renew(worker,request));
    }

    @Test void nextStepRequiresTheOriginalAppliedSnapshotWhileLaunchEditIsPending() {
        binding.setConfigVersion(3);
        binding.setObservedConfigVersion(2L);
        snapshot.put("config_version",2);
        snapshot.put("observed_config_version",2);
        assertEquals(ref,admit().nativeLifetimeRef());
        snapshot.put("observed_config_version",1);
        assertThrows(SecurityException.class,this::admit);
        snapshot.put("observed_config_version",2);
        snapshot.put("config_version",3);
        assertThrows(SecurityException.class,this::admit);
        snapshot.put("config_version",2);
        owner.put("execution_epoch",0L);
        assertThrows(SecurityException.class,this::admit);
    }

    @Test void missingOrFutureObservedVersionCannotRenew() {
        var request=new RenewRequest(ref,admit().identitySeal());
        for(Long observed:Arrays.asList(null,0L,-1L,2L)) {
            binding.setObservedConfigVersion(observed);
            assertThrows(SecurityException.class,()->service.renew(worker,request));
        }
    }

    @Test void revocationGenerationTokenProviderAndForeignPrincipalAllDeny() {
        var permit=admit();var request=new RenewRequest(ref,permit.identitySeal());
        for(String field:List.of("is_deleted","runtime_instance_id","worker_generation","token_ref","management_mode")) {
            Object old=bindingRow.get(field);bindingRow.put(field,field.equals("token_ref")||field.equals("management_mode")?"changed":99L);
            assertThrows(SecurityException.class,()->service.renew(worker,request),field);bindingRow.put(field,old);
        }
        for(var foreign:List.of(new ExecutionWorkerAuthFilter.WorkerPrincipal(8,20,10,3,"encrypted-worker"),new ExecutionWorkerAuthFilter.WorkerPrincipal(7,21,10,3,"encrypted-worker"),new ExecutionWorkerAuthFilter.WorkerPrincipal(7,20,11,3,"encrypted-worker"),new ExecutionWorkerAuthFilter.WorkerPrincipal(7,20,10,4,"encrypted-worker")))
            assertThrows(SecurityException.class,()->service.renew(foreign,request));
        binding.setProviderId("changed");assertThrows(SecurityException.class,()->service.renew(worker,request));binding.setProviderId("qoder");
        binding.setProviderIdentity(binding.getProviderIdentity().replace("account-test","account-other"));assertThrows(SecurityException.class,()->service.renew(worker,request));
        binding.setProviderIdentity("{malformed");assertThrows(SecurityException.class,()->service.renew(worker,request),"malformed current provider is a machine authorization denial");
        binding.setProviderIdentity(write(ref.provider()));when(providers.verified(ref.provider())).thenReturn(false);assertThrows(SecurityException.class,()->service.renew(worker,request));
    }
    @Test void savedButUnappliedConfigVersionAllowsActiveLifetimeWhileInvalidStateDenies() {
        var permit=admit();var request=new RenewRequest(ref,permit.identitySeal());
        binding.setConfigVersion(3);binding.setObservedConfigVersion(1L);
        assertEquals(ref,service.renew(worker,request).nativeLifetimeRef());
        assertThrows(SecurityException.class,this::admit,"pending launch edit requires the applied snapshot versions");
        snapshot.put("config_version",2);
        snapshot.put("observed_config_version",1);
        assertThrows(SecurityException.class,this::admit,"snapshot version must match the applied version");
        snapshot.put("config_version",1);
        assertEquals(ref,admit().nativeLifetimeRef());
        snapshot.put("observed_config_version","1");
        assertThrows(SecurityException.class,this::admit,"snapshot versions must be integers");
        snapshot.put("observed_config_version",1);
        snapshot.remove("config_version");
        assertThrows(SecurityException.class,this::admit,"missing snapshot version must be rejected");
        snapshot.put("config_version",1);
        String identity=binding.getProviderIdentity();
        binding.setProviderIdentity(identity.replace("account-test","account-other"));
        assertThrows(SecurityException.class,()->service.renew(worker,request));
        binding.setProviderIdentity(identity);
        binding.setDesiredState("STOPPED");
        assertThrows(SecurityException.class,()->service.renew(worker,request));
        binding.setDesiredState("READY");
        binding.setObservedConfigVersion(null);
        assertThrows(SecurityException.class,()->service.renew(worker,request));
        binding.setObservedConfigVersion(0L);
        assertThrows(SecurityException.class,()->service.renew(worker,request));
        binding.setObservedConfigVersion(-1L);
        assertThrows(SecurityException.class,()->service.renew(worker,request));
        binding.setObservedConfigVersion(4L);
        assertThrows(SecurityException.class,()->service.renew(worker,request));
        binding.setObservedConfigVersion(1L);
        binding.setConfigVersion(0);
        assertThrows(SecurityException.class,()->service.renew(worker,request));
        binding.setConfigVersion(null);
        assertThrows(SecurityException.class,()->service.renew(worker,request));
    }
    @Test void invalidReservationAndOriginalGrantDenyWithoutNewAdmission() {
        assertThrows(SecurityException.class,()->service.admit(worker,new AdmitRequest(grant,"wrong",ref)));
        assertThrows(SecurityException.class,()->service.admit(worker,new AdmitRequest(new ExecutionGrant(grant.fence(),grant.expiresAt(),"awnt1.invalid.invalid"),"admitted-reservation",ref)));
    }
    String write(Object value){try{return json.writeValueAsString(value);}catch(Exception e){throw new RuntimeException(e);}}
}
