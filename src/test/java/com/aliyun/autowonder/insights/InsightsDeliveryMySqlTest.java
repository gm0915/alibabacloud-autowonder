package com.aliyun.autowonder.insights;

import com.aliyun.autowonder.insights.delivery.DeliveryAnalyticsCalculator;
import com.aliyun.autowonder.insights.delivery.DeliveryAnalyticsCredits;
import com.aliyun.autowonder.insights.delivery.DeliveryAnalyticsData;
import com.aliyun.autowonder.insights.delivery.DeliveryAnalyticsRepository;
import com.aliyun.autowonder.insights.delivery.MainlandWorkCalendar;
import com.aliyun.autowonder.insights.dto.RequirementDeliveryVO;
import com.aliyun.autowonder.user.UserSettingService;
import org.apache.ibatis.builder.xml.XMLMapperBuilder;
import org.apache.ibatis.mapping.Environment;
import org.apache.ibatis.session.Configuration;
import org.apache.ibatis.session.SqlSessionFactory;
import org.apache.ibatis.session.SqlSessionFactoryBuilder;
import org.apache.ibatis.transaction.jdbc.JdbcTransactionFactory;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

/**
 * 真实 MySQL 8 上的交付统计回归：用真实 Mapper XML 执行两个统计接口的取数路径并校验口径。
 * 注意仓库标准容器镜像 mysql:8.4.4 会接受「JOIN ... ON 引用外层查询列」的旧写法，
 * 无法复现客户侧 MySQL 的 Unknown column 报错，因此作用域回归由 DeliveredScopeSqlTest 结构用例兜底。
 */
@Testcontainers(disabledWithoutDocker = true)
class InsightsDeliveryMySqlTest {

    @Container
    static final MySQLContainer<?> MYSQL = new MySQLContainer<>("mysql:8.4.4")
            .withDatabaseName("insights_delivery").withUsername("test").withPassword("test");

    private DriverManagerDataSource dataSource;
    private JdbcTemplate jdbc;

    @BeforeEach
    void setUp() {
        var jdbcUrl = MYSQL.getJdbcUrl();
        if (!jdbcUrl.contains("connectionTimeZone=")) {
            jdbcUrl += (jdbcUrl.contains("?") ? "&" : "?") + "connectionTimeZone=Asia/Shanghai";
        }
        dataSource = new DriverManagerDataSource(jdbcUrl, MYSQL.getUsername(), MYSQL.getPassword());
        jdbc = new JdbcTemplate(dataSource);
        createSchema();
        seedRows();
    }

    @Test
    void deliveryOverviewAndRequirementDeliveryQueriesRunOnRealMysql() throws Exception {
        try (var session = factory().openSession()) {
            var overview = new DeliveryOverviewService(session.getMapper(DeliveryOverviewDao.class))
                    .overview(9L, LocalDate.of(2026, 1, 5), LocalDate.of(2026, 1, 8));
            assertEquals(7L, overview.getCreated().getCount());
            // 301/302/304 完成于区间内；303 模板不符、305 重开、306 取消、307 上界排他、308 他租户、309 已删除均不计
            assertEquals(3L, overview.getDelivered().getCount());
            assertEquals(1L, overview.getDelivered().getPrevious().getCount());
            assertEquals(200.0, overview.getDelivered().getChangePercent().doubleValue());

            var delivery = new RequirementDeliveryService(session.getMapper(RequirementDeliveryDao.class),
                    mock(UserSettingService.class))
                    .get(9L, null, LocalDate.of(2026, 1, 5), LocalDate.of(2026, 1, 8));
            // REQ 口径：TASK 304 不计，模板不符 303 不计
            assertEquals(2L, delivery.getSummary().getDeliveredCount());
            assertEquals(1L, delivery.getSummary().getPrevious().getDeliveredCount());
            var samples = delivery.getSamples();
            assertEquals(List.of(301L, 302L),
                    samples.stream().map(RequirementDeliveryVO.Sample::getWorkitemId).toList());
            // 301: 01-05 08:00 首次正式派发 → 01-06 10:00 完成 = 26h；302 无派发，时长为缺失样本
            assertEquals(93_600L, samples.get(0).getDurationSeconds().longValue());
            assertNull(samples.get(0).getMetTarget());
            assertEquals("MISSING_DELIVERY_START", samples.get(1).getMissingReason());
            assertNull(samples.get(1).getDurationSeconds());
        }
    }

