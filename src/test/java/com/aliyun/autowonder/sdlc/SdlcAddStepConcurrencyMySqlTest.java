package com.aliyun.autowonder.sdlc;

import com.aliyun.autowonder.agent.AgentDao;
import com.aliyun.autowonder.agent.AgentVersionDao;
import com.aliyun.autowonder.sdlc.dto.CreateStepRequest;
import com.aliyun.autowonder.statemachine.StatusNodeDao;
import com.aliyun.autowonder.user.UserDao;
import com.aliyun.autowonder.workitem.WorkitemDao;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mybatis.spring.SqlSessionFactoryBean;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.annotation.AnnotationTransactionAttributeSource;
import org.springframework.transaction.interceptor.TransactionInterceptor;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** Real mapper SQL, version writes and Spring transaction boundary; barriers only control overlap. */
@Testcontainers(disabledWithoutDocker = true)
class SdlcAddStepConcurrencyMySqlTest {
    @Container
    static final MySQLContainer<?> MYSQL = new MySQLContainer<>("mysql:8.4.4")
            .withDatabaseName("sdlc_add_concurrency").withUsername("test").withPassword("test");
    JdbcTemplate jdbc;
    DataSourceTransactionManager transactions;
    SdlcDao parents;
    SdlcStepDao steps;
    SdlcVersionDao versions;

    @BeforeEach
    void setup() throws Exception {
        var source = new DriverManagerDataSource(MYSQL.getJdbcUrl(), MYSQL.getUsername(), MYSQL.getPassword());
        transactions = new DataSourceTransactionManager(source);
        jdbc = new JdbcTemplate(source);
        String schema = Files.readString(Path.of("docs/autowonder-schema.sql"));
        for (String table : List.of("sdlc", "sdlc_step", "sdlc_version")) {
            var block = Pattern.compile("CREATE TABLE IF NOT EXISTS `" + table + "` \\(.*?;", Pattern.DOTALL).matcher(schema);
            assertTrue(block.find());
            jdbc.execute(block.group());
            jdbc.execute("TRUNCATE TABLE " + table);
        }
        var factory = new SqlSessionFactoryBean();
        factory.setDataSource(source);
        var config = new org.apache.ibatis.session.Configuration();
        config.setMapUnderscoreToCamelCase(true);
        factory.setConfiguration(config);
        factory.setMapperLocations(new ClassPathResource("mapping/SdlcDao.xml"),
                new ClassPathResource("mapping/SdlcStepDao.xml"), new ClassPathResource("mapping/SdlcVersionDao.xml"));
        var session = new SqlSessionTemplate(factory.getObject());
        parents = session.getMapper(SdlcDao.class);
        steps = session.getMapper(SdlcStepDao.class);
        versions = session.getMapper(SdlcVersionDao.class);
        jdbc.update("INSERT INTO sdlc(id,tenant_id,name) VALUES(1,100,'existing'),(2,200,'left'),(3,300,'right')");
        jdbc.update("INSERT INTO sdlc_step(tenant_id,sdlc_id,step_order,name) VALUES(100,1,1,'existing')");
    }

    SdlcVersionService history(SdlcVersionDao dao) {
        return new SdlcVersionService(dao, parents, mock(UserDao.class));
    }

    SdlcService service(SdlcStepDao dao, SdlcVersionDao versionDao) {
        var target = new SdlcService(parents, dao, mock(StatusNodeDao.class), mock(WorkitemDao.class),
                mock(AgentVersionDao.class), mock(AgentDao.class), history(versionDao));
        var factory = new ProxyFactory(target);
        factory.setProxyTargetClass(true);
        factory.addAdvice(new TransactionInterceptor(transactions, new AnnotationTransactionAttributeSource()));
        return (SdlcService) factory.getProxy();
    }

    CreateStepRequest request(boolean explicit) {
        var request = new CreateStepRequest();
        request.setName("first");
        if (explicit) request.setStepOrder(1);
        return request;
    }

