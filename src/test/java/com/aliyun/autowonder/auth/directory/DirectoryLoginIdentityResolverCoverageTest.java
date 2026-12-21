package com.aliyun.autowonder.auth.directory;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.aliyun.autowonder.auth.federation.ExternalIdentity;
import com.aliyun.autowonder.auth.federation.FederationConnectionDO;
import com.aliyun.autowonder.common.error.BizException;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionStatus;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

class DirectoryLoginIdentityResolverCoverageTest {
    private final DirectorySourceDao sources = mock(DirectorySourceDao.class);
    private final DirectoryWriteDao writes = mock(DirectoryWriteDao.class);
    private final DirectoryLifecycleService lifecycle = mock(DirectoryLifecycleService.class);
    private final DirectoryLoginSubjectService policies = mock(DirectoryLoginSubjectService.class);
    private final DirectoryLoginSubjectDao subjectDao = mock(DirectoryLoginSubjectDao.class);
    private final DirectoryLoginIdentityResolver resolver =
            new DirectoryLoginIdentityResolver(sources, writes, lifecycle);

    @Test
    void resolveRejectsMissingIdentityConnectionOrForeignProvider() {
        var connection = connection("OIDC", "https://idp");
        assertBizCode("36006", () -> resolver.resolve(null, connection));
        assertBizCode(
                "36006",
                () -> resolver.resolve(identity("https://idp", "sub"), null));
        assertBizCode(
                "36006",
                () ->
                        resolver.resolve(
                                new ExternalIdentity(8L, "https://idp", "sub", null, null),
                                connection));
    }

    @Test
    void resolveReturnsNullWhenNoSourceIsLinkedToConnection() {
        var connection = connection("OIDC", "https://idp");
        when(sources.findByConnectionId(7L)).thenReturn(null);
        assertNull(resolver.resolve(identity("https://idp", "sub"), connection));
    }

    @Test
    void resolveNativeValidatesTypeTenantAndLinkWhenPoliciesAreAbsent() {
        var source = source("DINGTALK", "corp-a");
        var connection = connection("DINGTALK", "corp-a");
        when(sources.findByConnectionId(7L)).thenReturn(source);
        var link = new DirectoryUserLinkDO();
        link.setUserId(500L);
        when(writes.link(99L, "employee-1")).thenReturn(link);
        assertEquals(
                500L,
                resolver.resolve(
                        new ExternalIdentity(7L, "corp-a", "employee-1", null, null), connection));

        assertBizCode(
                "36002",
                () ->
                        resolver.resolve(
                                new ExternalIdentity(7L, "other-tenant", "employee-1", null, null),
                                connection));
        var foreign = connection("OIDC", "corp-a");
        assertBizCode(
                "36002",
                () ->
                        resolver.resolve(
                                new ExternalIdentity(7L, "corp-a", "employee-1", null, null),
                                foreign));
    }

    @Test
    void resolveRejectsMissingPolicyAndIssuerMismatch() {
        var source = source("SCIM", "tenant");
        var connection = connection("OIDC", "https://idp");
        when(sources.findByConnectionId(7L)).thenReturn(source);
        ReflectionTestUtils.setField(resolver, "subjectPolicies", policies);
        ReflectionTestUtils.setField(resolver, "subjects", subjectDao);
        when(policies.policy(source, connection)).thenReturn(null);
        assertBizCode(
                "36002", () -> resolver.resolve(identity("https://idp", "sub"), connection));

        when(policies.policy(source, connection))
                .thenReturn(policy("https://other", false));
        assertBizCode(
                "36002", () -> resolver.resolve(identity("https://idp", "sub"), connection));
    }

