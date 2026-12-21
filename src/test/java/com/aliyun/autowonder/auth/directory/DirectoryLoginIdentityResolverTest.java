package com.aliyun.autowonder.auth.directory;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.aliyun.autowonder.auth.federation.*;

import org.junit.jupiter.api.Test;

class DirectoryLoginIdentityResolverTest {
    @Test
    void resolvesOnlyConnectionTenantAndStableSubjectEvenWhenDirectoryPaused() {
        var sources = mock(DirectorySourceDao.class);
        var writes = mock(DirectoryWriteDao.class);
        var lifecycle = mock(DirectoryLifecycleService.class);
        var connection = new FederationConnectionDO();
        connection.setId(7L);
        connection.setProtocol("DINGTALK");
        var source = new DirectorySourceDO();
        source.setId(99L);
        source.setConnectionId(7L);
        source.setSourceType("DINGTALK");
        source.setTenantScope("corp-a");
        source.setEnabled(0);
        when(sources.findByConnectionId(7L)).thenReturn(source);
        var link = new DirectoryUserLinkDO();
        link.setUserId(500L);
        link.setStatus("ACTIVE");
        when(writes.link(99L, "employee-1")).thenReturn(link);
        var resolver = new DirectoryLoginIdentityResolver(sources, writes, lifecycle);
        assertEquals(
                500L,
                resolver.resolve(
                        new ExternalIdentity(
                                7L, "corp-a", "employee-1", "Same Name", "same@example.test"),
                        connection));
        assertNull(
                resolver.resolve(
                        new ExternalIdentity(
                                7L, "corp-a", "different", "Same Name", "same@example.test"),
                        connection));
        assertThrows(
                RuntimeException.class,
                () ->
                        resolver.resolve(
                                new ExternalIdentity(7L, "corp-b", "employee-1", null, null),
                                connection));
        when(lifecycle.isSuspended(500L)).thenReturn(true);
        assertThrows(
                RuntimeException.class,
                () ->
                        resolver.resolve(
                                new ExternalIdentity(7L, "corp-a", "employee-1", null, null),
                                connection));
    }

    @Test
    void normalizesAdBinaryGuidWithoutChangingIdentityBits() {
        assertEquals(
                "MyIRAFVEd2aImaq7zN3u_w",
                DirectoryLoginIdentityResolver.loginSubject(
                        "AD", "00112233-4455-6677-8899-aabbccddeeff"));
        assertEquals(
                "00112233-4455-6677-8899-aabbccddeeff",
                DirectoryLoginIdentityResolver.directoryId("AD", "MyIRAFVEd2aImaq7zN3u_w"));
    }
}
