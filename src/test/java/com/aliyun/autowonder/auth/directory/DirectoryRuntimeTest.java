package com.aliyun.autowonder.auth.directory;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

class DirectoryRuntimeTest {
    @Test
    void hierarchyRejectsCyclesAndMissingParentsBeforePublishing() {
        var root = org("root", null);
        var leaf = org("leaf", "root");
        assertDoesNotThrow(() -> DirectoryPublishService.validateTree(List.of(root, leaf)));
        root.setParentExternalId("leaf");
        assertThrows(
                RuntimeException.class,
                () -> DirectoryPublishService.validateTree(List.of(root, leaf)));
        root.setParentExternalId("missing");
        assertThrows(
                RuntimeException.class,
                () -> DirectoryPublishService.validateTree(List.of(root, leaf)));
    }

    @Test
    void adGuidUsesMicrosoftMixedEndianRepresentation() {
        assertEquals(
                "00112233-4455-6677-8899-aabbccddeeff",
                LdapDirectoryPullService.guid(
                        HexFormat.of().parseHex("33221100554477668899aabbccddeeff")));
    }

    @Test
    void scimMemberRemoveIsTargetedAndDoesNotTouchOtherAttributes() {
        var raw = new LinkedHashMap<String, Object>();
        raw.put("displayName", "Team");
        raw.put("members", new ArrayList<>(List.of(Map.of("value", "u1"), Map.of("value", "u2"))));
        ScimService.applyPatch("Groups", raw, "remove", "members[value eq \"u1\"]", null);
        assertEquals(List.of(Map.of("value", "u2")), raw.get("members"));
        assertEquals("Team", raw.get("displayName"));
    }

    @Test
    void scimNestedPatchPreservesSiblingAttributesAndRejectsReadOnlyGroups() {
        var raw = new LinkedHashMap<String, Object>();
        raw.put("name", Map.of("givenName", "Before", "familyName", "Preserved"));
        ScimService.applyPatch("Users", raw, "replace", "name.givenName", "After");
        assertEquals(Map.of("givenName", "After", "familyName", "Preserved"), raw.get("name"));
        assertThrows(
                ScimException.class,
                () -> ScimService.applyPatch("Users", raw, "replace", "groups", List.of()));
    }

    private DirectoryObjectDO org(String id, String parent) {
        var d = new DirectoryObjectDO();
        d.setObjectType("ORG");
        d.setExternalId(id);
        d.setParentExternalId(parent);
        return d;
    }
}