    @Test
    void resolveRejectsStoredSubjectBelongingToAnotherSourceIssuerOrSubject() {
        var source = source("SCIM", "tenant");
        var connection = connection("OIDC", "https://idp");
        when(sources.findByConnectionId(7L)).thenReturn(source);
        ReflectionTestUtils.setField(resolver, "subjectPolicies", policies);
        ReflectionTestUtils.setField(resolver, "subjects", subjectDao);
        when(policies.policy(source, connection)).thenReturn(policy("https://idp", false));
        for (int mismatch = 0; mismatch < 3; mismatch++) {
            var stored = storedSubject();
            if (mismatch == 0) stored.setSourceId(100L);
            if (mismatch == 1) stored.setIssuer("https://other");
            if (mismatch == 2) stored.setSubject("other");
            when(subjectDao.identity(eq(7L), anyString(), anyString())).thenReturn(stored);
            assertBizCode(
                    "36006",
                    () -> resolver.resolve(identity("https://idp", "sub"), connection),
                    "mismatch " + mismatch);
        }
    }

    @Test
    void resolveRequiresActiveLinkAndUnsuspendedAccountForStoredSubject() {
        var source = source("SCIM", "tenant");
        var connection = connection("OIDC", "https://idp");
        when(sources.findByConnectionId(7L)).thenReturn(source);
        ReflectionTestUtils.setField(resolver, "subjectPolicies", policies);
        ReflectionTestUtils.setField(resolver, "subjects", subjectDao);
        when(policies.policy(source, connection)).thenReturn(policy("https://idp", false));
        when(subjectDao.identity(eq(7L), anyString(), anyString())).thenReturn(storedSubject());

        when(writes.link(99L, "u1")).thenReturn(null);
        assertBizCode(
                "36007", () -> resolver.resolve(identity("https://idp", "sub"), connection));

        var link = new DirectoryUserLinkDO();
        link.setUserId(55L);
        when(writes.link(99L, "u1")).thenReturn(link);
        when(lifecycle.isSuspended(55L)).thenReturn(true);
        assertBizCode(
                "36007", () -> resolver.resolve(identity("https://idp", "sub"), connection));

        when(lifecycle.isSuspended(55L)).thenReturn(false);
        assertEquals(55L, resolver.resolve(identity("https://idp", "sub"), connection));
    }

    @Test
    void resolveFallsBackToNativeForNativePolicyAndHandlesCounts() {
        var source = source("SCIM", "tenant");
        var connection = connection("OIDC", "https://idp");
        when(sources.findByConnectionId(7L)).thenReturn(source);
        ReflectionTestUtils.setField(resolver, "subjectPolicies", policies);
        ReflectionTestUtils.setField(resolver, "subjects", subjectDao);
        when(policies.policy(source, connection)).thenReturn(policy("https://idp", false));
        when(subjectDao.identity(eq(7L), anyString(), anyString())).thenReturn(null);
        when(subjectDao.count(99L)).thenReturn(2L);
        when(subjectDao.managed(99L)).thenReturn(2L);
        // All managed users already have evidence, so an unknown subject is not an error.
        assertNull(resolver.resolve(identity("https://idp", "unknown"), connection));
        when(subjectDao.managed(99L)).thenReturn(1L);
        assertBizCode(
                "36002", () -> resolver.resolve(identity("https://idp", "unknown"), connection));

        var ad = source("AD", "ldap://ad");
        var adConnection = connection("AD", "ldap://ad");
        when(sources.findByConnectionId(7L)).thenReturn(ad);
        when(policies.policy(ad, adConnection)).thenReturn(policy("ldap://ad", true));
        when(subjectDao.identity(eq(7L), anyString(), anyString())).thenReturn(null);
        var link = new DirectoryUserLinkDO();
        link.setUserId(77L);
        when(writes.link(99L, "00112233-4455-6677-8899-aabbccddeeff")).thenReturn(link);
        assertEquals(
                77L,
                resolver.resolve(
                        new ExternalIdentity(7L, "ldap://ad", "MyIRAFVEd2aImaq7zN3u_w", null, null),
                        adConnection));
        verify(writes).link(99L, "00112233-4455-6677-8899-aabbccddeeff");
    }