    @ParameterizedTest
    @ValueSource(strings = {"new/explicit", "new/automatic", "historical/explicit", "historical/automatic"})
    void differentTenantFirstStepsCommitWithoutGapDeadlocks(String mode) throws Exception {
        if (mode.startsWith("new")) {
            for (long id : List.of(2L, 3L)) history(versions).record(parents.findById(id), List.of(), "CREATE", "create", id * 100, 7);
        }
        var bothRead = new CyclicBarrier(2);
        var firstRead = ThreadLocal.withInitial(() -> true);
        var controlled = mock(SdlcStepDao.class, org.mockito.AdditionalAnswers.delegatesTo(steps));
        doAnswer(invocation -> {
            var result = steps.listBySdlcForUpdate(invocation.getArgument(0), invocation.getArgument(1));
            if (firstRead.get()) {
                firstRead.set(false);
                bothRead.await(10, TimeUnit.SECONDS);
            }
            return result;
        }).when(controlled).listBySdlcForUpdate(anyLong(), anyLong());
        var domain = service(controlled, versions);
        var pool = Executors.newFixedThreadPool(2);
        try {
            var left = pool.submit(() -> domain.addStep(2, request(mode.endsWith("explicit")), 200, 7));
            var right = pool.submit(() -> domain.addStep(3, request(mode.endsWith("explicit")), 300, 7));
            assertNotNull(left.get(15, TimeUnit.SECONDS));
            assertNotNull(right.get(15, TimeUnit.SECONDS));
            for (long id : List.of(2L, 3L)) {
                assertEquals(List.of(1), steps.listBySdlc(id).stream().map(SdlcStepDO::getStepOrder).toList());
                assertEquals(2, versions.count(id * 100, id));
                assertEquals("ADD_STEP", versions.findLatest(id * 100, id).getChangeType());
            }
        } finally {
            pool.shutdownNow();
            assertTrue(pool.awaitTermination(20, TimeUnit.SECONDS));
        }
    }

    @Test
    void versionFailureRollsBackStepAndBaselineTogether() {
        var controlled = mock(SdlcVersionDao.class, org.mockito.AdditionalAnswers.delegatesTo(versions));
        doAnswer(invocation -> {
            var row = invocation.getArgument(0, SdlcVersionDO.class);
            int inserted = versions.insert(row);
            if ("ADD_STEP".equals(row.getChangeType())) throw new IllegalStateException("version storage failure");
            return inserted;
        }).when(controlled).insert(any());
        assertThrows(IllegalStateException.class, () -> service(steps, controlled).addStep(2, request(true), 200, 7));
        assertEquals(List.of(), steps.listBySdlc(2L));
        assertEquals(0, versions.count(200, 2));
    }

    @Test
    void sameParentStillSerializesAutomaticOrdersAndVersions() throws Exception {
        var held = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var first = new AtomicBoolean(true);
        var controlled = mock(SdlcStepDao.class, org.mockito.AdditionalAnswers.delegatesTo(steps));
        doAnswer(invocation -> {
            var result = steps.listBySdlcForUpdate(invocation.getArgument(0), invocation.getArgument(1));
            if (first.compareAndSet(true, false)) {
                held.countDown();
                assertTrue(release.await(10, TimeUnit.SECONDS));
            }
            return result;
        }).when(controlled).listBySdlcForUpdate(anyLong(), anyLong());
        var domain = service(controlled, versions);
        var pool = Executors.newFixedThreadPool(2);
        try {
            var left = pool.submit(() -> domain.addStep(2, request(false), 200, 7));
            assertTrue(held.await(10, TimeUnit.SECONDS));
            var right = pool.submit(() -> domain.addStep(2, request(false), 200, 8));
            assertThrows(TimeoutException.class, () -> right.get(200, TimeUnit.MILLISECONDS));
            release.countDown();
            left.get(10, TimeUnit.SECONDS); right.get(10, TimeUnit.SECONDS);
            assertEquals(List.of(1, 2), steps.listBySdlc(2L).stream().map(SdlcStepDO::getStepOrder).toList());
            assertEquals(3, versions.count(200, 2));
        } finally { release.countDown(); pool.shutdownNow(); }
    }
}