    @Test
    void deliveryAnalyticsLoadAggregatesTurnStartsPerShanghaiDayAndNightOnRealMysql() {
        jdbc.execute("INSERT INTO dispatch (id,tenant_id,workitem_id,source_type,gmt_create,gmt_modified) "
                + "VALUES (500,9,601,'WORKITEM','2026-01-05 08:00:00','2026-01-09 08:00:00')");
        jdbc.execute("INSERT INTO dispatch_runtime_event "
                + "(id,tenant_id,dispatch_id,workitem_id,event_type,event_time,gmt_create) VALUES "
                + "(1,9,500,601,'turn.started','2026-01-08 09:05:00','2026-01-08 09:05:00'),"
                + "(2,9,500,601,'turn.started','2026-01-08 09:20:00','2026-01-08 09:20:00'),"
                + "(3,9,500,601,'turn.started','2026-01-08 09:55:00','2026-01-08 09:55:00'),"
                + "(4,9,500,601,'turn.started','2026-01-08 10:30:00','2026-01-08 10:30:00'),"
                + "(5,9,500,601,'turn.started','2026-01-12 09:05:00','2026-01-09 09:05:00'),"
                + "(6,9,500,601,'turn.started','2025-01-01 09:05:00','2025-01-01 09:05:00'),"
                + "(20,9,500,601,'turn.started','2026-01-08 19:05:00','2026-01-08 19:05:00'),"
                + "(21,9,500,601,'turn.started','2026-01-09 10:00:00','2026-01-09 10:00:00'),"
                + "(10,9,500,601,'agent.started','2026-01-09 08:00:00','2026-01-09 08:00:00'),"
                + "(11,9,500,601,'session.completed','2026-01-09 09:00:00','2026-01-09 09:00:00')");

        var data = new DeliveryAnalyticsRepository(dataSource).load(9L, LocalDateTime.of(2026, 1, 10, 12, 0));

        List<DeliveryAnalyticsData.Edge> turnStarts = data.edges().stream()
                .filter(edge -> "turn.started".equals(edge.type())).toList();
        // One row per dispatch/local date/daypart: 01-08 09:05/09:20/09:55/10:30 collapse into the
        // day bucket (id 1), 01-08 19:05 is the night bucket (id 20), 01-09 10:00 the next day (id 21).
        // 01-12 is past the window end and 2025-01-01 precedes the window start.
        assertEquals(3, turnStarts.size());
        assertEquals(java.util.Set.of(1L, 20L, 21L), turnStarts.stream()
                .map(DeliveryAnalyticsData.Edge::id).collect(java.util.stream.Collectors.toSet()));
        assertEquals(java.util.Set.of(storedTime(1L), storedTime(20L), storedTime(21L)), turnStarts.stream()
                .map(DeliveryAnalyticsData.Edge::at).collect(java.util.stream.Collectors.toSet()));
        turnStarts.forEach(edge -> {
            assertNull(edge.session());
            assertEquals(500L, edge.dispatchId());
        });
        // Other runtime event types still come through the plain EDGE query.
        assertEquals(2, data.edges().stream().filter(edge -> !"turn.started".equals(edge.type())).count());
    }

