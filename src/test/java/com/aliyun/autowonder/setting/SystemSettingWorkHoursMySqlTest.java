package com.aliyun.autowonder.setting;

import com.aliyun.autowonder.audit.AuditLogRecord;
import com.aliyun.autowonder.audit.AuditLogService;
import com.aliyun.autowonder.common.error.BizException;
import com.aliyun.autowonder.common.error.ErrorCode;
import com.aliyun.autowonder.insights.delivery.MainlandWorkCalendar;
import com.aliyun.autowonder.insights.dto.InsightsWorkHoursVO;
import com.aliyun.autowonder.insights.participation.HumanAgentParticipationProperties;
import com.aliyun.autowonder.insights.participation.HumanAgentParticipationRefreshService;
import com.aliyun.autowonder.insights.workhours.InsightsWorkHoursService;
import com.aliyun.autowonder.setting.dto.SettingVO;
import org.apache.ibatis.builder.xml.XMLMapperBuilder;
import org.apache.ibatis.mapping.Environment;
import org.apache.ibatis.session.Configuration;
import org.apache.ibatis.session.SqlSession;
import org.apache.ibatis.session.SqlSessionFactory;
import org.apache.ibatis.session.SqlSessionFactoryBuilder;
import org.apache.ibatis.transaction.jdbc.JdbcTransactionFactory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/**
 * 真实 MySQL 8 回归：system_setting.value_json 是 JSON 列，工作时间段必须按 JSON 字符串落库，
 * 同时 REST settings / insights summary / 审计仍暴露原始 HH:mm（P-1 缺陷回归）。
 */
@Testcontainers(disabledWithoutDocker = true)
class SystemSettingWorkHoursMySqlTest {

    @Container
    static final MySQLContainer<?> MYSQL = new MySQLContainer<>("mysql:8.4.4")
            .withDatabaseName("system_setting_work_hours").withUsername("test").withPassword("test");

    private DriverManagerDataSource dataSource;
    private JdbcTemplate jdbc;
    private SqlSession session;
    private SystemSettingService settingService;
    private InsightsWorkHoursService workHoursService;
    private AuditLogService auditLogService;
    private HumanAgentParticipationRefreshService refreshService;

    @BeforeEach
    void setUp() throws Exception {
        dataSource = new DriverManagerDataSource(MYSQL.getJdbcUrl(), MYSQL.getUsername(), MYSQL.getPassword());
        jdbc = new JdbcTemplate(dataSource);
        jdbc.execute("DROP TABLE IF EXISTS system_setting");
        jdbc.execute("CREATE TABLE system_setting ("
                + "id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,"
                + "tenant_id BIGINT UNSIGNED NOT NULL,"
                + "setting_group VARCHAR(32) NOT NULL,"
                + "setting_key VARCHAR(128) NOT NULL,"
                + "value_json JSON DEFAULT NULL,"
                + "is_secret TINYINT NOT NULL DEFAULT 0,"
                + "credential_ref VARCHAR(256) DEFAULT NULL,"
                + "gmt_create DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),"
                + "gmt_modified DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),"
                + "creator_id BIGINT UNSIGNED DEFAULT NULL,"
                + "modifier_id BIGINT UNSIGNED DEFAULT NULL,"
                + "is_deleted TINYINT NOT NULL DEFAULT 0,"
                + "PRIMARY KEY (id),"
                + "UNIQUE KEY uk_setting (tenant_id, setting_group, setting_key)"
                + ") ENGINE=InnoDB");
        session = factory().openSession(true);
        SystemSettingDao dao = session.getMapper(SystemSettingDao.class);
        settingService = new SystemSettingService(dao, com.aliyun.autowonder.security.crypto.TestSecretCrypto.create(),
                mock(com.aliyun.autowonder.im.PlatformImChannelConfigService.class));
        auditLogService = mock(AuditLogService.class);
        refreshService = mock(HumanAgentParticipationRefreshService.class);
        @SuppressWarnings("unchecked")
        ObjectProvider<HumanAgentParticipationRefreshService> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(refreshService);
        workHoursService = new InsightsWorkHoursService(settingService, auditLogService,
                new HumanAgentParticipationProperties(), new MainlandWorkCalendar(), provider);
    }

    @AfterEach
    void tearDown() {
        if (session != null) {
            session.close();
        }
    }

