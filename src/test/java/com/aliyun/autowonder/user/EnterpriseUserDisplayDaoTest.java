package com.aliyun.autowonder.user;

import com.aliyun.autowonder.auth.federation.FederatedIdentityDO;
import com.aliyun.autowonder.auth.federation.FederatedIdentityDao;
import org.apache.ibatis.builder.xml.XMLMapperBuilder;
import org.apache.ibatis.datasource.unpooled.UnpooledDataSource;
import org.apache.ibatis.mapping.Environment;
import org.apache.ibatis.session.Configuration;
import org.apache.ibatis.session.SqlSession;
import org.apache.ibatis.session.SqlSessionFactoryBuilder;
import org.apache.ibatis.transaction.jdbc.JdbcTransactionFactory;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class EnterpriseUserDisplayDaoTest {
    @Test
    void projectionReadsExistingRawValuesAndSkipsReleasedLinksWithoutDroppingDisabledPeople() throws Exception {
        try (var session = session()) {
            sql(session, "INSERT INTO directory_source VALUES(10, 'LDAP')",
                    "INSERT INTO directory_configuration VALUES(10, '{\"attributePriority\":5}')",
                    "INSERT INTO directory_user_link VALUES(1, 10, 'employee', 'ACTIVE')",
                    "INSERT INTO directory_object VALUES(10, 'employee', 'USER', '{\"uid\":\"alice\"}', 0)",
                    "INSERT INTO directory_attribute_projection VALUES(1, 10, 'nickname')");
            var dao = session.getMapper(EnterpriseUserDisplayDao.class);
            var rows = dao.directoryProfiles(List.of(1L));
            assertEquals(1, rows.size());
            assertEquals(10L, rows.getFirst().getNicknameSourceId());
            assertEquals("{\"uid\":\"alice\"}", rows.getFirst().getAttributesJson());
            assertEquals(List.of(1L), dao.candidateUserIds("ALICE"));
            sql(session, "DELETE FROM directory_object");
            assertEquals(1, dao.directoryProfiles(List.of(1L)).size());
            assertNull(dao.directoryProfiles(List.of(1L)).getFirst().getAttributesJson());
            sql(session, "UPDATE directory_user_link SET status='RELEASED'");
            assertTrue(dao.directoryProfiles(List.of(1L)).isEmpty());
            assertTrue(dao.candidateUserIds("alice").isEmpty());
        }
    }

    @Test
    void externalUsernameIsNonUniqueAndMissingClaimsKeepTheStoredValueWithoutChangingTheBinding() throws Exception {
        try (var session = session()) {
            var dao = session.getMapper(FederatedIdentityDao.class);
            var first = binding(1L, "subject-1");
            var second = binding(2L, "subject-2");
            dao.insert(first);
            dao.insert(second);
            assertEquals(2, dao.listByUsers(List.of(1L, 2L)).size());
            dao.updateLastLogin(first.getId(), "Alice", "new@corp.test", null);
            var reloaded = dao.findBinding(10L, "issuer", "subject-1");
            assertEquals("alice", reloaded.getExternalUsername());
            assertEquals(1L, reloaded.getUserId());
            dao.updateLastLogin(first.getId(), "Alice", "new@corp.test", "new-alice");
            assertEquals("new-alice", dao.findById(first.getId()).getExternalUsername());
            assertEquals(List.of(1L), session.getMapper(EnterpriseUserDisplayDao.class).candidateUserIds("new-alice"));
        }
    }

    private static FederatedIdentityDO binding(Long userId, String subject) {
        var binding = new FederatedIdentityDO();
        binding.setProviderId(10L);
        binding.setIssuer("issuer");
        binding.setSubject(subject);
        binding.setUserId(userId);
        binding.setExternalUsername("alice");
        binding.setEmail("alice@corp.test");
        return binding;
    }

    private static SqlSession session() throws Exception {
        var dataSource = new UnpooledDataSource("org.h2.Driver",
                "jdbc:h2:mem:enterprise_display_" + java.util.UUID.randomUUID() + ";MODE=MySQL", "sa", "");
        var config = new Configuration(new Environment("test", new JdbcTransactionFactory(), dataSource));
        config.setMapUnderscoreToCamelCase(true);
        for (String resource : List.of("mapping/EnterpriseUserDisplayDao.xml", "mapping/FederatedIdentityDao.xml")) {
            try (var input = EnterpriseUserDisplayDaoTest.class.getClassLoader().getResourceAsStream(resource)) {
                new XMLMapperBuilder(input, config, resource, config.getSqlFragments()).parse();
            }
        }
        var session = new SqlSessionFactoryBuilder().build(config).openSession(true);
        sql(session,
                "CREATE TABLE directory_source(id BIGINT PRIMARY KEY, source_type VARCHAR(32))",
                "CREATE TABLE directory_configuration(source_id BIGINT PRIMARY KEY, config_json TEXT)",
                "CREATE TABLE directory_user_link(user_id BIGINT,source_id BIGINT,external_id VARCHAR(255),status VARCHAR(16))",
                "CREATE TABLE directory_object(source_id BIGINT,external_id VARCHAR(255),object_type VARCHAR(16),attributes_json TEXT,active INT)",
                "CREATE TABLE directory_attribute_projection(user_id BIGINT,source_id BIGINT,target VARCHAR(32))",
                "CREATE TABLE `user`(id BIGINT,enterprise_email VARCHAR(128))",
                "CREATE TABLE federated_identity(id BIGINT AUTO_INCREMENT PRIMARY KEY,provider_id BIGINT,issuer VARCHAR(255),"
                        + "subject VARCHAR(255),user_id BIGINT,display_name VARCHAR(64),email VARCHAR(128),"
                        + "external_username VARCHAR(256),last_login_at TIMESTAMP,gmt_create TIMESTAMP,gmt_modified TIMESTAMP,"
                        + "UNIQUE(provider_id,issuer,subject))");
        return session;
    }

    private static void sql(SqlSession session, String... statements) throws Exception {
        try (var statement = session.getConnection().createStatement()) {
            for (String sql : statements) statement.execute(sql);
        }
        session.clearCache();
    }
}