    @Test
    void deliveryAnalyticsLoadFallsBackToHourlyTurnBucketsWhenWindowCrossesDst() {
        jdbc.execute("INSERT INTO dispatch (id,tenant_id,workitem_id,source_type,gmt_create,gmt_modified,status) "
                + "VALUES (510,9,602,'WORKITEM','2025-11-01 08:00:00','2026-01-05 08:00:00','SUCCEEDED')");
        jdbc.execute("INSERT INTO dispatch_runtime_event "
                + "(id,tenant_id,dispatch_id,workitem_id,event_type,event_time,gmt_create) VALUES "
                + "(1,9,510,602,'turn.started','2025-11-02 09:05:00','2025-11-02 09:05:00'),"
                + "(2,9,510,602,'turn.started','2025-11-02 09:50:00','2025-11-02 09:50:00'),"
                + "(3,9,510,602,'turn.started','2025-11-02 10:10:00','2025-11-02 10:10:00')");

        var data = new DeliveryAnalyticsRepository(dataSource)
                .load(9L, LocalDateTime.of(2026, 1, 5, 12, 0), ZoneId.of("America/New_York"));

        List<DeliveryAnalyticsData.Edge> turnStarts = data.edges().stream()
                .filter(edge -> "turn.started".equals(edge.type())).toList();
        assertEquals(2, turnStarts.size());
        assertEquals(java.util.Set.of(1L, 3L), turnStarts.stream()
                .map(DeliveryAnalyticsData.Edge::id).collect(java.util.stream.Collectors.toSet()));
        turnStarts.forEach(edge -> {
            assertNull(edge.session());
            assertEquals(510L, edge.dispatchId());
        });
    }

