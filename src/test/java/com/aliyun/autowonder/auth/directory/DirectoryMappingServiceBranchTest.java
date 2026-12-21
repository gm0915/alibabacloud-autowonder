package com.aliyun.autowonder.auth.directory;

import static org.junit.jupiter.api.Assertions.*;

import com.aliyun.autowonder.common.error.BizException;
import com.aliyun.autowonder.common.error.ErrorCode;

import org.junit.jupiter.api.Test;

import java.util.*;

/** Branch coverage for mapping validation, transforms, selectors and extension URN reads. */
class DirectoryMappingServiceBranchTest {
    private final DirectoryMappingService service = new DirectoryMappingService();

    @Test
    void targetsAreSortedAndExcludeGroupTargetOnlyForScim() {
        var scim = service.targets("SCIM");
        assertFalse(scim.contains("groupIds"));
        assertTrue(scim.contains("externalId"));
        assertEquals(scim.stream().sorted().toList(), scim);
        assertEquals(7, scim.size());

        var ldap = service.targets("LDAP");
        assertTrue(ldap.contains("groupIds"));
        assertEquals(8, ldap.size());
        assertEquals(ldap.stream().sorted().toList(), ldap);
    }

    @Test
    void validateRejectsStructuralAndPolicyProblems() {
        assertThrows(BizException.class, () -> service.validate("SCIM", null));
        assertThrows(
                BizException.class,
                () ->
                        service.validate(
                                "SCIM",
                                Collections.<Map<String, Object>>nCopies(
                                        9, rule("externalId", "id"))));
        assertThrows(
                BizException.class,
                () -> service.validate("SCIM", List.of(rule("status", "active"))));
        assertThrows(
                BizException.class,
                () ->
                        service.validate(
                                "SCIM",
                                List.of(rule("externalId", "id"), rule("externalId", "id"))));
        assertThrows(
                BizException.class,
                () -> service.validate("SCIM", List.of(rule("externalId", null))));
        assertThrows(
                BizException.class,
                () -> service.validate("SCIM", List.of(rule("externalId", "   "))));
        assertThrows(
                BizException.class,
                () -> service.validate("SCIM", List.of(rule("externalId", "x".repeat(513)))));
        assertThrows(
                BizException.class,
                () -> service.validate("SCIM", List.of(rule("externalId", "id"), rule("email", "userPassword"))));
        assertThrows(
                BizException.class,
                () -> service.validate("SCIM", List.of(rule("email", "mail"))));
        assertThrows(
                BizException.class,
                () ->
                        service.validate(
                                "SCIM",
                                List.of(
                                        rule("externalId", "id"),
                                        with(rule("email", "mail"), "transform", "BOGUS"))));
        assertThrows(
                BizException.class,
                () ->
                        service.validate(
                                "SCIM",
                                List.of(
                                        rule("externalId", "id"),
                                        with(rule("email", "mail"), "emptyPolicy", "BOGUS"))));
        assertThrows(
                BizException.class,
                () ->
                        service.validate(
                                "SCIM",
                                List.of(
                                        rule("externalId", "id"),
                                        with(rule("departmentIds", "depts"), "transform", "TRIM"))));

        var defaultValue = rule("email", "mail");
        defaultValue.put("defaultValue", "fallback@x.test");
        service.validate("SCIM", List.of(rule("externalId", "id"), defaultValue));
        assertThrows(
                BizException.class,
                () ->
                        service.validate(
                                "SCIM",
                                List.of(
                                        rule("externalId", "id"),
                                        with(
                                                rule("departmentIds", "depts"),
                                                "defaultValue",
                                                "fallback"))));

        var externalIdWithoutPolicy = rule("externalId", "id");
        externalIdWithoutPolicy.remove("emptyPolicy");
        service.validate("SCIM", List.of(externalIdWithoutPolicy));
        var required = rule("externalId", "id");
        required.put("emptyPolicy", "REQUIRED");
        service.validate("SCIM", List.of(required));
        for (String transform : List.of("NONE", "TRIM", "LOWERCASE", "UPPERCASE", "DICTIONARY")) {
            var mail = rule("email", "mail");
            mail.put("transform", transform);
            service.validate("SCIM", List.of(rule("externalId", "id"), mail));
        }
    }

