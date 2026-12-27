package com.aliyun.autowonder.aiusage;

import org.apache.ibatis.builder.xml.XMLMapperBuilder;
import org.apache.ibatis.mapping.Environment;
import org.apache.ibatis.session.Configuration;
import org.apache.ibatis.session.SqlSessionFactoryBuilder;
import org.apache.ibatis.transaction.jdbc.JdbcTransactionFactory;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Date;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class AgentConversationUsageDaoUpsertTest {
    @Test
    void cumulativeRecoverySurvivesDuplicateOlderAndCreditsOnlyFrames() throws Exception {
        var ds = new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID()
                + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1", "sa", "");
        var jdbc = new JdbcTemplate(ds);
        jdbc.execute("CREATE TABLE agent_conversation_usage (id BIGINT AUTO_INCREMENT PRIMARY KEY,"
                + "tenant_id BIGINT, workitem_id BIGINT, conversation_id BIGINT, turn_id BIGINT, agent_id BIGINT,"
                + "executor_id BIGINT, channel VARCHAR(64), provider VARCHAR(64), model VARCHAR(128),"
                + "input_tokens BIGINT, output_tokens BIGINT, cache_read_tokens BIGINT, cache_write_tokens BIGINT,"
                + "reasoning_tokens BIGINT, credits DECIMAL(12,4), usage_at TIMESTAMP(3),"
                + "gmt_create TIMESTAMP(3) DEFAULT NOW(3), gmt_modified TIMESTAMP(3) DEFAULT NOW(3),"
                + "UNIQUE(tenant_id,conversation_id,turn_id))");
        var config = new Configuration(new Environment("test", new JdbcTransactionFactory(), ds));
        try (var input = Files.newInputStream(Path.of("src/main/resources/mapping/AgentConversationUsageDao.xml"))) {
            new XMLMapperBuilder(input, config, "AgentConversationUsageDao", config.getSqlFragments()).parse();
        }
        try (var session = new SqlSessionFactoryBuilder().build(config).openSession()) {
            var dao = session.getMapper(AgentConversationUsageDao.class);
            dao.upsert(entry(8, "1.25"));
            var recovered = entry(0, "2.5");
            recovered.setProvider("qodercn"); recovered.setModel("multiple");
            dao.upsert(recovered);
            dao.upsert(recovered);
            dao.upsert(entry(1, "0.5"));
            dao.upsert(entry(2, null));
            session.commit();
        }
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM agent_conversation_usage", Integer.class));
        var row = jdbc.queryForMap("SELECT * FROM agent_conversation_usage");
        assertNotNull(row.get("credits"), "a later token-only frame must retain recovered credits");
        assertEquals(0, new BigDecimal("2.5").compareTo((BigDecimal) row.get("credits")));
        assertEquals("qodercn", row.get("provider"), "older frames must not relabel the recovered cumulative usage");
        assertEquals("multiple", row.get("model"), "older single-model usage must not replace the fuller model attribution");
        for (String column : new String[]{"input_tokens", "output_tokens", "cache_read_tokens", "cache_write_tokens", "reasoning_tokens"}) {
            assertEquals(8L, row.get(column), column);
        }
    }

    private AgentConversationUsageDO entry(long tokens, String credits) {
        var row = new AgentConversationUsageDO();
        row.setTenantId(1L); row.setConversationId(77L); row.setTurnId(55L);
        row.setAgentId(3L); row.setExecutorId(9L); row.setChannel("DINGTALK");
        row.setProvider("qoder"); row.setModel("native"); row.setUsageAt(new Date());
        row.setInputTokens(tokens); row.setOutputTokens(tokens); row.setCacheReadTokens(tokens);
        row.setCacheWriteTokens(tokens); row.setReasoningTokens(tokens);
        row.setCredits(credits == null ? null : new BigDecimal(credits));
        return row;
    }
}