    private SqlSessionFactory factory() throws Exception {
        var configuration = new Configuration(new Environment("mysql", new JdbcTransactionFactory(), dataSource));
        try (var stream = Files.newInputStream(Path.of("src/main/resources/mapping/SystemSettingDao.xml"))) {
            new XMLMapperBuilder(stream, configuration, "SystemSettingDao", configuration.getSqlFragments()).parse();
        }
        return new SqlSessionFactoryBuilder().build(configuration);
    }

    @Test
    void workHoursUpdatePersistsValidJsonAndReadsBackRawForRestAndMcp() {
        InsightsWorkHoursVO saved = workHoursService.updateWorkHours(9L, "10:00", "16:00", 3L, "REST");
        assertEquals("10:00", saved.getWorkStart());
        assertEquals("16:00", saved.getWorkEnd());

        assertEquals("STRING", jdbc.queryForObject(
                "SELECT JSON_TYPE(value_json) FROM system_setting WHERE tenant_id=9 AND setting_group='INSIGHTS_WORK_HOURS' AND setting_key='work_start'",
                String.class));
        assertEquals("10:00", jdbc.queryForObject(
                "SELECT JSON_UNQUOTE(value_json) FROM system_setting WHERE tenant_id=9 AND setting_group='INSIGHTS_WORK_HOURS' AND setting_key='work_start'",
                String.class));
        assertEquals("16:00", jdbc.queryForObject(
                "SELECT JSON_UNQUOTE(value_json) FROM system_setting WHERE tenant_id=9 AND setting_group='INSIGHTS_WORK_HOURS' AND setting_key='work_end'",
                String.class));
        assertEquals(2, jdbc.queryForObject(
                "SELECT COUNT(*) FROM system_setting WHERE tenant_id=9 AND setting_group='INSIGHTS_WORK_HOURS'",
                Integer.class));

        List<SettingVO> rows = settingService.listByGroup("INSIGHTS_WORK_HOURS", 9L);
        Map<String, String> values = rows.stream().collect(Collectors.toMap(SettingVO::getKey, SettingVO::getValueJson));
        assertEquals("10:00", values.get("work_start"));
        assertEquals("16:00", values.get("work_end"));
        assertEquals("10:00", settingService.getDecryptedValue("INSIGHTS_WORK_HOURS", "work_start", 9L));
        assertEquals("16:00", settingService.getDecryptedValue("INSIGHTS_WORK_HOURS", "work_end", 9L));
        assertEquals("10:00", workHoursService.getSummary(9L).getWorkStart());
        assertEquals("16:00", workHoursService.getSummary(9L).getWorkEnd());

        InsightsWorkHoursVO mcpSaved = workHoursService.updateWorkHours(9L, "08:30", "17:30", 3L, "MCP");
        assertEquals("08:30", mcpSaved.getWorkStart());
        assertEquals("17:30", mcpSaved.getWorkEnd());
        assertEquals(2, jdbc.queryForObject(
                "SELECT COUNT(*) FROM system_setting WHERE tenant_id=9 AND setting_group='INSIGHTS_WORK_HOURS' AND is_deleted=0",
                Integer.class));
        assertEquals("08:30", jdbc.queryForObject(
                "SELECT JSON_UNQUOTE(value_json) FROM system_setting WHERE tenant_id=9 AND setting_group='INSIGHTS_WORK_HOURS' AND setting_key='work_start'",
                String.class));
        assertEquals("17:30", settingService.getDecryptedValue("INSIGHTS_WORK_HOURS", "work_end", 9L));

        ArgumentCaptor<AuditLogRecord> auditCaptor = ArgumentCaptor.forClass(AuditLogRecord.class);
        verify(auditLogService, times(2)).record(auditCaptor.capture());
        List<AuditLogRecord> audits = auditCaptor.getAllValues();
        AuditLogRecord firstAudit = audits.get(0);
        assertEquals("REST", firstAudit.getTriggerSource());
        assertEquals("09:00", firstAudit.getDetail().get("oldWorkStart"));
        assertEquals("18:00", firstAudit.getDetail().get("oldWorkEnd"));
        assertEquals("10:00", firstAudit.getDetail().get("newWorkStart"));
        assertEquals("16:00", firstAudit.getDetail().get("newWorkEnd"));
        assertEquals("Asia/Shanghai", firstAudit.getDetail().get("timezone"));
        AuditLogRecord secondAudit = audits.get(1);
        assertEquals("MCP", secondAudit.getTriggerSource());
        assertEquals("10:00", secondAudit.getDetail().get("oldWorkStart"));
        assertEquals("16:00", secondAudit.getDetail().get("oldWorkEnd"));
        assertEquals("08:30", secondAudit.getDetail().get("newWorkStart"));
        assertEquals("17:30", secondAudit.getDetail().get("newWorkEnd"));
        verify(refreshService, times(2)).invalidateTenant(9L);
        assertEquals("08:30", workHoursService.getSummary(9L).getWorkStart());

        BizException invalid = assertThrows(BizException.class,
                () -> workHoursService.updateWorkHours(9L, "18:00", "09:00", 3L, "REST"));
        assertEquals(ErrorCode.PARAM_INVALID.getCode(), invalid.getCode());
        assertEquals("08:30", settingService.getDecryptedValue("INSIGHTS_WORK_HOURS", "work_start", 9L));
        verifyNoMoreInteractions(auditLogService, refreshService);
    }