    @Test
    void normalizeRulesMigratesDisplayNameWithoutMutatingInput() {
        assertThrows(BizException.class, () -> service.normalizeRules(null));
        var original = new LinkedHashMap<String, Object>();
        original.put("target", "displayName");
        original.put("sourcePath", "name");
        var input = List.<Map<String, Object>>of(original);

        var normalized = service.normalizeRules(input);

        assertEquals(1, normalized.size());
        assertEquals("nickname", normalized.get(0).get("target"));
        assertEquals("displayName", original.get("target"));
        assertNotSame(original, normalized.get(0));
    }

    @Test
    void applyHandlesLdapCaseInsensitivePathsAndScalarCollections() {
        var mapped =
                service.apply(
                        "LDAP", List.of(rule("externalId", "ID")), Map.of("id", "u1"));
        assertEquals("u1", mapped.get("externalId"));

        var ad =
                service.apply(
                        "AD", List.of(rule("externalId", "ObjectGUID")), Map.of("objectguid", "g1"));
        assertEquals("g1", ad.get("externalId"));

        var single = rule("nickname", "name");
        single.put("transform", "TRIM");
        Map<String, Object> input = new LinkedHashMap<>();
        input.put("id", "u1");
        input.put("name", List.of("  Single  "));
        var trimmed = service.apply("LDAP", List.of(rule("externalId", "id"), single), input);
        assertEquals("Single", trimmed.get("nickname"));

        input.put("name", List.of());
        var clearNickname = rule("nickname", "name");
        clearNickname.put("emptyPolicy", "CLEAR");
        var cleared =
                service.apply(
                        "LDAP", List.of(rule("externalId", "id"), clearNickname), input);
        assertTrue(cleared.containsKey("nickname"));
        assertNull(cleared.get("nickname"));

        var kept = service.apply("LDAP", List.of(rule("externalId", "id"), single), input);
        assertFalse(kept.containsKey("nickname"));

        input.put("name", List.of("one", "two"));
        assertThrows(
                BizException.class,
                () -> service.apply("LDAP", List.of(rule("externalId", "id"), single), input));
    }

    @Test
    void applyAppliesEmptyPoliciesAndDefaults() {
        Map<String, Object> input = new LinkedHashMap<>();
        input.put("id", "u1");
        input.put("name", null);

        var required = rule("email", "name");
        required.put("emptyPolicy", "REQUIRED");
        assertThrows(
                BizException.class,
                () ->
                        service.apply(
                                "LDAP", List.of(rule("externalId", "id"), required), input));

        var reject = rule("email", "name");
        reject.put("emptyPolicy", "REJECT");
        assertThrows(
                BizException.class,
                () ->
                        service.apply(
                                "LDAP", List.of(rule("externalId", "id"), reject), input));

        var withDefault = rule("email", "name");
        withDefault.put("emptyPolicy", "DEFAULT");
        withDefault.put("defaultValue", "fallback@x.test");
        var defaulted =
                service.apply(
                        "LDAP", List.of(rule("externalId", "id"), withDefault), input);
        assertEquals("fallback@x.test", defaulted.get("email"));

        var defaultWithoutValue = rule("email", "name");
        defaultWithoutValue.put("emptyPolicy", "DEFAULT");
        var nullDefault =
                service.apply(
                        "LDAP",
                        List.of(rule("externalId", "id"), defaultWithoutValue),
                        input);
        assertTrue(nullDefault.containsKey("email"));
        assertNull(nullDefault.get("email"));

        var keep = rule("email", "name");
        keep.put("emptyPolicy", "KEEP");
        assertFalse(
                service.apply("LDAP", List.of(rule("externalId", "id"), keep), input)
                        .containsKey("email"));
    }

    @Test
    void applyHandlesMultiValueTargetsAndRejectsWrongShapes() {
        var dept = rule("departmentIds", "dept");
        dept.put("emptyPolicy", "CLEAR");
        Map<String, Object> input = new LinkedHashMap<>();
        input.put("id", "u1");
        input.put("dept", null);
        var nullMulti = service.apply("LDAP", List.of(rule("externalId", "id"), dept), input);
        assertEquals(List.of(), nullMulti.get("departmentIds"));

        input.put("dept", List.of());
        var emptyMulti = service.apply("LDAP", List.of(rule("externalId", "id"), dept), input);
        assertEquals(List.of(), emptyMulti.get("departmentIds"));

        var keepDept = rule("departmentIds", "dept");
        keepDept.put("emptyPolicy", "KEEP");
        input.put("dept", List.of());
        assertFalse(
                service.apply("LDAP", List.of(rule("externalId", "id"), keepDept), input)
                        .containsKey("departmentIds"));

        input.put("dept", List.<Object>of(1, "1", 2));
        var distinct =
                service.apply("LDAP", List.of(rule("externalId", "id"), keepDept), input);
        assertEquals(List.of("1", "2"), distinct.get("departmentIds"));

        input.put("dept", "scalar");
        assertThrows(
                BizException.class,
                () ->
                        service.apply(
                                "LDAP", List.of(rule("externalId", "id"), keepDept), input));

        input.put("dept", List.<Object>of(Map.of("k", "v")));
        assertThrows(
                BizException.class,
                () ->
                        service.apply(
                                "LDAP", List.of(rule("externalId", "id"), keepDept), input));
    }