    @Test
    void deliveryAnalyticsLoadFiltersAoneRealPersonCommentsAndLeavesUnknownSourceStatusesUnmapped() {
        jdbc.execute("INSERT INTO dispatch (id,tenant_id,workitem_id,source_type,gmt_create,gmt_modified,status) "
                + "VALUES (490,9,301,'WORKITEM','2025-09-01 08:00:00','2025-10-01 08:00:00','SUCCEEDED')");
        jdbc.execute("INSERT INTO workitem_event (id,tenant_id,workitem_id,event_type,to_val,gmt_create,actor_type,"
                + "detail_json) VALUES "
                + "(900,9,301,'COMMENT',NULL,'2026-01-07 10:00:00','HUMAN',NULL),"
                + "(901,9,301,'COMMENT',NULL,'2026-01-07 10:05:00','AGENT',NULL),"
                + "(902,9,302,'EXTERNAL_STATUS_MAPPING_MISSING','Ready For QA','2026-01-06 09:00:00','SYSTEM',"
                + "'{\"source\":\"AONE\"}'),"
                + "(903,9,302,'EXTERNAL_STATUS_MAPPING_MISSING','DONE','2026-01-06 09:10:00','SYSTEM',"
                + "'{\"source\":\"AONE\"}'),"
                + "(904,9,302,'AONE_IMPORT',NULL,'2025-12-01 08:00:00','SYSTEM','{\"source\":\"AONE\"}')");
        jdbc.execute("INSERT INTO external_project_binding (id,tenant_id,provider,writeback_staff_id) "
                + "VALUES (701,9,'AONE','wb001')");
        jdbc.execute("INSERT INTO external_principal (id,provider,subject_id) VALUES "
                + "(801,'AONE','12345'),(802,'AONE','WB888'),(803,'AONE','WORKER_1'),"
                + "(804,'AONE','WB001'),(805,'AONE','0'),(806,'AONE','WB777'),(807,'AONE','WB666')");
        jdbc.execute("INSERT INTO workitem_comment (id,tenant_id,source_type,workitem_id,author_type,author_ref,"
                + "gmt_create) VALUES "
                + "(1001,9,'WORKITEM',301,'EXTERNAL',801,'2026-01-07 09:00:00'),"
                + "(1002,9,'WORKITEM',301,'EXTERNAL',802,'2026-01-07 09:30:00'),"
                + "(1003,9,'WORKITEM',301,'EXTERNAL',803,'2026-01-07 09:10:00'),"
                + "(1004,9,'WORKITEM',301,'EXTERNAL',804,'2026-01-07 09:15:00'),"
                + "(1005,9,'WORKITEM',301,'EXTERNAL',805,'2026-01-07 09:20:00'),"
                + "(1006,9,'WORKITEM',301,'EXTERNAL',806,'2026-01-07 09:25:00'),"
                + "(1007,9,'WORKITEM',301,'EXTERNAL',807,'2026-01-07 09:35:00'),"
                + "(1008,9,'WORKITEM',301,'EXTERNAL',801,'2026-01-11 09:00:00'),"
                + "(1009,9,'EXTERNAL',301,'EXTERNAL',801,'2026-01-07 09:40:00'),"
                + "(1010,9,'WORKITEM',301,'HUMAN',801,'2026-01-07 09:45:00')");
        jdbc.execute("INSERT INTO external_comment_link (id,tenant_id,provider,binding_id,external_workitem_id,"
                + "external_comment_id,workitem_comment_id,direction,source_status) VALUES "
                + "(1,9,'AONE',701,'AONE-301','c1',1001,'INBOUND','ACTIVE'),"
                + "(2,9,'AONE',701,'AONE-301','c1-dup',1001,'INBOUND','ACTIVE'),"
                + "(3,9,'AONE',701,'AONE-301','c2',1002,'INBOUND','ACTIVE'),"
                + "(4,9,'AONE',701,'AONE-301','c3',1003,'INBOUND','ACTIVE'),"
                + "(5,9,'AONE',701,'AONE-301','c4',1004,'INBOUND','ACTIVE'),"
                + "(6,9,'AONE',701,'AONE-301','c5',1005,'INBOUND','ACTIVE'),"
                + "(7,9,'AONE',701,'AONE-301','c6',1006,'OUTBOUND','ACTIVE'),"
                + "(8,9,'AONE',701,'AONE-301','c7',1007,'INBOUND','DELETED'),"
                + "(9,9,'AONE',701,'AONE-301','c8',1008,'INBOUND','ACTIVE'),"
                + "(10,9,'AONE',701,'AONE-301','c9',1009,'INBOUND','ACTIVE'),"
                + "(11,9,'AONE',701,'AONE-301','c10',1010,'INBOUND','ACTIVE')");
        jdbc.execute("INSERT INTO external_workitem_link (id,tenant_id,provider,binding_id,external_workitem_id,"
                + "external_work_type,workitem_id) VALUES (1,9,'AONE',701,'AONE-302','REQ',302)");

        var data = new DeliveryAnalyticsRepository(dataSource).load(9L, LocalDateTime.of(2026, 1, 10, 12, 0));

        var aoneComments = data.events().stream().filter(event -> "AONE_COMMENT".equals(event.type())).toList();
        assertEquals(2, aoneComments.size());
        assertEquals(java.util.Set.of(1001L, 1002L), aoneComments.stream()
                .map(DeliveryAnalyticsData.Event::id).collect(java.util.stream.Collectors.toSet()));
        aoneComments.forEach(event -> {
            assertEquals(301L, event.workitemId());
            assertEquals("HUMAN", event.actor());
        });
        assertEquals(LocalDateTime.of(2026, 1, 7, 9, 0), aoneComments.stream()
                .filter(event -> event.id() == 1001L).findFirst().orElseThrow().at());

        assertTrue(data.events().stream().anyMatch(event -> event.id() == 900L
                && "COMMENT".equals(event.type()) && "HUMAN".equals(event.actor())));
        assertTrue(data.events().stream().noneMatch(event -> event.id() == 901L));

        var resolved = data.events().stream().filter(event -> event.id() == 902L).findFirst().orElseThrow();
        assertEquals("EXTERNAL_STATUS_MAPPING_MISSING", resolved.type());
        assertNull(resolved.to(), "A missing source mapping must never be guessed from the node name");
        var disabled = data.events().stream().filter(event -> event.id() == 903L).findFirst().orElseThrow();
        assertNull(disabled.to());
    }

