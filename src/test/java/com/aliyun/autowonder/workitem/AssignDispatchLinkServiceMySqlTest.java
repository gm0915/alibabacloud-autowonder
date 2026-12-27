package com.aliyun.autowonder.workitem;

import com.aliyun.autowonder.dispatch.DispatchDO;
import com.aliyun.autowonder.dispatch.DispatchDao;
import com.aliyun.autowonder.json.JSON;
import com.aliyun.autowonder.json.JSONObject;
import org.apache.ibatis.session.Configuration;
import org.apache.ibatis.session.SqlSessionFactory;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mybatis.spring.SqlSessionFactoryBean;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Real MySQL proof of the write-side concurrency contract: the conditional
 * {@code updateAssignDetailJson} lets exactly one competing dispatch claim an ASSIGN event, so the
 * projection can build at most one human round and one hand-back edge for that assignment.
 */
@Testcontainers(disabledWithoutDocker = true)
class AssignDispatchLinkServiceMySqlTest {

    private static final long TENANT = 7L;
    private static final long WORKITEM = 100L;

    @Container
    static final MySQLContainer<?> MYSQL = new MySQLContainer<>("mysql:8.4.4")
            .withDatabaseName("assign_link").withUsername("test").withPassword("test");

    private JdbcTemplate jdbc;
    private WorkitemEventDao eventDao;
    private DispatchDao dispatchDao;
    private AssignDispatchLinkService service;

    @BeforeEach
    void setUp() throws Exception {
        DriverManagerDataSource dataSource = new DriverManagerDataSource(
                MYSQL.getJdbcUrl(), MYSQL.getUsername(), MYSQL.getPassword());
        jdbc = new JdbcTemplate(dataSource);
        resetSchema();
        SqlSessionFactoryBean factoryBean = new SqlSessionFactoryBean();
        factoryBean.setDataSource(dataSource);
        Configuration mybatis = new Configuration();
        mybatis.setDatabaseId("autowonder-source-aware");
        mybatis.setMapUnderscoreToCamelCase(true);
        factoryBean.setConfiguration(mybatis);
        factoryBean.setMapperLocations(new PathMatchingResourcePatternResolver()
                .getResources("classpath*:mapping/WorkitemEventDao.xml"));
        SqlSessionFactory sessionFactory = factoryBean.getObject();
        eventDao = new SqlSessionTemplate(sessionFactory).getMapper(WorkitemEventDao.class);
        dispatchDao = mock(DispatchDao.class);
        when(dispatchDao.findById(anyLong())).thenAnswer(invocation -> {
            DispatchDO dispatch = new DispatchDO();
            dispatch.setId(invocation.getArgument(0));
            dispatch.setTenantId(TENANT);
            dispatch.setWorkitemId(WORKITEM);
            return dispatch;
        });
        service = new AssignDispatchLinkService(eventDao, dispatchDao);
    }

    @Test
    void concurrentDispatchesClaimingOneAssignmentKeepExactlyOneTargetDispatch() throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            for (int round = 0; round < 8; round++) {
                long eventId = insertAssignmentEvent();
                CyclicBarrier barrier = new CyclicBarrier(2);
                ConcurrentLinkedQueue<Throwable> failures = new ConcurrentLinkedQueue<>();
                List<Future<?>> futures = new ArrayList<>();
                for (long dispatchId : new long[]{9001L, 9002L}) {
                    futures.add(pool.submit(() -> {
                        try {
                            barrier.await(10, TimeUnit.SECONDS);
                            service.link(TENANT, WORKITEM, eventId, dispatchId);
                        } catch (Throwable failure) {
                            failures.add(failure);
                        }
                    }));
                }
                for (Future<?> future : futures) {
                    future.get(30, TimeUnit.SECONDS);
                }
                assertTrue(failures.isEmpty(), "concurrent link failed: " + failures);
                JSONObject detail = JSON.parseObject(readDetail(eventId));
                assertEquals(1, occurrences(detail.toJSONString()), "detail kept more than one link: " + detail);
                assertTrue(Set.of(9001L, 9002L).contains(detail.getLong("toDispatchId")),
                        "unexpected winning dispatch: " + detail);
                assertEquals("HUMAN", detail.getString("fromType"));
                assertEquals("AGENT", detail.getString("toType"));
                assertEquals(1, jdbc.queryForObject(
                        "SELECT COUNT(*) FROM workitem_event WHERE tenant_id=? AND workitem_id=? AND id=? "
                                + "AND detail_json LIKE '%\"toDispatchId\"%'",
                        Integer.class, TENANT, WORKITEM, eventId), "one assignment must keep one link");
            }
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void aLaterDispatchCanNeverOverwriteTheWinnerNorCreateASecondLink() {
        long eventId = insertAssignmentEvent();
        service.link(TENANT, WORKITEM, eventId, 9001L);
        String winner = readDetail(eventId);

        service.link(TENANT, WORKITEM, eventId, 9002L);

        String after = readDetail(eventId);
        assertEquals(winner, after, "a competing dispatch overwrote the recorded link");
        assertEquals(1, occurrences(after));
        assertEquals(9001L, JSON.parseObject(after).getLong("toDispatchId"));
        assertEquals(1, jdbc.queryForObject(
                "SELECT COUNT(*) FROM workitem_event WHERE tenant_id=? AND workitem_id=? AND id=? "
                        + "AND detail_json LIKE '%\"toDispatchId\"%'",
                Integer.class, TENANT, WORKITEM, eventId));
    }

    private long insertAssignmentEvent() {
        jdbc.update("INSERT INTO workitem_event (tenant_id,workitem_id,event_type,from_val,to_val,"
                        + "actor_type,actor_ref,detail_json) VALUES (?,?,?,?,?,?,?,?)",
                TENANT, WORKITEM, "ASSIGN", "10002", "40014", "HUMAN", 10002L,
                "{\"fromType\":\"HUMAN\",\"toType\":\"AGENT\"}");
        return jdbc.queryForObject("SELECT MAX(id) FROM workitem_event", Long.class);
    }

    private String readDetail(long eventId) {
        return jdbc.queryForObject("SELECT detail_json FROM workitem_event WHERE id=?",
                String.class, eventId);
    }

    private int occurrences(String detail) {
        int count = 0;
        int from = 0;
        while ((from = detail.indexOf("\"toDispatchId\"", from)) >= 0) {
            count++;
            from += "\"toDispatchId\"".length();
        }
        return count;
    }

    private void resetSchema() throws Exception {
        try (Connection connection = DriverManager.getConnection(
                MYSQL.getJdbcUrl(), MYSQL.getUsername(), MYSQL.getPassword());
             Statement statement = connection.createStatement()) {
            statement.execute("DROP TABLE IF EXISTS workitem_event");
            statement.execute("CREATE TABLE workitem_event (id BIGINT AUTO_INCREMENT PRIMARY KEY, "
                    + "tenant_id BIGINT, workitem_id BIGINT, event_type VARCHAR(32), "
                    + "from_val VARCHAR(64), to_val VARCHAR(64), actor_type VARCHAR(32), actor_ref BIGINT, "
                    + "detail_json LONGTEXT, gmt_create DATETIME(3) DEFAULT CURRENT_TIMESTAMP(3)) ENGINE=InnoDB");
        }
    }
}
