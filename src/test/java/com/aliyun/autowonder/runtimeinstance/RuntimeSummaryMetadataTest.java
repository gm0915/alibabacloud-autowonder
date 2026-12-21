package com.aliyun.autowonder.runtimeinstance;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import java.util.*;
import com.aliyun.autowonder.websocket.PresenceManager;

class RuntimeSummaryMetadataTest {
    final JdbcTemplate jdbc=mock(JdbcTemplate.class);
    final RuntimeInstanceDao instances=mock(RuntimeInstanceDao.class);
    final com.aliyun.autowonder.security.crypto.SecretCrypto keys=mock(com.aliyun.autowonder.security.crypto.SecretCrypto.class);
    final RuntimeCredentialService credentials=new RuntimeCredentialService(java.time.Clock.systemUTC());
    final RuntimeInstanceService control=new RuntimeInstanceService(instances,mock(com.aliyun.autowonder.executor.ExecutorDao.class),credentials,keys,mock(com.aliyun.autowonder.executor.TokenService.class),new ManagedCompatibilityGate(true,()->true,Set.of("v1")),mock(PresenceManager.class),mock(RuntimeReleaseController.class));
    final RuntimeManagementService service=new RuntimeManagementService(control,null,null,null,mock(PresenceManager.class),null,null,null,jdbc);
    RuntimeInstanceDO row(long id) {
        var row=new RuntimeInstanceDO();row.setId(id);row.setTenantId(1L);row.setInstallationId("test");
        row.setBootstrapManifest("{\"os\":\"darwin\"}");row.setResourceSummary("{\"machine\":{\"hostname\":\"test-mac.local\"},\"private\":\"secret-token\"}");
        return row;
    }
    @Test void summaryReturnsActualOsHostnameAndZeroCountWithoutPrivatePayloads() {
        var result=service.summary(row(9));
        assertEquals("macos",result.os());assertEquals("test-mac.local",result.hostname());assertEquals(0L,result.bindingCount());
        assertFalse(result.toString().contains("secret-token"));
        verify(jdbc).queryForObject(contains("is_deleted=0"),eq(Long.class),eq(1L),eq(9L));
    }
    @Test void listCountsAreBatchedAndNotLimitedByBindingPageSize() {
        when(jdbc.queryForList(anyString(),eq(1L),eq(9L),eq(10L))).thenReturn(List.of(Map.of("runtime_instance_id",9L,"binding_count",157L)));
        var values=service.summaries(List.of(row(9),row(10)));
        assertEquals(157L,values.get(0).bindingCount());assertEquals(0L,values.get(1).bindingCount());
        verify(jdbc,times(1)).queryForList(contains("GROUP BY runtime_instance_id"),eq(1L),eq(9L),eq(10L));
        verify(jdbc,never()).queryForObject(anyString(),eq(Long.class),any(Object[].class));
    }
    @Test void invalidMetadataIsUnavailableAndMixedTenantsCannotBeCounted() {
        var first=row(9);first.setResourceSummary("{\"machine\":{\"hostname\":\"<script>\"}}");first.setBootstrapManifest("{}");
        assertNull(service.summary(first).hostname());assertNull(service.summary(first).os());
        var second=row(10);second.setTenantId(2L);clearInvocations(jdbc);
        assertThrows(SecurityException.class,()->service.summaries(List.of(first,second)));verifyNoInteractions(jdbc);
    }
    @Test void listQueryCarriesEncryptedCredentialForBoundedServerSideObservation() throws Exception {
        var configuration = new org.apache.ibatis.session.Configuration();
        try (var input = getClass().getResourceAsStream("/mapping/RuntimeInstanceDao.xml")) {
            assertNotNull(input);
            new org.apache.ibatis.builder.xml.XMLMapperBuilder(input, configuration, "RuntimeInstanceDao.xml", configuration.getSqlFragments()).parse();
        }
        var statement = configuration.getMappedStatement(RuntimeInstanceDao.class.getName()+".listByTenant");
        String sql=statement.getBoundSql(Map.of("tenantId",1L,"afterId",0L,"limit",100)).getSql();
        assertTrue(sql.contains("JSON_EXTRACT(bootstrap_manifest, '$.os')"));
        assertTrue(sql.contains("AS target_os"));
        assertFalse(sql.contains("JSON_OBJECT"));
        assertTrue(sql.contains("workspace_id=?"));assertTrue(sql.contains("LIMIT ?"));
        assertTrue(sql.contains("credential_ref"));assertFalse(sql.contains("$.state.exchanged"));
        assertTrue(statement.getResultMaps().getFirst().getResultMappings().stream().anyMatch(m->"targetOs".equals(m.getProperty()) && "target_os".equals(m.getColumn())));
    }
    @Test void operatingSystemCanUseReportedMachineOrSelectedBootstrapTarget() {
        var value=row(9);value.setBootstrapManifest(null);
        value.setTargetOs("darwin");assertEquals("macos",service.summary(value).os());value.setTargetOs(null);
        value.setResourceSummary("{\"machine\":{\"os\":\"darwin\"}}");assertEquals("macos",service.summary(value).os());
        value.setResourceSummary("{\"bootstrapOs\":\"windows\"}");assertEquals("windows",service.summary(value).os());
        value.setResourceSummary("{\"bootstrapOs\":\"invalid\"}");assertNull(service.summary(value).os());
    }
    @Test void registrationExchangeSurvivesNoHeartbeatAndDoesNotExposeCredentialState() throws Exception {
        var value=row(9);value.setLifecycleState("REGISTERED");value.setObservedRelease(null);value.setObservedRevision(0L);
        value.setCredentialRef("encrypted-key-center-reference");
        var state=credentials.exchanged(credentials.create());
        String privateJson=new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(new RuntimeInstanceService.Credentials(state,"request"));
        when(keys.decrypt("encrypted-key-center-reference")).thenReturn(privateJson);
        var summary=service.summary(value);assertTrue(summary.registrationExchanged());
        String wire=new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(summary);
        assertFalse(wire.contains(state.manager()));assertFalse(wire.contains("credentialRef"));assertFalse(wire.contains("encrypted-key-center-reference"));
        value.setWorkspaceAuthorization("1");when(instances.listByTenant(1L,0L,100)).thenReturn(List.of(value));
        var listed=control.list(new RuntimeInstanceService.AuthenticatedPrincipal(1,1),0);
        assertNull(listed.getFirst().getCredentialRef());assertTrue(service.summaries(listed).getFirst().registrationExchanged());
        verify(keys,times(2)).decrypt("encrypted-key-center-reference");
        value.setCredentialRef(null);value.setRegistrationExchanged(true);assertTrue(service.summaries(List.of(value)).getFirst().registrationExchanged());
        value.setRegistrationExchanged(false);assertFalse(service.summary(value).registrationExchanged());
        value.setRegistrationExchanged(null);assertNull(service.summary(value).registrationExchanged());
    }

    @Test void encryptedInitialAndUnavailableStatesAreDistinguished() throws Exception {
        var value=row(9);value.setCredentialRef("encrypted-initial");
        when(keys.decrypt("encrypted-initial")).thenReturn(new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(new RuntimeInstanceService.Credentials(credentials.create(),null)));
        assertFalse(service.summary(value).registrationExchanged());
        when(keys.decrypt("encrypted-initial")).thenThrow(new IllegalStateException("private key center error"));
        assertNull(service.summary(value).registrationExchanged());
        value.setCredentialRef("malformed");when(keys.decrypt("malformed")).thenReturn("{}");
        assertNull(service.summary(value).registrationExchanged());
    }
}
