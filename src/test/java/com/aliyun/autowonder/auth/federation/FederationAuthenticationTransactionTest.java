package com.aliyun.autowonder.auth.federation;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.aliyun.autowonder.auth.federation.dto.SsoBindRequest;
import com.aliyun.autowonder.auth.session.AuthMethod;
import com.aliyun.autowonder.auth.session.SessionIssuanceService;
import com.aliyun.autowonder.branding.PlatformBrandingService;
import com.aliyun.autowonder.common.crypto.PasswordEncoderUtil;
import com.aliyun.autowonder.common.error.BizException;
import com.aliyun.autowonder.user.UserDO;
import com.aliyun.autowonder.user.UserDao;
import com.aliyun.autowonder.user.dto.LoginResponse;

import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.concurrent.*;
import java.util.function.Supplier;

/** Uses real row locks to exercise the compare-to-final-write configuration rotation window. */
class FederationAuthenticationTransactionTest {
    private JdbcTemplate jdbc;
    private DataSourceTransactionManager manager;
    private PlatformAuthConfigService configuration;
    private FederationAuthenticationTransaction transaction;
    private FederationRegistryService registry;
    private FederationStateStore states;
    private UserDao users;
    private SessionIssuanceService sessions;
    private UserDO user;

    @BeforeEach
    void setup() {
        JdbcDataSource source = new JdbcDataSource();
        source.setURL(
                "jdbc:h2:mem:auth-final-"
                        + java.util.UUID.randomUUID()
                        + ";MODE=MySQL;DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=4000");
        jdbc = new JdbcTemplate(source);
        manager = new DataSourceTransactionManager(source);
        jdbc.execute("CREATE TABLE login_configuration(id INT PRIMARY KEY)");
        jdbc.execute("INSERT INTO login_configuration VALUES(1)");
        jdbc.execute("CREATE TABLE source_version(id INT PRIMARY KEY, version BIGINT)");
        jdbc.execute("INSERT INTO source_version VALUES(7,1)");
        configuration = mock(PlatformAuthConfigService.class);
        doAnswer(
                        invocation -> {
                            assertTrue(
                                    org.springframework.transaction.support
                                            .TransactionSynchronizationManager
                                            .isActualTransactionActive());
                            jdbc.queryForObject(
                                    "SELECT id FROM login_configuration WHERE id=1 FOR UPDATE",
                                    Integer.class);
                            return null;
                        })
                .when(configuration)
                .lockLoginConfiguration();
        transaction = new FederationAuthenticationTransaction(manager, configuration);
        registry = mock(FederationRegistryService.class);
        when(registry.requireEnabledConnectionState(7L)).thenAnswer(invocation -> connection());
        states = mock(FederationStateStore.class);
        users = mock(UserDao.class);
        sessions = mock(SessionIssuanceService.class);
        user = new UserDO();
        user.setId(11L);
        user.setStatus(0);
        user.setPasswordHash(PasswordEncoderUtil.encode("secret"));
        when(users.lockById(11L)).thenReturn(user);
        when(users.findByUsername("alice")).thenReturn(user);
    }

    @Test
    void connectionRotationWaitsUntilTheAlreadyAuthorizedSessionIsIssued() throws Exception {
        FederationLoginService login = login();
        when(states.consumeTicket("ticket")).thenReturn(ticket(FederationTicket.Purpose.LOGIN));
        assertRotationWaits(
                () -> login.completeLogin("ticket"),
                barrier ->
                        when(sessions.issue(user, AuthMethod.SSO))
                                .thenAnswer(
                                        invocation -> {
                                            barrier.run();
                                            return new LoginResponse(
                                                    11L, "access", "refresh", null);
                                        }));
    }

    @Test
    void claimAndCredentialBindingKeepTheConfigurationLockUntilTheirFinalIdentityWrite()
            throws Exception {
        for (boolean password : new boolean[] {false, true}) {
            jdbc.update("UPDATE source_version SET version=1 WHERE id=7");
            FederatedIdentityDao identities = mock(FederatedIdentityDao.class);
            FederationConnectionDao connections = mock(FederationConnectionDao.class);
            when(connections.findById(7L)).thenAnswer(invocation -> connection());
            FederatedIdentityService service =
                    new FederatedIdentityService(
                            identities,
                            connections,
                            registry,
                            users,
                            states,
                            sessions,
                            mock(SsoIdentityAttributeSyncService.class));
            service.setAuthenticationTransaction(transaction);
            when(states.readTicket("binding")).thenReturn(ticket(FederationTicket.Purpose.BINDING));
            SsoBindRequest request = new SsoBindRequest();
            request.setTicket("binding");
            request.setUsername("alice");
            request.setPassword("secret");
            assertRotationWaits(
                    () ->
                            password
                                    ? service.bindWithCredentials(request)
                                    : service.claim(11L, "binding"),
                    barrier ->
                            doAnswer(
                                            invocation -> {
                                                barrier.run();
                                                return 1;
                                            })
                                    .when(identities)
                                    .insert(any()));
        }
    }