    @Test
    void directSettingsUpdateForWorkHoursAlsoStoresJsonStringWithoutDoubleEncoding() {
        com.aliyun.autowonder.setting.dto.UpdateSettingsRequest.SettingItem item =
                new com.aliyun.autowonder.setting.dto.UpdateSettingsRequest.SettingItem();
        item.setKey("work_start");
        item.setValueJson("\"11:00\"");
        item.setSecret(false);
        com.aliyun.autowonder.setting.dto.UpdateSettingsRequest request =
                new com.aliyun.autowonder.setting.dto.UpdateSettingsRequest();
        request.setItems(List.of(item));

        settingService.updateGroup("INSIGHTS_WORK_HOURS", request, 9L, 3L);

        assertEquals("11:00", settingService.getDecryptedValue("INSIGHTS_WORK_HOURS", "work_start", 9L));
        assertEquals("11:00", jdbc.queryForObject(
                "SELECT JSON_UNQUOTE(value_json) FROM system_setting WHERE tenant_id=9 AND setting_group='INSIGHTS_WORK_HOURS' AND setting_key='work_start'",
                String.class));
        assertEquals("11:00", settingService.listByGroup("INSIGHTS_WORK_HOURS", 9L).get(0).getValueJson());
    }

    @Test
    void workHoursTimezonePersistsAsJsonStringAndAuditsOldNew() {
        InsightsWorkHoursVO saved = workHoursService.updateWorkHours(9L, "10:00", "16:00", 3L, "REST", "Asia/Tokyo");
        assertEquals("Asia/Tokyo", saved.getTimezone());
        assertEquals("STRING", jdbc.queryForObject(
                "SELECT JSON_TYPE(value_json) FROM system_setting WHERE tenant_id=9 AND setting_group='INSIGHTS_WORK_HOURS' AND setting_key='work_timezone'",
                String.class));
        assertEquals("Asia/Tokyo", settingService.getDecryptedValue("INSIGHTS_WORK_HOURS", "work_timezone", 9L));
        assertEquals("Asia/Tokyo", workHoursService.getSummary(9L).getTimezone());

        ArgumentCaptor<AuditLogRecord> auditCaptor = ArgumentCaptor.forClass(AuditLogRecord.class);
        verify(auditLogService).record(auditCaptor.capture());
        AuditLogRecord audit = auditCaptor.getValue();
        assertEquals("Asia/Shanghai", audit.getDetail().get("oldWorkTimezone"));
        assertEquals("Asia/Tokyo", audit.getDetail().get("newWorkTimezone"));
        assertEquals("Asia/Tokyo", audit.getDetail().get("timezone"));

        BizException invalid = assertThrows(BizException.class,
                () -> workHoursService.updateWorkHours(9L, "10:00", "16:00", 3L, "REST", "Mars/Olympus"));
        assertEquals(ErrorCode.PARAM_INVALID.getCode(), invalid.getCode());
        assertEquals("Asia/Tokyo", settingService.getDecryptedValue("INSIGHTS_WORK_HOURS", "work_timezone", 9L));
    }
}
