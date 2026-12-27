package com.aliyun.autowonder.runtimeinstance;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import com.aliyun.autowonder.executor.TokenService;
import com.aliyun.autowonder.common.error.BizException;
import com.aliyun.autowonder.common.i18n.SystemMessages;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import java.util.*;
class RuntimeReinstallationReconcilerTest {
    @Test void unfinishedOwnersBlockTokenRotationAndTheBusyMessageIsBilingual() {
        var jdbc=mock(JdbcTemplate.class);var tokens=mock(TokenService.class);var row=row();
        when(jdbc.queryForList(contains("FROM executor"),eq(Long.class),eq(7L),eq(21L))).thenReturn(List.of(30L));
        when(jdbc.queryForList(contains("FROM dispatch"),eq(Long.class),eq(7L),eq(30L))).thenReturn(List.of(40L));
        var ex=assertThrows(BizException.class,()->new RuntimeReinstallationReconciler(jdbc,tokens).replaceIdleInstallation(row,"new-install"));
        verifyNoInteractions(tokens);assertEquals("old-install",row.getInstallationId());
        assertEquals("原安装仍有未结束的执行，请先结束这些执行后再初始化连接。",SystemMessages.render(ex.getMessageKey(),ex.getMessageArgs(),ex.getMessage(),Locale.SIMPLIFIED_CHINESE));
        assertEquals("The previous installation still owns unfinished executions. Finish them before initializing the connection.",SystemMessages.render(ex.getMessageKey(),ex.getMessageArgs(),ex.getMessage(),Locale.US));
        assertEquals("reinstallation blocked by unfinished execution ownership",ex.getMessage());
    }
    @Test void idleReplacementFencesThePreviousInstallationAndStartsANewBootRevisionDomain() {
        var jdbc=mock(JdbcTemplate.class);var tokens=mock(TokenService.class);var row=row();
        when(jdbc.queryForList(contains("FROM executor"),eq(Long.class),eq(7L),eq(21L))).thenReturn(List.of(30L));
        when(tokens.issue(30)).thenReturn(new TokenService.IssuedToken("private-fixture","new-ref"));
        when(jdbc.update(contains("UPDATE executor"),eq("new-ref"),eq(7L),eq(21L),eq(30L))).thenReturn(1);
        when(jdbc.update(contains("UPDATE runtime_instance SET"),eq("new-install"),eq(7L),eq(21L),eq("old-install"),eq(9L),eq(4L))).thenReturn(1);
        when(jdbc.queryForObject(anyString(),eq(Long.class),eq(7L),eq(21L))).thenReturn(123L);
        new RuntimeReinstallationReconciler(jdbc,tokens).replaceIdleInstallation(row,"new-install");
        assertEquals("new-install",row.getInstallationId());assertEquals(10,row.getManagerEpoch());assertEquals(5,row.getDesiredRevision());assertEquals(0,row.getCommitRevision());assertEquals(0,row.getObservedRevision());assertNull(row.getActiveOperationId());
        assertTrue(row.getCapabilities().contains("123"));verify(tokens).issue(30);
    }
    private RuntimeInstanceDO row() {var row=new RuntimeInstanceDO();row.setId(21L);row.setTenantId(7L);row.setInstallationId("old-install");row.setManagerEpoch(9L);row.setDesiredRevision(4L);row.setObservedRevision(4L);row.setCommitRevision(2L);return row;}
}