    @Test
    void loadCreditsGroupsByMondayWeekWithWindowFenceAndDistinctWorkitems() {
        jdbc.execute("INSERT INTO dispatch_ai_usage VALUES"
                + "(1,9,5001,11,100,100.0000,1000,'2026-09-08 08:00:00'),"
                + "(2,9,5002,11,100,50.0000,1000,'2026-09-09 09:00:00'),"
                + "(3,9,5003,12,100,25.0000,1000,'2026-09-15 10:00:00'),"
                + "(4,9,5004,12,100,NULL,1000,'2026-09-16 11:00:00'),"
                + "(5,9,5005,13,100,5.0000,1000,'2026-09-01 10:00:00'),"
                + "(6,9,5006,14,100,1000.0000,1000,'2026-09-16 12:00:00'),"
                + "(7,99,5007,15,100,999.0000,1000,'2026-09-09 10:00:00')");
        insertConversationUsage(jdbc, 9, 12L, 700L, 100L, "DINGTALK", "7.5000", "2026-09-15 09:00:00");
        insertConversationUsage(jdbc, 9, null, 701L, 100L, "PLATFORM_ASSISTANT", "2.5000", "2026-09-16 11:30:00");
        insertConversationUsage(jdbc, 99, 11L, 702L, 100L, "DINGTALK", "777.0000", "2026-09-09 10:00:00");

        var credits = new DeliveryAnalyticsRepository(dataSource)
                .loadCredits(9L, LocalDateTime.of(2026, 9, 3, 0, 0), LocalDateTime.of(2026, 9, 16, 12, 0));

        assertEquals(2, credits.weeks().size());
        var weekA = credits.weeks().get(0);
        assertEquals(LocalDate.of(2026, 9, 7), weekA.weekStart());
        assertEquals(0, new BigDecimal("150").compareTo(weekA.credits()));
        assertEquals(1L, weekA.workitems());
        var weekB = credits.weeks().get(1);
        assertEquals(LocalDate.of(2026, 9, 14), weekB.weekStart());
        // NULL credits row still counts its workitem; conversation row without workitem adds credits only.
        assertEquals(0, new BigDecimal("35").compareTo(weekB.credits()));
        assertEquals(1L, weekB.workitems());
        assertEquals(0, new BigDecimal("185").compareTo(credits.windowCredits()));
        assertEquals(2L, credits.windowWorkitems());
    }


    @Test
    void loadCreditsGroupsByTenantTimezoneAcrossDstWeekBoundaryAndMatchesCalculator() {
        // Stored wall-clock timestamps are Shanghai-local; the same instants fall around New York week boundaries.
        jdbc.execute("INSERT INTO dispatch_ai_usage VALUES"
                + "(1001,9,5001,801,100,10.0000,1000,'2026-10-27 02:00:00'),"
                + "(1002,9,5002,802,100,20.0000,1000,'2026-11-02 04:30:00'),"
                + "(1003,9,5003,803,100,30.0000,1000,'2026-11-02 13:30:00'),"
                + "(1004,9,5004,804,100,NULL,1000,'2026-11-03 12:00:00')");
        insertConversationUsage(jdbc, 9, null, 900L, 100L, "DINGTALK", "5.5000", "2026-11-02 04:45:00");
        var newYork = ZoneId.of("America/New_York");
        var now = LocalDateTime.of(2026, 11, 3, 12, 0);
        var start = now.minusDays(29).toLocalDate().atStartOfDay();

        var credits = new DeliveryAnalyticsRepository(dataSource).loadCredits(9L, start, now, newYork);

        assertEquals(2, credits.weeks().size());
        var weekBefore = credits.weeks().get(0);
        assertEquals(LocalDate.of(2026, 10, 26), weekBefore.weekStart());
        assertEquals(0, new BigDecimal("35.5").compareTo(weekBefore.credits()));
        assertEquals(2L, weekBefore.workitems());
        var latest = credits.weeks().get(1);
        assertEquals(LocalDate.of(2026, 11, 2), latest.weekStart());
        assertEquals(0, new BigDecimal("30").compareTo(latest.credits()));
        assertEquals(2L, latest.workitems());
        assertEquals(0, new BigDecimal("65.5").compareTo(credits.windowCredits()));
        assertEquals(4L, credits.windowWorkitems());
        var weekSum = credits.weeks().stream().map(DeliveryAnalyticsCredits.CreditWeek::credits)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        assertEquals(0, weekSum.compareTo(credits.windowCredits()));

        var report = new DeliveryAnalyticsCalculator(new MainlandWorkCalendar()).calculate(
                new DeliveryAnalyticsData(List.of(), List.of(), List.of(), List.of(), List.of(), List.of()),
                credits, now, 30);
        var lastBucket = report.weeks().getLast();
        assertEquals(LocalDate.of(2026, 11, 2), lastBucket.start().toLocalDate());
        assertEquals(0, new BigDecimal("30").compareTo(lastBucket.metrics().credits()),
                "latest tenant-local week bucket must not be null");
        assertEquals(2L, lastBucket.metrics().creditsWorkitems().longValue());
        assertEquals(0, new BigDecimal("65.5").compareTo(report.summary().credits()));
        var bucketCredits = report.weeks().stream().map(week -> week.metrics().credits() == null
                        ? BigDecimal.ZERO : week.metrics().credits())
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        assertEquals(0, bucketCredits.compareTo(report.summary().credits()),
                "weekly bucket credits must sum to the window summary");
    }

