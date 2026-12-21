package com.aliyun.autowonder.aiusage;

import org.junit.jupiter.api.Test;
import org.mybatis.spring.SqlSessionFactoryBean;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.utility.DockerImageName;

import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Timestamp;
import java.util.List;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class AgentConversationUsageDaoMySqlTest {
    @Test void cumulativeReplaysPreserveUsageDateAtStoredCreditsPrecision() throws Exception {
        assumeTrue(DockerClientFactory.instance().isDockerAvailable(), "requires real MySQL");
        var image = DockerImageName.parse(System.getProperty("managed.mysql.image", "mysql:8.4.4"))
                .asCompatibleSubstituteFor("mysql");
        try (var mysql = new MySQLContainer<>(image)) {
            mysql.start();
            var ds = new DriverManagerDataSource(mysql.getJdbcUrl(), mysql.getUsername(), mysql.getPassword());
            var jdbc = new JdbcTemplate(ds);
            var ddl = Pattern.compile("(?ms)^CREATE TABLE IF NOT EXISTS `agent_conversation_usage` \\(.*?^\\) ENGINE=[^\\n]*?;$")
                    .matcher(Files.readString(Path.of("docs/autowonder-schema.sql")));
            assertTrue(ddl.find(), "canonical conversation usage schema missing");
            jdbc.execute(ddl.group());
            assertEquals(4, jdbc.queryForObject("SELECT NUMERIC_SCALE FROM information_schema.columns "
                    + "WHERE table_schema=DATABASE() AND table_name='agent_conversation_usage' AND column_name='credits'", Integer.class));
            var factory = new SqlSessionFactoryBean();
            factory.setDataSource(ds);
            factory.setMapperLocations(new ClassPathResource("mapping/AgentConversationUsageDao.xml"));
            var dao = new SqlSessionTemplate(factory.getObject()).getMapper(AgentConversationUsageDao.class);

            var original = entry("0.5222431016285714", 0, "2026-12-08 23:59:59.123");
            dao.upsert(original);
            var created = jdbc.queryForObject("SELECT gmt_create FROM agent_conversation_usage", Timestamp.class);
            assertUsage(jdbc, "0.5222", 0, "2026-12-08 23:59:59.123");
            // The raw amount exceeds stored .5222 but rounds to the same DECIMAL(12,4).
            dao.upsert(entry("0.5222431016285714", 0, "2026-12-09 01:00:00.456"));
            assertUsage(jdbc, "0.5222", 0, "2026-12-08 23:59:59.123");
            dao.upsert(entry("0.5222499999", 0, "2026-12-10 01:00:00.456"));
            assertUsage(jdbc, "0.5222", 0, "2026-12-08 23:59:59.123");
            dao.upsert(entry("0.5048944051428571", 0, "2026-12-10 02:00:00.456"));
            assertUsage(jdbc, "0.5222", 0, "2026-12-08 23:59:59.123");

            dao.upsert(entry("0.52225", 0, "2026-12-10 03:00:00.789"));
            assertUsage(jdbc, "0.5223", 0, "2026-12-10 03:00:00.789");
            dao.upsert(entry("0.5", 2, "2026-12-11 03:00:00.789"));
            assertUsage(jdbc, "0.5223", 2, "2026-12-11 03:00:00.789");
            dao.upsert(entry(null, 2, "2026-12-12 03:00:00.789"));
            assertUsage(jdbc, "0.5223", 2, "2026-12-11 03:00:00.789");
            assertEquals(created, jdbc.queryForObject("SELECT gmt_create FROM agent_conversation_usage", Timestamp.class));
            assertEquals(original.getId(), jdbc.queryForObject("SELECT id FROM agent_conversation_usage", Long.class));
            assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM agent_conversation_usage", Integer.class));
            assertEquals(1, jdbc.queryForObject("SELECT COUNT(DISTINCT DATE(usage_at)) FROM agent_conversation_usage", Integer.class));
        }
    }

    private static void assertUsage(JdbcTemplate jdbc, String credits, long tokens, String at) {
        var row = jdbc.queryForMap("SELECT * FROM agent_conversation_usage");
        assertEquals(0, new BigDecimal(credits).compareTo((BigDecimal) row.get("credits")));
        assertEquals(Timestamp.valueOf(at).toLocalDateTime(), row.get("usage_at"), "replay must not move fees to another day");
        for (String counter : List.of("input_tokens", "output_tokens", "cache_read_tokens", "cache_write_tokens", "reasoning_tokens"))
            assertEquals(tokens, ((Number) row.get(counter)).longValue(), counter);
        assertEquals("qoder", row.get("provider"));
        assertEquals("native", row.get("model"));
    }

    private static AgentConversationUsageDO entry(String credits, long tokens, String at) {
        var row = new AgentConversationUsageDO();
        row.setTenantId(1L); row.setConversationId(77L); row.setTurnId(55L);
        row.setAgentId(3L); row.setExecutorId(9L); row.setChannel("DINGTALK");
        row.setProvider("qoder"); row.setModel("native"); row.setUsageAt(Timestamp.valueOf(at));
        row.setInputTokens(tokens); row.setOutputTokens(tokens); row.setCacheReadTokens(tokens);
        row.setCacheWriteTokens(tokens); row.setReasoningTokens(tokens);
        row.setCredits(credits == null ? null : new BigDecimal(credits));
        return row;
    }
}