    @Test
    void resolveNativeChecksTenantAndDisabledObjects() {
        var source = source("DINGTALK", "corp-source");
        var connection = connection("DINGTALK", "corp-a");
        when(sources.findByConnectionId(7L)).thenReturn(source);
        ReflectionTestUtils.setField(resolver, "subjectPolicies", policies);
        ReflectionTestUtils.setField(resolver, "subjects", subjectDao);
        when(policies.policy(source, connection)).thenReturn(policy("corp-a", true));
        when(subjectDao.identity(eq(7L), anyString(), anyString())).thenReturn(null);
        when(writes.link(99L, "emp")).thenReturn(null);

        // Tenant mismatch in native fallback is a configuration error.
        assertBizCode(
                "36002",
                () ->
                        resolver.resolve(
                                new ExternalIdentity(7L, "corp-a", "emp", null, null), connection));

        source.setTenantScope("corp-a");
        when(writes.object(99L, "USER", "emp")).thenReturn(null);
        assertNull(
                resolver.resolve(
                        new ExternalIdentity(7L, "corp-a", "emp", null, null), connection));

        var active = new DirectoryObjectDO();
        active.setActive(1);
        when(writes.object(99L, "USER", "emp")).thenReturn(active);
        assertNull(
                resolver.resolve(
                        new ExternalIdentity(7L, "corp-a", "emp", null, null), connection));

        var disabled = new DirectoryObjectDO();
        disabled.setActive(0);
        when(writes.object(99L, "USER", "emp")).thenReturn(disabled);
        assertBizCode(
                "36007",
                () ->
                        resolver.resolve(
                                new ExternalIdentity(7L, "corp-a", "emp", null, null), connection));
    }

    @Test
    void resolveNativeRejectsTypeMismatchAndSuspendedLinkedUser() {
        var source = source("SCIM", "tenant");
        var connection = connection("OIDC", "https://idp");
        when(sources.findByConnectionId(7L)).thenReturn(source);
        ReflectionTestUtils.setField(resolver, "subjectPolicies", policies);
        ReflectionTestUtils.setField(resolver, "subjects", subjectDao);
        when(policies.policy(source, connection)).thenReturn(policy("https://idp", true));
        when(subjectDao.identity(eq(7L), anyString(), anyString())).thenReturn(null);
        assertBizCode(
                "36002",
                () -> resolver.resolve(identity("https://idp", "unknown"), connection));

        var ad = source("AD", "ldap://ad");
        var adConnection = connection("AD", "ldap://ad");
        when(sources.findByConnectionId(7L)).thenReturn(ad);
        when(policies.policy(ad, adConnection)).thenReturn(policy("ldap://ad", true));
        when(subjectDao.identity(eq(7L), anyString(), anyString())).thenReturn(null);
        var link = new DirectoryUserLinkDO();
        link.setUserId(42L);
        when(writes.link(99L, "00112233-4455-6677-8899-aabbccddeeff")).thenReturn(link);
        when(lifecycle.isSuspended(42L)).thenReturn(true);
        assertBizCode(
                "36007",
                () ->
                        resolver.resolve(
                                new ExternalIdentity(
                                        7L, "ldap://ad", "MyIRAFVEd2aImaq7zN3u_w", null, null),
                                adConnection));
        when(lifecycle.isSuspended(42L)).thenReturn(false);
        assertEquals(
                42L,
                resolver.resolve(
                        new ExternalIdentity(7L, "ldap://ad", "MyIRAFVEd2aImaq7zN3u_w", null, null),
                        adConnection));
    }

    @Test
    void directoryIdAndLoginSubjectNormalizeAdGuidsAndRejectMalformedInput() {
        assertEquals("plain", DirectoryLoginIdentityResolver.directoryId("LDAP", "plain"));
        assertEquals(
                "plain", DirectoryLoginIdentityResolver.loginSubject("LDAP", "plain"));
        assertEquals(
                "00112233-4455-6677-8899-aabbccddeeff",
                DirectoryLoginIdentityResolver.directoryId("AD", "MyIRAFVEd2aImaq7zN3u_w"));
        assertEquals(
                "MyIRAFVEd2aImaq7zN3u_w",
                DirectoryLoginIdentityResolver.loginSubject(
                        "AD", "00112233-4455-6677-8899-aabbccddeeff"));
        assertBizCode("36006", () -> DirectoryLoginIdentityResolver.directoryId("AD", "!!!"));
        assertBizCode(
                "36006",
                () ->
                        DirectoryLoginIdentityResolver.directoryId(
                                "AD", java.util.Base64.getUrlEncoder().encodeToString(new byte[4])));
        assertBizCode(
                "36006", () -> DirectoryLoginIdentityResolver.loginSubject("AD", "not-a-uuid"));
    }