    private LocalDateTime storedTime(long id) {
        return jdbc.queryForObject("SELECT event_time FROM dispatch_runtime_event WHERE id=?",
                java.sql.Timestamp.class, id).toInstant().atZone(ZoneId.of("Asia/Shanghai")).toLocalDateTime();
    }

    private SqlSessionFactory factory() throws Exception {
        var configuration = new Configuration(new Environment("mysql", new JdbcTransactionFactory(), dataSource));
        configuration.setDatabaseId("autowonder-source-aware");
        for (String name : List.of("WorkitemDao", "DeliveryOverviewDao", "DashboardDao", "RequirementDeliveryDao")) {
            try (var stream = Files.newInputStream(Path.of("src/main/resources/mapping/" + name + ".xml"))) {
                new XMLMapperBuilder(stream, configuration, name, configuration.getSqlFragments()).parse();
            }
        }
        return new SqlSessionFactoryBuilder().build(configuration);
    }

    private void createSchema() {
        for (String table : List.of("dispatch_runtime_event", "dispatch_request", "skill", "agent",
                "workitem_event", "dispatch", "status_node", "workitem", "dispatch_ai_usage",
                "agent_conversation_usage", "external_comment_link", "external_workitem_link",
                "external_principal", "external_project_binding",
                "workitem_comment")) {
            jdbc.execute("DROP TABLE IF EXISTS " + table);
        }
        jdbc.execute("CREATE TABLE workitem (id BIGINT PRIMARY KEY, tenant_id BIGINT NOT NULL, title VARCHAR(200), "
                + "template_id BIGINT, status_node_id BIGINT, work_type VARCHAR(16), gmt_create DATETIME(3), "
                + "is_deleted TINYINT DEFAULT 0) ENGINE=InnoDB");
        jdbc.execute("CREATE TABLE status_node (id BIGINT PRIMARY KEY, tenant_id BIGINT, template_id BIGINT, "
                + "code VARCHAR(64), name VARCHAR(100), category VARCHAR(20)) ENGINE=InnoDB");
        jdbc.execute("CREATE TABLE workitem_event (id BIGINT PRIMARY KEY, tenant_id BIGINT, workitem_id BIGINT, "
                + "event_type VARCHAR(32), to_val VARCHAR(64), gmt_create DATETIME(3), actor_type VARCHAR(16), "
                + "from_val VARCHAR(64), detail_json TEXT) ENGINE=InnoDB");
        jdbc.execute("CREATE TABLE dispatch (id BIGINT PRIMARY KEY, tenant_id BIGINT, workitem_id BIGINT, "
                + "source_type VARCHAR(32), gmt_create DATETIME(3), is_deleted TINYINT DEFAULT 0, "
                + "resume_mode VARCHAR(32), agent_id BIGINT, gmt_modified DATETIME(3), "
                + "status VARCHAR(32) NOT NULL DEFAULT 'PENDING') ENGINE=InnoDB");
        jdbc.execute("CREATE TABLE agent (id BIGINT PRIMARY KEY, tenant_id BIGINT, kind VARCHAR(16)) ENGINE=InnoDB");
        jdbc.execute("CREATE TABLE dispatch_runtime_event (id BIGINT PRIMARY KEY, tenant_id BIGINT NOT NULL, "
                + "dispatch_id BIGINT, workitem_id BIGINT, event_type VARCHAR(64), event_time DATETIME(3), "
                + "gmt_create DATETIME(3), detail_json TEXT, "
                + "INDEX idx_dispatch_event_type (tenant_id, event_type)) ENGINE=InnoDB");
        jdbc.execute("CREATE TABLE dispatch_request (id BIGINT AUTO_INCREMENT PRIMARY KEY, tenant_id BIGINT, "
                + "dispatch_id BIGINT, kind VARCHAR(16), status VARCHAR(16), gmt_create DATETIME(3), "
                + "gmt_modified DATETIME(3), expires_at DATETIME(3)) ENGINE=InnoDB");
        jdbc.execute("CREATE TABLE skill (id BIGINT AUTO_INCREMENT PRIMARY KEY, tenant_id BIGINT, type VARCHAR(32), "
                + "is_deleted TINYINT DEFAULT 0, version INT DEFAULT 0, gmt_create DATETIME(3), "
                + "gmt_modified DATETIME(3)) ENGINE=InnoDB");
        jdbc.execute("CREATE TABLE dispatch_ai_usage (id BIGINT PRIMARY KEY, tenant_id BIGINT NOT NULL, "
                + "dispatch_id BIGINT, workitem_id BIGINT, agent_id BIGINT, credits DECIMAL(12,4), "
                + "total_tokens BIGINT DEFAULT 0, usage_at DATETIME(3) NOT NULL) ENGINE=InnoDB");
        jdbc.execute("CREATE TABLE agent_conversation_usage (id BIGINT AUTO_INCREMENT PRIMARY KEY, "
                + "tenant_id BIGINT NOT NULL, workitem_id BIGINT, conversation_id BIGINT, turn_id BIGINT, "
                + "agent_id BIGINT, channel VARCHAR(64) DEFAULT '', credits DECIMAL(12,4), "
                + "usage_at DATETIME(3) NOT NULL) ENGINE=InnoDB");
        jdbc.execute("CREATE TABLE workitem_comment (id BIGINT PRIMARY KEY, tenant_id BIGINT NOT NULL, "
                + "source_type VARCHAR(32), workitem_id BIGINT NOT NULL, author_type VARCHAR(16), "
                + "author_ref BIGINT, gmt_create DATETIME(3), "
                + "INDEX idx_comment_source (tenant_id, source_type, workitem_id, id)) ENGINE=InnoDB");
        jdbc.execute("CREATE TABLE external_comment_link (id BIGINT PRIMARY KEY, tenant_id BIGINT NOT NULL, "
                + "provider VARCHAR(32), binding_id BIGINT, external_workitem_id VARCHAR(64), "
                + "external_comment_id VARCHAR(64), workitem_comment_id BIGINT, direction VARCHAR(16), "
                + "source_status VARCHAR(32), "
                + "INDEX idx_local_comment (tenant_id, workitem_comment_id)) ENGINE=InnoDB");
        jdbc.execute("CREATE TABLE external_principal (id BIGINT PRIMARY KEY, provider VARCHAR(32), "
                + "subject_id VARCHAR(128)) ENGINE=InnoDB");
        jdbc.execute("CREATE TABLE external_project_binding (id BIGINT PRIMARY KEY, tenant_id BIGINT, "
                + "provider VARCHAR(32), writeback_staff_id VARCHAR(64)) ENGINE=InnoDB");
        jdbc.execute("CREATE TABLE external_workitem_link (id BIGINT PRIMARY KEY, tenant_id BIGINT, "
                + "provider VARCHAR(32), binding_id BIGINT, external_workitem_id VARCHAR(64), "
                + "external_work_type VARCHAR(32), workitem_id BIGINT) ENGINE=InnoDB");
    }

