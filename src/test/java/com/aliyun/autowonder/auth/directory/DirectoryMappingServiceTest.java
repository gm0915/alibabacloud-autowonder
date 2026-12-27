package com.aliyun.autowonder.auth.directory;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

class DirectoryMappingServiceTest {
    @Test
    void rejectsPrivilegedTargetsAndIdentityDefaults() {
        var service = new DirectoryMappingService();
        assertThrows(
                RuntimeException.class,
                () -> service.validate("LDAP", List.of(rule("status", "active"))));
        var id = rule("externalId", "entryUUID");
        id.put("defaultValue", "everyone");
        assertThrows(RuntimeException.class, () -> service.validate("LDAP", List.of(id)));
    }

    @Test
    void selectsComplexValuesAndPreservesMissingAttributes() {
        var service = new DirectoryMappingService();
        var rules =
                List.of(
                        rule("externalId", "id"),
                        rule("email", "emails[type eq \"work\"].value"),
                        rule("nickname", "name.formatted"));
        Map<String, Object> input =
                Map.of(
                        "id",
                        "u1",
                        "emails",
                        List.of(
                                Map.of("type", "home", "value", "home@example.test"),
                                Map.of("type", "work", "value", "work@example.test")));
        var mapped = service.apply("SCIM", rules, input);
        assertEquals("u1", mapped.get("externalId"));
        assertEquals("work@example.test", mapped.get("email"));
        assertFalse(mapped.containsKey("nickname"));
    }

    @Test
    void rejectsAmbiguousScalarAndScimGroupWrites() {
        var service = new DirectoryMappingService();
        assertThrows(
                RuntimeException.class,
                () ->
                        service.apply(
                                "SCIM",
                                List.of(rule("externalId", "id"), rule("email", "emails.value")),
                                Map.of(
                                        "id",
                                        "1",
                                        "emails",
                                        List.of(Map.of("value", "a"), Map.of("value", "b")))));
        assertThrows(
                RuntimeException.class,
                () ->
                        service.validate(
                                "SCIM",
                                List.of(
                                        rule("externalId", "id"),
                                        rule("groupIds", "groups.value"))));
    }

    @Test
    void doesNotClearMissingEvenWhenClearPolicyConfigured() {
        var rule = rule("nickname", "name");
        rule.put("emptyPolicy", "CLEAR");
        var mapped =
                new DirectoryMappingService()
                        .apply("LDAP", List.of(rule("externalId", "id"), rule), Map.of("id", "x"));
        assertFalse(mapped.containsKey("nickname"));
    }

    @Test
    void explicitNullCanClearOrRejectWhileMissingAlwaysPreserves() {
        var input = new LinkedHashMap<String, Object>();
        input.put("id", "u1");
        input.put("name", null);
        var name = rule("nickname", "name");
        name.put("emptyPolicy", "CLEAR");
        var service = new DirectoryMappingService();
        var result = service.apply("LDAP", List.of(rule("externalId", "id"), name), input);
        assertTrue(result.containsKey("nickname"));
        assertNull(result.get("nickname"));
        name.put("emptyPolicy", "REJECT");
        assertThrows(
                RuntimeException.class,
                () -> service.apply("LDAP", List.of(rule("externalId", "id"), name), input));
        input.remove("name");
        assertFalse(
                service.apply("LDAP", List.of(rule("externalId", "id"), name), input)
                        .containsKey("nickname"));
    }

    @Test
    void stableIdentityAndReferencesCannotUseTextOrDictionaryTransforms() {
        var service = new DirectoryMappingService();
        for (String transform : List.of("LOWERCASE", "UPPERCASE", "TRIM", "DICTIONARY")) {
            var id = rule("externalId", "id");
            id.put("transform", transform);
            assertThrows(RuntimeException.class, () -> service.validate("SCIM", List.of(id)));
        }
        var keepId = rule("externalId", "id");
        keepId.put("emptyPolicy", "KEEP");
        assertThrows(RuntimeException.class, () -> service.validate("SCIM", List.of(keepId)));
        var department = rule("departmentIds", "departments");
        department.put("transform", "LOWERCASE");
        assertThrows(
                RuntimeException.class,
                () ->
                        service.validate(
                                "LDAP", List.of(rule("externalId", "entryUUID"), department)));
    }

    private Map<String, Object> rule(String target, String path) {
        return new LinkedHashMap<>(
                Map.of(
                        "target",
                        target,
                        "sourcePath",
                        path,
                        "transform",
                        "NONE",
                        "emptyPolicy",
                        target.equals("externalId") ? "REJECT" : "KEEP"));
    }
}