    @Test
    void inSourceTransactionRunsDirectlyWhenNoSourceAndLocksInsideTransactionOtherwise() {
        var connection = connection("OIDC", "https://idp");
        when(sources.findByConnectionId(7L)).thenReturn(null);
        AtomicInteger direct = new AtomicInteger();
        Supplier<String> action =
                () -> {
                    direct.incrementAndGet();
                    return "direct";
                };
        assertEquals("direct", resolver.inSourceTransaction(connection, action));
        assertEquals(1, direct.get());
        verifyNoInteractions(writes);

        var source = source("SCIM", "tenant");
        when(sources.findByConnectionId(7L)).thenReturn(source);
        var manager = mock(PlatformTransactionManager.class);
        var status = mock(TransactionStatus.class);
        when(manager.getTransaction(any())).thenReturn(status);
        ReflectionTestUtils.setField(resolver, "transactionManager", manager);
        List<String> order = new ArrayList<>();
        when(writes.lockSource(99L))
                .thenAnswer(
                        inv -> {
                            order.add("lock");
                            return source;
                        });
        assertEquals(
                "result",
                resolver.inSourceTransaction(
                        connection,
                        () -> {
                            order.add("action");
                            return "result";
                        }));
        assertEquals(List.of("lock", "action"), order);
        verify(manager).commit(status);
        verify(manager, never()).rollback(any());
    }

    @Test
    void inSourceTransactionRollsBackOnFailure() {
        var connection = connection("OIDC", "https://idp");
        var source = source("SCIM", "tenant");
        when(sources.findByConnectionId(7L)).thenReturn(source);
        var manager = mock(PlatformTransactionManager.class);
        var status = mock(TransactionStatus.class);
        when(manager.getTransaction(any())).thenReturn(status);
        ReflectionTestUtils.setField(resolver, "transactionManager", manager);
        assertThrows(
                IllegalStateException.class,
                () ->
                        resolver.inSourceTransaction(
                                connection,
                                () -> {
                                    throw new IllegalStateException("boom");
                                }));
        verify(manager).rollback(status);
        verify(manager, never()).commit(any());
    }

    private static void assertBizCode(String code, Executable action) {
        assertBizCode(code, action, "");
    }

    private static void assertBizCode(String code, Executable action, String message) {
        BizException failure = assertThrows(BizException.class, action, message);
        assertEquals(code, failure.getCode(), message);
    }

    private static ExternalIdentity identity(String issuer, String subject) {
        return new ExternalIdentity(7L, issuer, subject, null, null);
    }

    private static DirectorySourceDO source(String type, String tenant) {
        var source = new DirectorySourceDO();
        source.setId(99L);
        source.setConnectionId(7L);
        source.setSourceType(type);
        source.setTenantScope(tenant);
        return source;
    }

    private static FederationConnectionDO connection(String protocol, String issuer) {
        var connection = new FederationConnectionDO();
        connection.setId(7L);
        connection.setProtocol(protocol);
        connection.setIssuer(issuer);
        return connection;
    }

    private static DirectoryLoginSubjectService.Policy policy(
            String issuer, boolean nativeIdentity) {
        return new DirectoryLoginSubjectService.Policy(
                7L, issuer, "externalId", "NONE", nativeIdentity);
    }

    private static DirectoryLoginSubjectDO storedSubject() {
        var stored = new DirectoryLoginSubjectDO();
        stored.setSourceId(99L);
        stored.setConnectionId(7L);
        stored.setIssuer("https://idp");
        stored.setSubject("sub");
        stored.setUserExternalId("u1");
        return stored;
    }
}
