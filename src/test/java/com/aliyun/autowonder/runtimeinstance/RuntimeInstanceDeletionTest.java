package com.aliyun.autowonder.runtimeinstance;

import com.aliyun.autowonder.executor.*;
import com.aliyun.autowonder.agent.AgentDao;
import com.aliyun.autowonder.websocket.PresenceManager;
import com.aliyun.autowonder.context.AutoWonderContext;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.jdbc.core.JdbcTemplate;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class RuntimeInstanceDeletionTest {
    final RuntimeInstanceDao instances=mock(RuntimeInstanceDao.class);
    final RuntimeInstanceOperationDao operations=mock(RuntimeInstanceOperationDao.class);
    final ExecutorService executorService=mock(ExecutorService.class);
    final RuntimeCredentialService credentials=new RuntimeCredentialService();
    final com.aliyun.autowonder.security.crypto.SecretCrypto keys=com.aliyun.autowonder.security.crypto.TestSecretCrypto.create();
    final ObjectMapper json=new ObjectMapper();
    final JdbcTemplate jdbc;
    final RuntimeInstanceService control;
    final RuntimeManagementService management;
    final RuntimeInstanceDO row=new RuntimeInstanceDO();
    final RuntimeInstanceService.AuthenticatedPrincipal actor=new RuntimeInstanceService.AuthenticatedPrincipal(7,42);
    final RuntimeCredentialService.InstanceAuth auth=new RuntimeCredentialService.InstanceAuth(7,21,42,RuntimeCredentialService.Scope.MANAGER);
    RuntimeCredentialService.State state;

    RuntimeInstanceDeletionTest() throws Exception {
        var db=new JdbcDataSource();db.setURL("jdbc:h2:mem:delete"+UUID.randomUUID()+";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1");jdbc=new JdbcTemplate(db);
        jdbc.execute("CREATE TABLE executor (id BIGINT, tenant_id BIGINT, runtime_instance_id BIGINT, is_deleted INT)");
        control=new RuntimeInstanceService(instances,mock(ExecutorDao.class),credentials,keys,mock(TokenService.class),new ManagedCompatibilityGate(true,()->true,Set.of("v1")),mock(PresenceManager.class),mock(RuntimeReleaseController.class));
        management=new RuntimeManagementService(control,instances,operations,mock(ExecutorDao.class),mock(PresenceManager.class),mock(AgentDao.class),executorService,mock(ProviderBindingPolicy.class),jdbc);
        row.setId(21L);row.setTenantId(7L);row.setWorkspaceAuthorization("42");row.setInstallationId("kept-installation");row.setManagerEpoch(0L);row.setCommitRevision(0L);row.setDesiredRevision(0L);row.setObservedRevision(0L);row.setLifecycleState("REGISTERED");row.setAdmissionState("CLOSED");row.setBootstrapManifest("original-manifest");
        state=credentials.create();
        row.setCredentialRef(keys.encrypt(json.writeValueAsString(new RuntimeInstanceService.Credentials(state,null))));
        when(instances.findById(7L,21L)).thenReturn(row);when(instances.lockById(7L,21L)).thenReturn(row);when(instances.findByInstallation(7L,"kept-installation")).thenReturn(row);
        when(instances.updateState(any(),anyLong(),anyLong())).thenReturn(1);
        doAnswer(call->{jdbc.update("UPDATE executor SET is_deleted=1 WHERE id=? AND tenant_id=?",call.getArgument(0,Long.class),call.getArgument(1,Long.class));return null;}).when(executorService).delete(anyLong(),anyLong(),anyLong());
    }
    void delete(RuntimeInstanceService.AuthenticatedPrincipal principal) {
        try { AutoWonderContext.get().setUserId(99L); management.delete(principal,21L); }
        finally { AutoWonderContext.destroy(); }
    }
    @ParameterizedTest @ValueSource(strings={"REGISTERED","READY","OFFLINE","STOP_REQUESTED","STOPPED","WAITING_RESOURCE"})
    void anyLifecycleCanBeDeletedWithoutStopping(String lifecycle) {
        row.setLifecycleState(lifecycle);row.setAdmissionState("OPEN");row.setManagerEpoch(1L);row.setCommitRevision(4L);row.setObservedRelease("beta.1");row.setActiveOperationId(999L);
        assertDoesNotThrow(()->delete(actor));
        assertEquals("DELETED",row.getLifecycleState());assertEquals("CLOSED",row.getAdmissionState());assertNull(row.getCredentialRef());
        assertEquals(999L,row.getActiveOperationId());assertEquals("original-manifest",row.getBootstrapManifest());verifyNoInteractions(operations);
    }
    @Test void deletionRevokesOldRegistrationAndManagerCredentials() throws Throwable {
        String ticket=credentials.issue(state,7,21,42,RuntimeCredentialService.Scope.REGISTRATION);
        String manager=credentials.issue(state,7,21,42,RuntimeCredentialService.Scope.MANAGER);
        assertNotNull(control.authenticate(ticket));delete(actor);
        assertThrows(SecurityException.class,()->control.authenticate(ticket));assertThrows(SecurityException.class,()->control.authenticate(manager));
        assertThrows(SecurityException.class,()->control.require(auth,false));
        assertThrows(IllegalStateException.class,()->control.register(new RuntimeInstanceService.RegistrationRequest("kept-installation","retry"),actor));
    }
    @Test void cascadeIncludesEveryChildBeyondReadModelPageAndLeavesOtherInstances() {
        for(long id=1;id<=205;id++)jdbc.update("INSERT INTO executor VALUES (?,7,21,0)",id);
        jdbc.update("INSERT INTO executor VALUES (300,8,21,0),(301,7,22,0)");
        delete(actor);
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM executor WHERE tenant_id=7 AND runtime_instance_id=21 AND is_deleted=0",Integer.class));
        assertEquals(2,jdbc.queryForObject("SELECT COUNT(*) FROM executor WHERE is_deleted=0",Integer.class));
        verify(executorService,times(205)).delete(anyLong(),eq(7L),eq(99L));
        verify(executorService,never()).delete(eq(300L),anyLong(),anyLong());verify(executorService,never()).delete(eq(301L),anyLong(),anyLong());
    }
    @Test void cascadeUsesCurrentLockedReadAndOriginalActor() {
        var currentJdbc=spy(jdbc);
        var current=new RuntimeManagementService(control,instances,operations,mock(ExecutorDao.class),mock(PresenceManager.class),mock(AgentDao.class),executorService,mock(ProviderBindingPolicy.class),currentJdbc);
        jdbc.update("INSERT INTO executor VALUES (1,7,21,0)");
        try { AutoWonderContext.get().setUserId(99L);current.delete(actor,21L); } finally { AutoWonderContext.destroy(); }
        verify(instances,never()).findById(anyLong(),anyLong());
        var statements=org.mockito.ArgumentCaptor.forClass(String.class);
        verify(currentJdbc).queryForList(statements.capture(),eq(Long.class),eq(7L),eq(21L));
        assertTrue(statements.getValue().contains("FOR UPDATE"));assertFalse(statements.getValue().contains("LIMIT"));assertFalse(statements.getValue().contains("management_mode"));
        verify(executorService).delete(1L,7L,99L);
    }
    @Test void failedCascadeRollsBackChildrenWithoutClosingAnySession() {
        jdbc.update("INSERT INTO executor VALUES (1,7,21,0),(2,7,21,0)");
        var dao=mock(ExecutorDao.class);var presence=mock(PresenceManager.class);
        when(dao.findById(anyLong())).thenAnswer(call->{var executor=new ExecutorDO();executor.setId(call.getArgument(0,Long.class));executor.setTenantId(7L);executor.setAgentId(8L);return executor;});
        when(dao.softDelete(anyLong(),eq(7L),eq(99L))).thenAnswer(call->{long id=call.getArgument(0,Long.class);if(id==2)throw new IllegalStateException("second delete failed");return jdbc.update("UPDATE executor SET is_deleted=1 WHERE id=?",id);});
        var rawExecutor=new ExecutorService(dao,null,null,presence,null,null);
        var executorProxy=new org.springframework.aop.framework.ProxyFactory(rawExecutor);executorProxy.setProxyTargetClass(true);
        var advice=new org.springframework.transaction.interceptor.TransactionInterceptor(new org.springframework.jdbc.datasource.DataSourceTransactionManager(jdbc.getDataSource()),new org.springframework.transaction.annotation.AnnotationTransactionAttributeSource());
        executorProxy.addAdvice(advice);
        var current=new RuntimeManagementService(control,instances,operations,dao,presence,mock(AgentDao.class),(ExecutorService)executorProxy.getProxy(),null,jdbc);
        var proxy=new org.springframework.aop.framework.ProxyFactory(current);proxy.setProxyTargetClass(true);proxy.addAdvice(advice);
        try {AutoWonderContext.get().setUserId(99L);assertThrows(IllegalStateException.class,()->((RuntimeManagementService)proxy.getProxy()).delete(actor,21));}finally{AutoWonderContext.destroy();}
        assertEquals(2,jdbc.queryForObject("SELECT COUNT(*) FROM executor WHERE is_deleted=0",Integer.class));
        verify(presence,never()).unregister(anyLong(),anyLong());assertEquals("REGISTERED",row.getLifecycleState());
    }
    @Test void failedChildDeletionDoesNotPublishDeletedInstance() {
        jdbc.update("INSERT INTO executor VALUES (1,7,21,0)");doThrow(new IllegalStateException("delete failed")).when(executorService).delete(1L,7L,99L);
        assertThrows(IllegalStateException.class,()->delete(actor));assertEquals("REGISTERED",row.getLifecycleState());assertNotNull(row.getCredentialRef());verify(instances,never()).updateState(any(),anyLong(),anyLong());
    }
    @Test void cascadeRetainsRevisionAdvancedByChildDeletion() {
        jdbc.update("INSERT INTO executor VALUES (1,7,21,0)");
        var updated=new RuntimeInstanceDO();
        org.springframework.beans.BeanUtils.copyProperties(row,updated);
        updated.setDesiredRevision(1L);
        when(instances.lockById(7L,21L)).thenReturn(row,updated);
        delete(actor);
        verify(instances).updateState(updated,0L,1L);
        assertEquals("DELETED",updated.getLifecycleState());assertEquals(1L,updated.getDesiredRevision());
    }
    @Test void bindingCreationRejectsDeletionCommittedBeforeItsRowLock() {
        for(String definition:List.of("agent_id BIGINT","name VARCHAR","client_kind VARCHAR","runtime_binding_request_id VARCHAR","runtime_binding_request_sha256 VARCHAR"))jdbc.execute("ALTER TABLE executor ADD "+definition);
        var snapshot=new RuntimeInstanceDO();snapshot.setId(21L);snapshot.setTenantId(7L);snapshot.setWorkspaceAuthorization("42");snapshot.setLifecycleState("REGISTERED");
        when(instances.findById(7L,21L)).thenReturn(snapshot);row.setLifecycleState("DELETED");
        var agents=mock(AgentDao.class);var agent=new com.aliyun.autowonder.agent.AgentDO();agent.setId(9L);agent.setTenantId(7L);when(agents.findById(9L)).thenReturn(agent);
        var providers=mock(ProviderBindingPolicy.class);
        var current=new RuntimeManagementService(control,instances,operations,mock(ExecutorDao.class),mock(PresenceManager.class),agents,executorService,providers,jdbc);
        var config=new com.aliyun.autowonder.executor.dto.CreateExecutorRequest();config.setName("native");config.setClientKind("QODER_CLI");
        assertThrows(SecurityException.class,()->current.createBinding(actor,21L,3L,new RuntimeManagementService.CreateBinding("create",9L,config)));
        verifyNoInteractions(executorService,providers);
    }
    @Test void wrongTenantAndWorkspaceCannotDelete() {
        assertThrows(SecurityException.class,()->delete(new RuntimeInstanceService.AuthenticatedPrincipal(8,42)));
        assertThrows(SecurityException.class,()->delete(new RuntimeInstanceService.AuthenticatedPrincipal(7,43)));
        verifyNoInteractions(executorService,operations);verify(instances,never()).updateState(any(),anyLong(),anyLong());
    }
    @Test void deletionIsIdempotentOnlyInOriginalWorkspace() {
        delete(actor);delete(actor);verify(instances,times(1)).updateState(any(),anyLong(),anyLong());
        assertThrows(SecurityException.class,()->delete(new RuntimeInstanceService.AuthenticatedPrincipal(8,42)));
        assertThrows(SecurityException.class,()->delete(new RuntimeInstanceService.AuthenticatedPrincipal(7,43)));
    }
    @Test void controllerKeepsExistingAdminAccessAndDeleteRoute() throws Exception {
        var method=RuntimeInstanceController.class.getMethod("delete",String.class);
        assertEquals(List.of("/{id}"),List.of(method.getAnnotation(org.springframework.web.bind.annotation.DeleteMapping.class).value()));
        assertEquals(com.aliyun.autowonder.access.WorkspaceAccessLevel.ADMIN,RuntimeInstanceController.class.getAnnotation(com.aliyun.autowonder.access.RequireWorkspaceAccess.class).value());
        var mocked=mock(RuntimeManagementService.class);var controller=new RuntimeInstanceController(control,mock(RuntimeInstanceOperationService.class));org.springframework.test.util.ReflectionTestUtils.setField(controller,"management",mocked);
        try { AutoWonderContext.get().setCurrentWorkspaceId(7L);AutoWonderContext.get().setUserId(99L);
            var result=(com.aliyun.autowonder.common.result.Result<?>)controller.delete("21");assertNull(result.getData());verify(mocked).delete(new RuntimeInstanceService.AuthenticatedPrincipal(7,7),21L);
        } finally { AutoWonderContext.destroy(); }
    }
    @Test void deletedInstanceIsNotAddressableByActorOrMachine() {
        row.setLifecycleState("DELETED");assertThrows(SecurityException.class,()->control.require(auth,false));assertThrows(SecurityException.class,()->management.require(actor,21));
    }
    @Test void mapperFiltersDeletedBeforeLimitButRetainsInstallationTombstone() throws Exception {
        var configuration=new org.apache.ibatis.session.Configuration();
        try(var in=getClass().getResourceAsStream("/mapping/RuntimeInstanceDao.xml")) { new org.apache.ibatis.builder.xml.XMLMapperBuilder(in,configuration,"mapping/RuntimeInstanceDao.xml",configuration.getSqlFragments()).parse(); }
        var params=Map.<String,Object>of("tenantId",7L,"afterId",0L,"limit",100,"installationId","kept-installation");
        var mapped=configuration.getMappedStatement(RuntimeInstanceDao.class.getName()+".listByTenant").getBoundSql(params);
        String sql=mapped.getSql().replaceAll("\\s+"," ");assertTrue(sql.contains("DELETED"));assertTrue(sql.indexOf("DELETED")<sql.indexOf("LIMIT"));assertTrue(sql.contains("workspace_id=?"));
        assertFalse(configuration.getMappedStatement(RuntimeInstanceDao.class.getName()+".findByInstallation").getBoundSql(params).getSql().contains("DELETED"));
    }
}