    @Test
    void applyRejectsNonScalarProfileValuesAndMissingExternalId() {
        var nickname = rule("nickname", "flag");
        Map<String, Object> input = new LinkedHashMap<>();
        input.put("id", "u1");
        input.put("flag", Boolean.TRUE);
        assertThrows(
                BizException.class,
                () ->
                        service.apply(
                                "LDAP", List.of(rule("externalId", "id"), nickname), input));

        var missingId = new LinkedHashMap<String, Object>();
        missingId.put("other", "x");
        assertThrows(
                BizException.class,
                () ->
                        service.apply(
                                "LDAP", List.of(rule("externalId", "missing")), missingId));

        assertThrows(
                BizException.class,
                () -> service.apply("LDAP", List.of(rule("externalId", "id")), Map.of("id", "  ")));
        assertThrows(
                BizException.class,
                () ->
                        service.apply(
                                "LDAP",
                                List.of(rule("externalId", "id")),
                                Map.of("id", "x".repeat(256))));

        var numeric = service.apply("LDAP", List.of(rule("externalId", "id")), Map.of("id", 123));
        assertEquals("123", numeric.get("externalId"));
    }

    @Test
    void applyTransformsValuesAndDictionaries() {
        Map<String, Object> input = new LinkedHashMap<>();
        input.put("id", "u1");
        input.put("name", "  MixedCase  ");

        var trim = rule("nickname", "name");
        trim.put("transform", "TRIM");
        assertEquals(
                "MixedCase",
                service.apply("LDAP", List.of(rule("externalId", "id"), trim), input)
                        .get("nickname"));

        var lower = rule("nickname", "name");
        lower.put("transform", "LOWERCASE");
        assertEquals(
                "  mixedcase  ",
                service.apply("LDAP", List.of(rule("externalId", "id"), lower), input)
                        .get("nickname"));

        var upper = rule("nickname", "name");
        upper.put("transform", "UPPERCASE");
        assertEquals(
                "  MIXEDCASE  ",
                service.apply("LDAP", List.of(rule("externalId", "id"), upper), input)
                        .get("nickname"));

        input.put("name", "M");
        var dictionary = rule("nickname", "name");
        dictionary.put("transform", "DICTIONARY");
        dictionary.put("dictionary", Map.of("M", "Manager"));
        assertEquals(
                "Manager",
                service.apply("LDAP", List.of(rule("externalId", "id"), dictionary), input)
                        .get("nickname"));

        input.put("name", "X");
        var missingKey =
                service.apply("LDAP", List.of(rule("externalId", "id"), dictionary), input);
        assertTrue(missingKey.containsKey("nickname"));
        assertNull(missingKey.get("nickname"));

        var nonMapDictionary = rule("nickname", "name");
        nonMapDictionary.put("transform", "DICTIONARY");
        nonMapDictionary.put("dictionary", "not-a-map");
        input.put("name", "M");
        var nonMap =
                service.apply(
                        "LDAP", List.of(rule("externalId", "id"), nonMapDictionary), input);
        assertTrue(nonMap.containsKey("nickname"));
        assertNull(nonMap.get("nickname"));

        var none = rule("nickname", "name");
        input.put("name", "  Keep  ");
        assertEquals(
                "  Keep  ",
                service.apply("LDAP", List.of(rule("externalId", "id"), none), input)
                        .get("nickname"));
    }