    @Test
    void rotationCommittedBeforeTheFinalTransactionRejectsTheOldTicket() {
        new TransactionTemplate(manager)
                .execute(
                        status -> {
                            configuration.lockLoginConfiguration();
                            jdbc.update("UPDATE source_version SET version=2 WHERE id=7");
                            return null;
                        });
        when(states.consumeTicket("ticket")).thenReturn(ticket(FederationTicket.Purpose.LOGIN));
        BizException rejected =
                assertThrows(BizException.class, () -> login().completeLogin("ticket"));
        assertEquals("36005", rejected.getCode());
        verifyNoInteractions(sessions);
        verify(users, never()).lockById(any());
    }

    private void assertRotationWaits(
            Supplier<?> authenticate, java.util.function.Consumer<Runnable> installBarrier)
            throws Exception {
        CountDownLatch finalWrite = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch writerStarted = new CountDownLatch(1);
        installBarrier.accept(
                () -> {
                    finalWrite.countDown();
                    await(release);
                });
        ExecutorService workers = Executors.newFixedThreadPool(2);
        try {
            Future<?> authenticated = workers.submit(authenticate::get);
            assertTrue(finalWrite.await(3, TimeUnit.SECONDS));
            Future<?> rotated =
                    workers.submit(
                            () ->
                                    new TransactionTemplate(manager)
                                            .execute(
                                                    status -> {
                                                        writerStarted.countDown();
                                                        configuration.lockLoginConfiguration();
                                                        jdbc.update(
                                                                "UPDATE source_version SET"
                                                                    + " version=2 WHERE id=7");
                                                        return null;
                                                    }));
            assertTrue(writerStarted.await(3, TimeUnit.SECONDS));
            assertThrows(TimeoutException.class, () -> rotated.get(150, TimeUnit.MILLISECONDS));
            assertEquals(
                    1L,
                    jdbc.queryForObject(
                            "SELECT version FROM source_version WHERE id=7", Long.class));
            release.countDown();
            authenticated.get(3, TimeUnit.SECONDS);
            rotated.get(3, TimeUnit.SECONDS);
            assertEquals(
                    2L,
                    jdbc.queryForObject(
                            "SELECT version FROM source_version WHERE id=7", Long.class));
        } finally {
            release.countDown();
            workers.shutdownNow();
            assertTrue(workers.awaitTermination(3, TimeUnit.SECONDS));
        }
    }

    private FederationLoginService login() {
        FederationLoginService service =
                new FederationLoginService(
                        registry,
                        mock(FederatedIdentityService.class),
                        states,
                        users,
                        sessions,
                        mock(PlatformBrandingService.class),
                        new FederationProperties(),
                        mock(SsoAccountProvisioningService.class),
                        mock(SsoIdentityAttributeSyncService.class));
        service.setAuthenticationTransaction(transaction);
        return service;
    }

    private FederationConnectionDO connection() {
        FederationConnectionDO connection = new FederationConnectionDO();
        connection.setId(7L);
        connection.setProtocol("OIDC");
        connection.setName("test source");
        connection.setAuthenticationVersion(
                jdbc.queryForObject("SELECT version FROM source_version WHERE id=7", Long.class));
        return connection;
    }

    private static FederationTicket ticket(FederationTicket.Purpose purpose) {
        FederationTicket ticket = new FederationTicket();
        ticket.setPurpose(purpose);
        ticket.setProviderId(7L);
        ticket.setAuthenticationVersion(1L);
        ticket.setIssuer("issuer");
        ticket.setSubject("subject");
        ticket.setUserId(11L);
        return ticket;
    }

    private static void await(CountDownLatch latch) {
        try {
            assertTrue(latch.await(3, TimeUnit.SECONDS));
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new AssertionError(exception);
        }
    }
}
