package com.aliyun.autowonder.repo;

import com.aliyun.autowonder.agent.AgentRepoPermDao;
import com.aliyun.autowonder.common.error.BizException;
import com.aliyun.autowonder.common.error.ErrorCode;
import com.aliyun.autowonder.context.AutoWonderContext;
import com.aliyun.autowonder.repo.dto.CreateRepoRequest;
import com.aliyun.autowonder.repo.dto.UpdateRepoRequest;
import com.aliyun.autowonder.security.crypto.SecretCrypto;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class RepoAccessTokenTest {
    final ObjectMapper json = new ObjectMapper().disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES);
    RepoDao dao;
    RepoService service;
    SecretCrypto keys;

    @BeforeEach void setup() throws Exception {
        dao = mock(RepoDao.class);
        keys = mock(SecretCrypto.class);
        service = new RepoService(dao, mock(RepoConclusionDao.class), mock(RepoRelationDao.class),
                mock(AgentRepoPermDao.class), mock(RepoConnectionTester.class));
        for (var field : RepoService.class.getDeclaredFields()) {
            if (field.getType() == SecretCrypto.class) { field.setAccessible(true); field.set(service, keys); }
        }
        when(keys.encrypt("synthetic-token")).thenReturn("kc:encrypted-test-only");
        doAnswer(call -> { ((RepoDO) call.getArgument(0)).setId(3L); return null; }).when(dao).insert(any());
    }

    CreateRepoRequest create(String url, String token) {
        var node = json.createObjectNode().put("name", "sample").put("url", url);
        if (token != null) node.put("accessToken", token);
        return json.convertValue(node, CreateRepoRequest.class);
    }

    @Test void createEncryptsAndOnlyReportsPresence() throws Exception {
        var vo = service.create(create("https://github.com/example/repo.git", "synthetic-token"), 1, 2);
        verify(keys).encrypt("synthetic-token");
        var captor = ArgumentCaptor.forClass(RepoDO.class); verify(dao).insert(captor.capture());
        assertEquals("kc:encrypted-test-only", RepoDO.class.getMethod("getAccessTokenRef").invoke(captor.getValue()));
        var node = json.valueToTree(vo);
        assertTrue(node.path("hasAccessToken").asBoolean());
        assertFalse(node.path("accessTokenUpdatedAt").isNull());
        assertFalse(node.toString().contains("synthetic-token"));
        assertFalse(json.writeValueAsString(captor.getValue()).contains("kc:encrypted-test-only"));
    }

    @Test void maximumUtf8TokenFitsInlineAndIsExcludedFromJson() throws Exception {
        var crypto = com.aliyun.autowonder.security.crypto.TestSecretCrypto.create();
        org.springframework.test.util.ReflectionTestUtils.setField(service, "secretCrypto", crypto);
        String token = "密".repeat(4096);
        var request = create("https://code.example.org/demo/repo.git", token);
        var view = service.create(request, 1, 2);
        var inserted = ArgumentCaptor.forClass(RepoDO.class);
        verify(dao).insert(inserted.capture());
        String ciphertext = inserted.getValue().getAccessTokenRef();
        assertTrue(ciphertext.startsWith("enc:v1:"));
        assertTrue(ciphertext.length() > 4096 && ciphertext.length() <= 65535);
        assertEquals(token, crypto.decrypt(ciphertext));
        for (Object value : List.of(request, view, inserted.getValue())) {
            String serialized = com.aliyun.autowonder.json.JSON.toJSONString(value);
            assertFalse(serialized.contains(token) || serialized.contains(ciphertext));
        }
    }

    @Test void withoutTokenReportsAbsentAndDoesNotEncrypt() {
        var vo = service.create(create("git@github.com:example/repo.git", null), 1, 2);
        assertTrue(json.valueToTree(vo).has("hasAccessToken"));
        assertFalse(json.valueToTree(vo).path("hasAccessToken").asBoolean());
        verifyNoInteractions(keys);
    }

    @Test void tokenRequiresHttps() {
        for (var badUrl : new String[]{
                "git@github.com:example/repo.git",
                "http://code.example.org/terraflow/repo.git",
                "https://synthetic-token@github.com/example/repo.git",
                "https://open_jarvis:secret@code.example.org/terraflow/repo.git",
                "https://open_jarvis:@code.example.org/terraflow/repo.git",
                "https://open_jarvis%3Asecret@code.example.org/terraflow/repo.git",
                "https://@code.example.org/terraflow/repo.git",
                "https://open%20jarvis@code.example.org/terraflow/repo.git",
                "https://code.example.org/terraflow/repo.git?ref=main",
                "https://code.example.org/terraflow/repo.git#readme"
        }) {
            var ex = assertThrows(BizException.class,
                    () -> service.create(create(badUrl, "synthetic-token"), 1, 2), badUrl);
            assertEquals("repo.access_token.https_required", ex.getMessageKey(), badUrl);
        }
        verify(dao, never()).insert(any());
    }
    @Test void domainUsernameCanBeSavedWithASeparateEncryptedToken() {
        var vo=service.create(create("https://domain.user@gitlab.example/team/repo.git","synthetic-token"),1,2);
        assertEquals("https://domain.user@gitlab.example/team/repo.git",vo.getUrl());
        verify(keys).encrypt("synthetic-token");
        assertFalse(json.valueToTree(vo).toString().contains("synthetic-token"));
    }
    @Test void repositoryUrlCannotCarryPasswordOrEncodedCredential() {
        for (String url : List.of("https://user:secret@gitlab.example/repo.git", "https://user%3Asecret@gitlab.example/repo.git",
                "https://user%0A@gitlab.example/repo.git", "https://user@gitlab.example/repo.git?token=secret",
                "https://user@gitlab.example/repo.git#secret", "https://token@github.com/team/repo.git")) {
            var error=assertThrows(BizException.class,()->service.create(create(url,"synthetic-token"),1,2));
            assertEquals("repo.access_token.https_required",error.getMessageKey());
        }
        verifyNoInteractions(keys);
    }

    @Test void nonGitHubHttpsUrlAllowsUsernameWithoutPasswordAndPreservesExistingTokenOnUrlUpdate() throws Exception {
        var created = service.create(
                create("https://open_jarvis@code.example.org/terraflow/terraform-agent-workflow.git", "synthetic-token"), 1, 2);
        assertEquals("https://open_jarvis@code.example.org/terraflow/terraform-agent-workflow.git", created.getUrl());
        assertTrue(created.isHasAccessToken());

        var existing = new RepoDO();
        existing.setId(7L);
        existing.setTenantId(1L);
        existing.setName("terraform-agent-workflow");
        existing.setUrl("https://code.example.org/terraflow/terraform-agent-workflow.git");
        existing.setDefaultBranch("main");
        existing.setVersion(1);
        existing.setAccessTokenRef("kc:encrypted-test-only");
        when(dao.findById(7L)).thenReturn(existing);
        when(dao.update(eq(7L), eq(1L), eq("terraform-agent-workflow"),
                eq("https://open_jarvis@code.example.org/terraflow/terraform-agent-workflow.git"),
                eq("main"), isNull(), eq(1), eq(2L))).thenAnswer(call -> {
            existing.setUrl(call.getArgument(3));
            existing.setVersion(2);
            return 1;
        });

        var updated = service.update(7L, UpdateRepoRequest.fromJson(json.readTree(
                "{\"url\":\"https://open_jarvis@code.example.org/terraflow/terraform-agent-workflow.git\"}")), 1L, 2L);
        assertEquals("https://open_jarvis@code.example.org/terraflow/terraform-agent-workflow.git", updated.getUrl());
        assertTrue(updated.isHasAccessToken());
        verify(dao, never()).updateAccessToken(anyLong(), anyLong(), any(), any(), anyInt());
    }

    @Test void invalidTokenIsRejectedWithoutEchoingIt() {
        for (var token : new String[]{"", " synthetic-token", "synthetic-token\n", "x".repeat(4097)}) {
            var ex = assertThrows(BizException.class, () -> service.create(create("https://github.com/example/repo.git", token), 1, 2));
            assertEquals("repo.access_token.invalid", ex.getMessageKey());
            assertFalse(ex.getMessage().contains("synthetic-token"));
        }
        verifyNoInteractions(keys);
    }

    @Test void editPresenceDistinguishesKeepClearAndReplace() throws Exception {
        var absent = UpdateRepoRequest.fromJson(json.readTree("{}"));
        var cleared = UpdateRepoRequest.fromJson(json.readTree("{\"accessToken\":null}"));
        var replaced = UpdateRepoRequest.fromJson(json.readTree("{\"accessToken\":\"synthetic-token\"}"));
        var present = UpdateRepoRequest.class.getMethod("isAccessTokenPresent");
        var getter = UpdateRepoRequest.class.getMethod("getAccessToken");
        assertEquals(false, present.invoke(absent));
        assertEquals(true, present.invoke(cleared)); assertNull(getter.invoke(cleared));
        assertEquals(true, present.invoke(replaced)); assertEquals("synthetic-token", getter.invoke(replaced));
    }

    @Test void realMapperPersistsReplacesClearsAndErasesTokenOnDelete() throws Exception {
        var ds = new org.springframework.jdbc.datasource.DriverManagerDataSource(
                "jdbc:h2:mem:repo_token_" + java.util.UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1", "sa", "");
        var jdbc = new org.springframework.jdbc.core.JdbcTemplate(ds);
        jdbc.execute("CREATE TABLE repo (id BIGINT AUTO_INCREMENT PRIMARY KEY, tenant_id BIGINT, name VARCHAR(128), url VARCHAR(512), default_branch VARCHAR(128), design_base_branch VARCHAR(128), description VARCHAR(512), scan_status VARCHAR(16), creator_id BIGINT, modifier_id BIGINT, is_deleted INT, version INT, gmt_create TIMESTAMP, gmt_modified TIMESTAMP, access_token_ref TEXT, access_token_updated_at TIMESTAMP)");
        var factory = new org.mybatis.spring.SqlSessionFactoryBean(); factory.setDataSource(ds);
        var config = new org.apache.ibatis.session.Configuration(); config.setMapUnderscoreToCamelCase(true);
        factory.setConfiguration(config);
        factory.setMapperLocations(new org.springframework.core.io.ClassPathResource("mapping/RepoDao.xml"));
        var template = new org.mybatis.spring.SqlSessionTemplate(factory.getObject());
        dao = template.getMapper(RepoDao.class);
        service = new RepoService(dao, mock(RepoConclusionDao.class), mock(RepoRelationDao.class),
                mock(AgentRepoPermDao.class), mock(RepoConnectionTester.class));
        org.springframework.test.util.ReflectionTestUtils.setField(service, "secretCrypto", keys);
        var tx = new org.springframework.transaction.support.TransactionTemplate(new org.springframework.jdbc.datasource.DataSourceTransactionManager(ds));
        var original = create("https://github.com/example/repo.git", null);
        original.setDesignBaseBranch("design-base"); original.setDefaultBranch("release"); original.setDescription("Existing repository metadata");
        var vo = tx.execute(status -> service.create(original, 1, 2));
        long id = vo.getId();
        assertFalse(vo.isHasAccessToken());
        assertNull(dao.findById(id).getAccessTokenRef());
        verifyNoInteractions(keys);
        AutoWonderContext.get().setUserId(2L);
        AutoWonderContext.get().setCurrentWorkspaceId(1L);
        var controller = new RepoController(service);
        try {
            // Exercise the actual PUT parser with only the optional credential field.
            var added = tx.execute(status -> controller.update(id, json.createObjectNode()
                    .put("accessToken", "synthetic-token"))).getData();
            assertTrue(added.isHasAccessToken());
            assertEquals("sample", added.getName());
            assertEquals("https://github.com/example/repo.git", added.getUrl());
            assertEquals("release", added.getDefaultBranch());
            assertEquals("design-base", added.getDesignBaseBranch());
            assertEquals("Existing repository metadata", added.getDescription());
            assertEquals("kc:encrypted-test-only", dao.findById(id).getAccessTokenRef());
            var firstUpdatedAt = dao.findById(id).getAccessTokenUpdatedAt();
            assertNotNull(firstUpdatedAt);
            var kept = tx.execute(status -> controller.update(id, json.createObjectNode())).getData();
            assertTrue(kept.isHasAccessToken());
            assertEquals("kc:encrypted-test-only", dao.findById(id).getAccessTokenRef());
            assertEquals(firstUpdatedAt, dao.findById(id).getAccessTokenUpdatedAt());
            when(keys.encrypt("replacement-token")).thenReturn("kc:replacement");
            var change = json.createObjectNode().put("accessToken", "replacement-token").put("designBaseBranch", "design-next");
            var replaced = tx.execute(status -> controller.update(id, change)).getData();
            assertTrue(replaced.isHasAccessToken());
            assertEquals("design-next", replaced.getDesignBaseBranch());
            assertEquals("design-next", dao.findById(id).getDesignBaseBranch());
            assertEquals("kc:replacement", dao.findById(id).getAccessTokenRef());
            for (var value : java.util.List.of(added, kept, replaced, controller.get(id).getData(), controller.list(1, 20).getData())) {
                String response = json.writeValueAsString(value);
                assertFalse(response.contains("synthetic-token"));
                assertFalse(response.contains("replacement-token"));
                assertFalse(response.contains("kc:encrypted-test-only"));
                assertFalse(response.contains("kc:replacement"));
                assertFalse(response.contains("accessTokenRef"));
            }
            var cleared = tx.execute(status -> controller.update(id, json.createObjectNode().putNull("accessToken"))).getData();
            assertFalse(cleared.isHasAccessToken()); assertNull(cleared.getAccessTokenUpdatedAt());
            assertNull(dao.findById(id).getAccessTokenRef()); assertNull(dao.findById(id).getAccessTokenUpdatedAt());
            assertEquals("release", cleared.getDefaultBranch());
            assertEquals("design-next", cleared.getDesignBaseBranch());
            assertEquals("Existing repository metadata", cleared.getDescription());
            tx.executeWithoutResult(status -> controller.update(id, change));
            tx.executeWithoutResult(status -> service.delete(id, 1, 2));
            assertNull(jdbc.queryForObject("SELECT access_token_ref FROM repo WHERE id=?", String.class, id));
            assertNull(jdbc.queryForObject("SELECT access_token_updated_at FROM repo WHERE id=?", java.sql.Timestamp.class, id));
        } finally {
            AutoWonderContext.destroy();
        }
    }

    @Test void foreignWorkspaceUpdateIsRejectedBeforeValidationEncryptionOrWrites() throws Exception {
        var repo = new RepoDO(); repo.setId(3L); repo.setTenantId(9L); repo.setName("sample");
        repo.setUrl("https://github.com/example/repo.git"); repo.setVersion(0);
        when(dao.findById(3L)).thenReturn(repo);
        for (String body : new String[]{"{\"accessToken\":\"synthetic-token\"}",
                "{\"name\":\"group/repo\",\"accessToken\":\"synthetic-token\"}"}) {
            var request = UpdateRepoRequest.fromJson(json.readTree(body));
            var ex = assertThrows(BizException.class, () -> service.update(3, request, 1, 2));
            assertEquals(ErrorCode.REPO_NOT_FOUND.getCode(), ex.getCode());
        }
        verifyNoInteractions(keys);
        verify(dao, times(2)).findById(3L);
        verifyNoMoreInteractions(dao);
    }

    @Test void detailControllerDoesNotExposeForeignWorkspaceTokenStatus() {
        var repo = new RepoDO(); repo.setId(3L); repo.setTenantId(9L);
        repo.setAccessTokenRef("kc:encrypted-test-only");
        when(dao.findById(3L)).thenReturn(repo);
        AutoWonderContext.get().setUserId(2L);
        AutoWonderContext.get().setCurrentWorkspaceId(1L);
        try {
            var ex = assertThrows(BizException.class, () -> new RepoController(service).get(3L));
            assertEquals(ErrorCode.REPO_NOT_FOUND.getCode(), ex.getCode());
            verifyNoInteractions(keys);
        } finally {
            AutoWonderContext.destroy();
        }
    }

    @Test void existingTokenCannotBeTransferredToDifferentHost() throws Exception {
        var repo = new RepoDO(); repo.setId(3L); repo.setTenantId(1L); repo.setName("sample");
        repo.setUrl("https://github.com/example/repo.git"); repo.setVersion(0);
        RepoDO.class.getMethod("setAccessTokenRef", String.class).invoke(repo, "kc:encrypted-test-only");
        when(dao.findById(3L)).thenReturn(repo);
        var ex = assertThrows(BizException.class, () -> service.update(3,
                UpdateRepoRequest.fromJson(json.readTree("{\"url\":\"https://other.example/repo.git\"}")), 1, 2));
        assertEquals("repo.access_token.host_changed", ex.getMessageKey());
        verifyNoInteractions(keys);
    }
}