    @Test
    void readSupportsExactKeysCollectionsAndMissingPaths() {
        Map<String, Object> dotted = new LinkedHashMap<>();
        dotted.put("a.b", "direct");
        assertEquals("direct", service.read(dotted, "a.b"));
        assertSame(dotted, service.read(dotted, ""));
        assertSame(dotted, service.read(dotted, null));
        assertSame(dotted, service.readValue(dotted, null));

        var items =
                List.of(
                        Map.<String, Object>of("tags", List.of("a", "b")),
                        Map.<String, Object>of("tags", List.of("c")));
        assertEquals(List.of("a", "b", "c"), service.read(items, "tags"));

        var missingItems = List.of(Map.<String, Object>of("x", 1));
        assertNotNull(service.read(missingItems, "y"));
        assertNull(service.readValue(missingItems, "y"));
        assertSame(service.read(missingItems, "y"), service.read(missingItems, "z"));

        var mixedItems = List.<Object>of("scalar", Map.<String, Object>of("name", "v"));
        assertEquals(List.of("v"), service.read(mixedItems, "name"));

        assertNull(service.readValue(null, "name"));
        assertNull(service.readValue("scalar", "name"));
        assertNull(service.readValue(Map.of("x", 1), "missing"));
        assertEquals("v", service.read(Map.of("a", Map.of("b", "v")), "a.b"));
    }

    @Test
    void readSupportsSelectorsIncludingPrimaryAndMalformedBrackets() {
        var emails =
                List.of(
                        Map.<String, Object>of("type", "home", "value", "home@x.test"),
                        Map.<String, Object>of("type", "work", "value", "work@x.test"));
        var map = Map.<String, Object>of("emails", emails);
        assertEquals(
                List.of("work@x.test"), service.read(map, "emails[type eq \"work\"].value"));

        var phones =
                List.of(
                        Map.<String, Object>of("primary", false, "value", "222"),
                        Map.<String, Object>of("primary", true, "value", "111"));
        assertEquals(
                List.of("111"),
                service.read(Map.of("phoneNumbers", phones), "phoneNumbers[primary].value"));

        var missingField = Map.<String, Object>of("other", List.of());
        assertNull(
                service.readValue(missingField, "emails[type eq \"work\"].value"));

        Map<String, Object> nullEmails = new LinkedHashMap<>();
        nullEmails.put("emails", null);
        assertNull(service.readValue(nullEmails, "emails[type eq \"work\"].value"));

        assertNull(
                service.readValue(
                        Map.of("emails", "not-a-collection"),
                        "emails[type eq \"work\"].value"));
        assertNull(service.readValue(Map.of("emails", emails), "emails[foo]"));

        var nonMapItems =
                List.<Object>of(
                        "raw", Map.<String, Object>of("type", "work", "value", "selected"));
        assertEquals(
                List.of("selected"),
                service.read(
                        Map.of("emails", nonMapItems),
                        "emails[type eq \"work\"].value"));

        assertEquals(
                List.of("x"),
                service.read(
                        Map.of(
                                "emails",
                                List.of(
                                        Map.of(
                                                "type",
                                                "a.b",
                                                "value",
                                                "x"))),
                        "emails[type eq \"a.b\"].value"));
    }

    @Test
    void readSupportsExtensionUrnAndDottedNamespaceEntries() {
        var manager = Map.<String, Object>of("value", "m1");
        var enterprise = Map.<String, Object>of("manager", manager);
        var scim = Map.<String, Object>of(ScimService.ENTERPRISE, enterprise);
        assertEquals(
                "m1",
                service.readValue(scim, ScimService.ENTERPRISE + ":manager.value"));

        var dotted = Map.<String, Object>of("my.ext", Map.<String, Object>of("name", "v"));
        assertEquals("v", service.readValue(dotted, "my.ext.name"));
    }

    @Test
    void textAndInvalidExceptionExposeMappingDefaults() {
        assertNull(DirectoryMappingService.text(null));
        assertEquals("5", DirectoryMappingService.text(5));
        BizException error = DirectoryMappingService.invalid();
        assertEquals(ErrorCode.FEDERATION_CONFIG_INVALID.getCode(), error.getCode());
    }

    private static Map<String, Object> rule(String target, String sourcePath) {
        var rule = new LinkedHashMap<String, Object>();
        rule.put("target", target);
        rule.put("sourcePath", sourcePath);
        rule.put("transform", "NONE");
        rule.put("emptyPolicy", "externalId".equals(target) ? "REJECT" : "KEEP");
        return rule;
    }

    private static Map<String, Object> with(
            Map<String, Object> rule, String key, Object value) {
        rule.put(key, value);
        return rule;
    }
}
