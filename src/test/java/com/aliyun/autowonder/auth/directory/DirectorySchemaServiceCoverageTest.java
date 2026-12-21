package com.aliyun.autowonder.auth.directory;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.aliyun.autowonder.json.JSON;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

class DirectorySchemaServiceCoverageTest {

    private final DirectorySchemaDao dao = mock(DirectorySchemaDao.class);
    private final DirectoryConfigurationService configs =
            mock(DirectoryConfigurationService.class);
    private final DirectorySourceService sources = mock(DirectorySourceService.class);
    private final DirectorySchemaService service = new DirectorySchemaService(dao, configs, sources);

    @Test
    void currentRequiresExistingSourceMatchingRowAndConfigVersion() {
        var source = new DirectorySourceDO();
        source.setId(1L);
        source.setSourceType("FEISHU");
        when(sources.findRequired(1L)).thenReturn(source);
        var config = new DirectoryConfigurationDO();
        config.setVersion(3L);
        when(configs.required(1L)).thenReturn(config);

        when(dao.find(1L)).thenReturn(null);
        assertThrows(RuntimeException.class, () -> service.current(1L));

        when(dao.find(1L))
                .thenReturn(
                        Map.of(
                                "config_version",
                                2,
                                "schema_json",
                                "{\"fields\":[]}",
                                "checked_at",
                                new Date(0)));
        assertThrows(RuntimeException.class, () -> service.current(1L));

        Date checked = new Date(1000L);
        when(dao.find(1L))
                .thenReturn(
                        Map.of(
                                "config_version",
                                3L,
                                "schema_json",
                                "{\"fields\":[]}",
                                "checked_at",
                                checked));
        Map<String, Object> current = service.current(1L);
        assertEquals(1L, current.get("sourceId"));
        assertEquals(3L, current.get("version"));
        assertEquals(checked, current.get("checkedAt"));
        assertTrue(current.get("schema") instanceof Map);
    }

    @Test
    void inspectCollectsTypesWithoutSecretsAndCoversNullAndNestedValues() {
        var source = new DirectorySourceDO();
        source.setSourceType("FEISHU");
        var user = new LinkedHashMap<String, Object>();
        user.put("user_id", "u1");
        user.put("age", 42);
        user.put("active", true);
        user.put("dept_ids", List.of("d1", "d2"));
        user.put("profile", Map.of("name", "Alice", "access_token", "secret"));
        user.put("app_secret", "secret");
        user.put("nullable", null);
        Map<String, Map<String, Object>> users = new LinkedHashMap<>();
        users.put("u1", user);
        var pulled = new DirectoryPullResult(List.of(), List.of(), users);

        Map<String, Object> out = service.inspect(source, new DirectoryConfigurationDO(), pulled);
        assertEquals("FEISHU", out.get("sourceType"));
        assertEquals("PRESERVE_AUTHORIZED_RAW_VALUES", out.get("extensionPolicy"));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> fields = (List<Map<String, Object>>) out.get("fields");
        Map<String, String> byPath = new LinkedHashMap<>();
        for (var field : fields) byPath.put((String) field.get("sourcePath"), (String) field.get("type"));
        assertEquals("string", byPath.get("user_id"));
        assertEquals("number", byPath.get("age"));
        assertEquals("boolean", byPath.get("active"));
        assertEquals("array", byPath.get("dept_ids"));
        assertEquals("string", byPath.get("profile.name"));
        assertEquals("string", byPath.get("nullable"));
        assertFalse(byPath.containsKey("app_secret"));
        assertFalse(byPath.containsKey("profile.access_token"));

        @SuppressWarnings("unchecked")
        Map<String, Object> capabilities =
                (Map<String, Object>) out.get("incrementalCapabilities");
        assertEquals(List.of("FULL", "EVENT_REREAD"), capabilities.get("modes"));
        assertEquals(
                "AUTHENTICATED_EVENT_AND_FULL_RECONCILE", capabilities.get("deletionDetection"));
    }

    @Test
    void inspectScimAlwaysReportsServerSchemaFieldsAndPushCapability() {
        var source = new DirectorySourceDO();
        source.setSourceType("SCIM");
        Map<String, Object> out = service.inspect(source, new DirectoryConfigurationDO(), null);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> fields = (List<Map<String, Object>>) out.get("fields");
        assertEquals(8, fields.size());
        assertTrue(fields.stream().allMatch(f -> "SERVER_SCHEMA".equals(f.get("evidence"))));
        @SuppressWarnings("unchecked")
        Map<String, Object> capabilities =
                (Map<String, Object>) out.get("incrementalCapabilities");
        assertEquals(List.of("PUSH"), capabilities.get("modes"));
        assertEquals(
                "AUTHENTICATED_EVENT_AND_FULL_RECONCILE", capabilities.get("deletionDetection"));
    }

    @Test
    void inspectStopsCollectAtDepthAndFieldCountLimits() {
        var source = new DirectorySourceDO();
        source.setSourceType("FEISHU");
        Map<String, Object> nested = Map.of("leaf", "value");
        for (int i = 0; i < 20; i++) {
            Map<String, Object> wrapper = new LinkedHashMap<>();
            wrapper.put("level" + i, nested);
            nested = wrapper;
        }
        Map<String, Map<String, Object>> users = new LinkedHashMap<>();
        users.put("u", nested);
        Map<String, Object> deep =
                service.inspect(
                        source,
                        new DirectoryConfigurationDO(),
                        new DirectoryPullResult(List.of(), List.of(), users));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> deepFields = (List<Map<String, Object>>) deep.get("fields");
        assertTrue(deepFields.isEmpty());

        Map<String, Object> wideUser = new LinkedHashMap<>();
        for (int i = 0; i < 2005; i++) wideUser.put("k" + i, "v");
        Map<String, Map<String, Object>> wideUsers = new LinkedHashMap<>();
        wideUsers.put("u", wideUser);
        Map<String, Object> wide =
                service.inspect(
                        source,
                        new DirectoryConfigurationDO(),
                        new DirectoryPullResult(List.of(), List.of(), wideUsers));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> wideFields = (List<Map<String, Object>>) wide.get("fields");
        assertTrue(wideFields.size() > 2000 && wideFields.size() <= 2001);
    }

    @Test
    void ldapDefinitionsRejectInvalidUrlsAndMissingBindDnBeforeConnecting() {
        var config = new DirectoryConfigurationDO();
        when(configs.secret(any())).thenReturn("secret");
        for (String type : new String[] {"LDAP", "AD"}) {
            var source = new DirectorySourceDO();
            source.setSourceType(type);
            for (Map<String, Object> bad :
                    List.<Map<String, Object>>of(
                            Map.of(),
                            Map.of("url", "http://ldap.example.test"),
                            Map.of("url", "ldap:///dc=example"),
                            Map.of("url", "ldap://user@ldap.example.test"),
                            Map.of("url", "ldaps://ldap.example.test"))) {
                when(configs.config(any())).thenReturn(bad);
                assertThrows(
                        RuntimeException.class,
                        () -> service.inspect(source, config, null),
                        "expected rejection for " + bad);
            }
        }
    }

    @Test
    void cacheSerializesMetadataIntoDao() {
        Map<String, Object> metadata = Map.of("fields", List.of());
        service.cache(1L, 4L, metadata);
        verify(dao).save(1L, 4L, JSON.toJSONString(metadata));
    }
}