    private void insertConversationUsage(JdbcTemplate jdbc, long tenantId, Long workitemId,
                                         long conversationId, Long agentId, String channel,
                                         String credits, String usageAt) {
        jdbc.update("INSERT INTO agent_conversation_usage"
                        + "(tenant_id,workitem_id,conversation_id,turn_id,agent_id,channel,credits,usage_at)"
                        + " VALUES(?,?,?,?,?,?,?,?)",
                tenantId, workitemId, conversationId, 1L, agentId, channel,
                credits == null ? null : new BigDecimal(credits), Timestamp.valueOf(usageAt));
    }

    private void seedRows() {
        jdbc.execute("INSERT INTO status_node VALUES "
                + "(1,9,500,'INIT','待处理','INIT'),(2,9,500,'IN_PROGRESS','进行中','IN_PROGRESS'),"
                + "(3,9,500,'DONE','已完成','DONE'),(4,9,500,'CANCELED','已取消','CANCELED'),"
                + "(5,99,500,'DONE','已完成','DONE')");
        jdbc.execute("INSERT INTO workitem VALUES "
                + "(301,9,'首次完成',500,3,'REQ','2026-01-06 09:00:00',0),"
                + "(302,9,'重复完成',500,3,'REQ','2026-01-06 09:00:00',0),"
                + "(303,9,'模板不符',501,3,'REQ','2026-01-06 09:00:00',0),"
                + "(304,9,'任务完成',500,3,'TASK','2026-01-06 09:00:00',0),"
                + "(305,9,'重开未完成',500,2,'REQ','2026-01-06 09:00:00',0),"
                + "(306,9,'已取消',500,4,'REQ','2026-01-06 09:00:00',0),"
                + "(307,9,'上界排他',500,3,'REQ','2026-01-06 09:00:00',0),"
                + "(308,99,'其他租户',500,5,'REQ','2026-01-06 09:00:00',0),"
                + "(309,9,'已删除',500,3,'REQ','2026-01-06 09:00:00',1),"
                + "(310,9,'上期完成',500,3,'REQ','2026-01-03 09:00:00',0)");
        jdbc.execute("INSERT INTO workitem_event (id,tenant_id,workitem_id,event_type,to_val,gmt_create) VALUES "
                + "(1,9,301,'STATUS_CHANGE','DONE','2026-01-06 10:00:00'),"
                + "(2,9,302,'STATUS_CHANGE','DONE','2026-01-04 10:00:00'),"
                + "(3,9,302,'STATUS_CHANGE','DONE','2026-01-06 11:00:00'),"
                + "(4,9,303,'STATUS_CHANGE','DONE','2026-01-06 12:00:00'),"
                + "(5,9,304,'STATUS_CHANGE','DONE','2026-01-06 13:00:00'),"
                + "(6,9,305,'STATUS_CHANGE','DONE','2026-01-05 10:00:00'),"
                + "(7,9,305,'STATUS_CHANGE','IN_PROGRESS','2026-01-06 10:00:00'),"
                + "(8,9,306,'STATUS_CHANGE','DONE','2026-01-06 14:00:00'),"
                + "(9,9,307,'STATUS_CHANGE','DONE','2026-01-09 00:00:00'),"
                + "(10,99,308,'STATUS_CHANGE','DONE','2026-01-06 15:00:00'),"
                + "(11,9,309,'STATUS_CHANGE','DONE','2026-01-06 16:00:00'),"
                + "(12,9,310,'STATUS_CHANGE','DONE','2026-01-03 10:00:00')");
        jdbc.execute("INSERT INTO dispatch (id,tenant_id,workitem_id,source_type,gmt_create,is_deleted) VALUES "
                + "(1,9,301,'SCHEDULED_TASK_RUN','2026-01-01 09:00:00',0),"
                + "(2,9,301,'WORKITEM','2026-01-05 08:00:00',0),"
                + "(3,9,301,'WORKITEM','2026-01-05 09:00:00',1)");
    }
}
