package com.aliyun.autowonder.dispatch;

import com.aliyun.autowonder.dispatch.NativeTransportProtocol.*;
import com.aliyun.autowonder.executor.*;
import com.aliyun.autowonder.runtimeinstance.*;
import com.aliyun.autowonder.runtimeinstance.ManagedProtocol.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.*;
import org.springframework.jdbc.datasource.init.ScriptUtils;
import org.springframework.core.io.FileSystemResource;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.utility.DockerImageName;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** Owned isolated InnoDB: binding revocation serializes against stateless transport renewal. */
class NativeTransportMySqlTest {
    @Test void authenticGrantAdmitsPurelyAndBindingRevocationCannotRaceRenewal() throws Exception {
        org.junit.jupiter.api.Assumptions.assumeTrue(
                org.testcontainers.DockerClientFactory.instance().isDockerAvailable(),
                "Docker is required for real MySQL 8.4.4 integration semantics");
        try(var mysql=new MySQLContainer<>(DockerImageName.parse(System.getProperty("managed.mysql.image","mysql:8.4.4")).asCompatibleSubstituteFor("mysql"))
                .withDatabaseName("native_transport_owned").withUsername("test").withPassword("test")) {
            mysql.start();var db=new DriverManagerDataSource(mysql.getJdbcUrl(),mysql.getUsername(),mysql.getPassword());
            try(var connection=db.getConnection()) {
                ScriptUtils.executeSqlScript(connection,new FileSystemResource("docs/autowonder-schema.sql"));
                ScriptUtils.executeSqlScript(connection,new FileSystemResource("docs/migration/V140__execution_authority.sql"));
            }
            var jdbc=new JdbcTemplate(db);var tx=new TransactionTemplate(new DataSourceTransactionManager(db));var json=new ObjectMapper();
            var ref=json.treeToValue(json.readTree(getClass().getResourceAsStream("/native-transport/v1.json")).path("claims").path("nativeLifetimeRef"),NativeLifetimeRef.class);
            jdbc.update("INSERT INTO runtime_instance(id,workspace_id,installation_id,manager_epoch,workspace_authorization,lifecycle_state) VALUES(10,7,'installation-test',1,'[7]','READY')");
            jdbc.update("INSERT INTO executor(id,tenant_id,agent_id,name,token_ref,management_mode,runtime_instance_id,worker_generation,provider_id,provider_identity,desired_state,config_version,observed_config_version) VALUES(20,7,9,'worker','encrypted-worker','managed',10,3,'qoder',?,'READY',1,1)",json.writeValueAsString(ref.provider()));
            Instant expiry=Instant.now().plusSeconds(80).truncatedTo(java.time.temporal.ChronoUnit.MILLIS);
            jdbc.update("INSERT INTO dispatch(id,tenant_id,source_type,workitem_id,agent_id,executor_id,status,attempt,idempotency_key,execution_epoch,owner_worker_generation,lease_expires_at,provider_config_snapshot) VALUES(30,7,'SCHEDULED_TASK_RUN',11,9,20,'RUNNING',1,'native-test',5,3,?,?)",java.sql.Timestamp.from(expiry),json.writeValueAsString(Map.of("providerIdentity",ref.provider())));
            var signer=new ManagedExecutionGrant(new byte[32],Clock.systemUTC());var gate=new ManagedCompatibilityGate(true,()->true,Set.of("v1"));
            var verifier=new ExecutionFenceVerifier(jdbc,signer,gate);var dao=mock(ExecutorDao.class);
            when(dao.findById(20L)).thenAnswer(inv->jdbc.queryForObject("SELECT * FROM executor WHERE id=20",(rs,i)->{
                var r=new ExecutorDO();r.setProviderId(rs.getString("provider_id"));r.setProviderIdentity(rs.getString("provider_identity"));r.setDesiredState(rs.getString("desired_state"));r.setConfigVersion(rs.getInt("config_version"));r.setObservedConfigVersion(rs.getLong("observed_config_version"));return r;
            }));
            var providers=new ProviderBindingPolicy(dao,mock(RuntimeInstanceDao.class),gate,jdbc,mock(TokenService.class));
            var service=new NativeTransportService(verifier,signer,dao,providers,jdbc);var worker=new ExecutionWorkerAuthFilter.WorkerPrincipal(7,20,10,3,"encrypted-worker");
            var fence=new ExecutionFence(Decimal.of(20),Decimal.of(3),Decimal.of(5),Decimal.of(30),null,Decimal.of(1));
            var grant=signer.issue(ref.instanceRef(),fence,"admitted-reservation",expiry);
            var original=jdbc.queryForMap("SELECT * FROM dispatch WHERE id=30");
            var permit=tx.execute(s->service.admit(worker,new AdmitRequest(grant,"admitted-reservation",ref)));
            assertEquals(original,jdbc.queryForMap("SELECT * FROM dispatch WHERE id=30"));
            jdbc.update("UPDATE dispatch SET status='SUCCEEDED',execution_epoch=6 WHERE id=30");
            jdbc.update("UPDATE runtime_instance SET manager_epoch=9,lifecycle_state='OFFLINE',admission_state='CLOSED' WHERE id=10");
            jdbc.update("UPDATE executor SET desired_state='NO_NEW_ASSIGNMENTS',config_version=3 WHERE id=20");
            assertEquals(ref,tx.execute(s->service.renew(worker,new RenewRequest(ref,permit.identitySeal()))).nativeLifetimeRef());
            jdbc.update("UPDATE executor SET observed_config_version=4 WHERE id=20");
            assertThrows(SecurityException.class,()->tx.execute(s->service.renew(worker,new RenewRequest(ref,permit.identitySeal()))));
            jdbc.update("UPDATE executor SET observed_config_version=1 WHERE id=20");
            assertEquals(java.sql.Timestamp.from(expiry),jdbc.queryForObject("SELECT lease_expires_at FROM dispatch WHERE id=30",java.sql.Timestamp.class));
            var pool=Executors.newSingleThreadExecutor();var locked=new CountDownLatch(1);var release=new CountDownLatch(1);
            try {
                var revoke=pool.submit(()->tx.execute(s->{jdbc.queryForList("SELECT id FROM executor WHERE id=20 FOR UPDATE");locked.countDown();try{assertTrue(release.await(10,TimeUnit.SECONDS));}catch(InterruptedException e){throw new RuntimeException(e);}jdbc.update("UPDATE executor SET is_deleted=1 WHERE id=20");return true;}));
                assertTrue(locked.await(10,TimeUnit.SECONDS));
                var scheduler=Executors.newSingleThreadScheduledExecutor();scheduler.schedule(release::countDown,200,TimeUnit.MILLISECONDS);
                try {assertThrows(SecurityException.class,()->tx.execute(s->service.renew(worker,new RenewRequest(ref,permit.identitySeal()))));}finally{scheduler.shutdownNow();}
                assertTrue(revoke.get(10,TimeUnit.SECONDS));
            } finally {release.countDown();pool.shutdownNow();}
        }
    }
}
