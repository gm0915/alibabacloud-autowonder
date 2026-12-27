package com.aliyun.autowonder.websocket;

import com.aliyun.autowonder.dispatch.ExecutionOwnershipService;
import com.aliyun.autowonder.executor.ExecutorDO;
import com.aliyun.autowonder.executor.ExecutorDao;
import com.aliyun.autowonder.executor.TokenService;
import com.aliyun.autowonder.json.JSON;
import com.aliyun.autowonder.runtimeinstance.ManagedCompatibilityGate;
import com.aliyun.autowonder.runtimeinstance.ManagedProtocol.*;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class RetiredQcaCancellationTest {
    private final ExecutorDao executors = mock(ExecutorDao.class);
    private final TokenService tokens = mock(TokenService.class);
    private final ExecutionOwnershipService ownership = mock(ExecutionOwnershipService.class);
    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final RetiredQcaCancellation service = new RetiredQcaCancellation(executors, tokens,
            new ManagedCompatibilityGate(true, () -> true, java.util.Set.of("v1")), ownership, jdbc);

    private ExecutorDO fixture() {
        var row = new ExecutorDO();
        row.setId(9L); row.setTenantId(100L); row.setRuntimeInstanceId(8L); row.setWorkerGeneration(3L);
        row.setIsDeleted(1); row.setManagementMode("managed"); row.setProviderId("qca"); row.setTokenRef("original");
        when(executors.findDeletedQcaForCancellation(9L)).thenReturn(row);
        when(tokens.validate("original", "worker")).thenReturn(true);
        return row;
    }

    @Test void acceptsOnlyDeletedQcaOriginalGenerationAndCredential() {
        var row = fixture();
        assertNull(service.authenticate(9, "worker", null));
        assertNull(service.authenticate(9, "worker", "2"));
        assertNull(service.authenticate(9, "wrong", "3"));
        assertNotNull(service.authenticate(9, "worker", "3"));
        row.setIsDeleted(0);
        assertNull(service.authenticate(9, "worker", "3"));
        row.setIsDeleted(1); row.setProviderId("qoder");
        assertNull(service.authenticate(9, "worker", "3"));
        verifyNoInteractions(jdbc, ownership);
    }

    @Test void emitsOnlyExactOriginalCancellationUntilAcceptedStop() {
        fixture();
        var principal = service.authenticate(9, "worker", "3");
        var fence = new ExecutionFence(Decimal.of(9), Decimal.of(3), Decimal.of(1), Decimal.of(12), null, Decimal.of(2));
        when(jdbc.queryForList(anyString(), eq(Long.class), eq(100L), eq(9L), eq(3L))).thenReturn(List.of(12L));
        when(ownership.currentFence(100L, 12L, null)).thenReturn(fence);
        var frames = service.frames(principal);
        assertEquals(1, frames.size());
        var frame = JSON.parseObject(frames.get(0));
        assertEquals(java.util.Set.of("type", "dispatchId", "executorId", "cancel", "executionFence"), frame.keySet());
        assertEquals("TASK_PAUSE", frame.getString("type"));
        assertTrue(frame.getBooleanValue("cancel"));
        assertEquals("3", frame.getJSONObject("executionFence").getString("workerGeneration"));
        when(ownership.hasAcceptedStop(100L, fence)).thenReturn(true);
        assertTrue(service.frames(principal).isEmpty());
    }

    @Test void rechecksCredentialAndOwnerBeforeSending() {
        var row = fixture();
        var principal = service.authenticate(9, "worker", "3");
        row.setTokenRef("rotated");
        assertTrue(service.frames(principal).isEmpty());
        verifyNoInteractions(jdbc, ownership);
        row.setTokenRef("original");
        when(jdbc.queryForList(anyString(), eq(Long.class), eq(100L), eq(9L), eq(3L))).thenReturn(List.of(12L));
        when(ownership.currentFence(100L, 12L, null)).thenReturn(
                new ExecutionFence(Decimal.of(10), Decimal.of(3), Decimal.of(1), Decimal.of(12), null, Decimal.of(2)));
        assertThrows(SecurityException.class, () -> service.frames(principal));
    }

    @Test void mapperUsesRuntimeLifecycleAndPreservesWorkspaceBoundary() throws Exception {
        var db = new org.h2.jdbcx.JdbcDataSource();
        db.setURL("jdbc:h2:mem:retired" + java.util.UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1");
        var sql = new JdbcTemplate(db);
        sql.execute("CREATE TABLE runtime_instance(id BIGINT PRIMARY KEY, workspace_id BIGINT, lifecycle_state VARCHAR(32))");
        sql.execute("CREATE TABLE executor(id BIGINT PRIMARY KEY, tenant_id BIGINT, runtime_instance_id BIGINT, "
                + "is_deleted INT, management_mode VARCHAR(16), provider_id VARCHAR(32), worker_generation BIGINT)");
        sql.update("INSERT INTO runtime_instance VALUES(8,100,'DEGRADED')");
        sql.update("INSERT INTO executor VALUES(9,100,8,1,'managed','qca',3)");
        var configuration = new org.apache.ibatis.session.Configuration();
        configuration.setMapUnderscoreToCamelCase(true);
        var factory = new org.mybatis.spring.SqlSessionFactoryBean();
        factory.setDataSource(db);
        factory.setConfiguration(configuration);
        factory.setMapperLocations(new org.springframework.core.io.ClassPathResource("mapping/ExecutorDao.xml"));
        try (var session = factory.getObject().openSession()) {
            var dao = session.getMapper(ExecutorDao.class);
            assertEquals(100L, dao.findDeletedQcaForCancellation(9L).getTenantId());
            sql.update("UPDATE runtime_instance SET workspace_id=101");
            session.clearCache();
            assertNull(dao.findDeletedQcaForCancellation(9L));
            sql.update("UPDATE runtime_instance SET workspace_id=100,lifecycle_state='DELETED'");
            session.clearCache();
            assertNull(dao.findDeletedQcaForCancellation(9L));
        }
    }
}
