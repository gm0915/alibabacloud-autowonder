package com.aliyun.autowonder.agent;

import com.aliyun.autowonder.mcp.PlatformSkillCatalog;
import com.aliyun.autowonder.mcp.dto.PlatformSkillVO;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class ChiefEffectiveConfigResolverTest {
    // Exact installSpec emitted by PlatformSkillCatalog at frozen master
    // d308b6a4b6d9eff77d001d7fb2565417d18c525c, independent of mutable history/latest catalog.
    static Map<String, Object> frozenMasterAgentManagerConfig() {
        return Map.of("kind", "codex-skill", "id", "autowonder-agent-manager", "mcpServer", "autowonder",
                "tools", List.of("autowonder.create_agent", "autowonder.update_agent",
                        "autowonder.list_agents", "autowonder.get_agent",
                        "autowonder.bind_agent_memories", "autowonder.unbind_agent_memories",
                        "autowonder.bind_agent_environment_variables", "autowonder.unbind_agent_environment_variables"),
                "instructions", "Create, update, list and inspect AutoWonder digital workers from MCP clients, including memory and "
                        + "environment-variable bindings on the editing draft.");
    }

    @Test
    void frozenMasterAgentManagerRemainsUsableWithoutRewritingInstalledRow() {
        var oldConfig = frozenMasterAgentManagerConfig();
        var row = Map.<String, Object>of("id", 478L, "type", "SKILL", "name", "AutoWonder Digital Worker Manager", "config", oldConfig);
        var current = resolver();
        var effective = current.resolve(List.of(row));
        assertEquals(current.resolve(List.of()), effective);
        assertEquals(effective, current.resolve(List.of(row)), "Repeated composition must be stable");
        assertEquals(478L, row.get("id"));
        assertEquals(8, ((List<?>) oldConfig.get("tools")).size());
        assertFalse(((List<?>) oldConfig.get("tools")).contains("autowonder.list_runtimes"));
        assertFalse(((List<?>) oldConfig.get("tools")).contains("autowonder.create_managed_executor"));

        var custom = new LinkedHashMap<String, Object>(oldConfig);
        custom.put("instructions", "Keep my own workspace instructions");
        assertThrows(IllegalArgumentException.class, () -> current.resolve(List.of(
                Map.of("id", 478L, "type", "SKILL", "name", "Custom manager", "config", custom))));
        assertThrows(IllegalArgumentException.class, () -> current.resolve(List.of(
                Map.of("id", 478L, "type", "SKILL", "name", "Package manager", "packageOssRef", "workspace/custom.zip", "config", oldConfig))));
    }

    @Test
    void preTagsOfficialSourceUpgradesInMemoryWithoutChangingBindings() throws Exception {
        List<?> history;
        try (var input = getClass().getResourceAsStream("/agents/chief_official_skill_history.json")) {
            history = (List<?>) com.aliyun.autowonder.json.JSON.parse(new String(input.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8));
        }
        var entry = history.stream().map(v -> (Map<?,?>)v)
                .filter(v -> "bf58271dff5980cc9fd34e57070be30839eb5c91".equals(v.get("sourceCommit")))
                .findFirst().orElseThrow();
        var oldConfig = (Map<?,?>) entry.get("config");
        assertFalse(((List<?>)oldConfig.get("tools")).contains("autowonder.update_workitem_tags"));
        var oldRow = Map.<String,Object>of("id", 456L, "type", "SKILL", "name", "autowonder-workitem-operator", "config", oldConfig);
        var current = resolver();
        var upgraded = current.resolve(List.of(oldRow));
        assertEquals(current.resolve(List.of()), upgraded);
        assertEquals(upgraded, current.resolve(List.of(oldRow)), "Upgrade is deterministic and retry safe");
        assertEquals(456L, oldRow.get("id"));
        var workitem = upgraded.capabilities().stream().filter(c -> "official:autowonder-workitem-operator".equals(c.get("id"))).findFirst().orElseThrow();
        assertTrue(((List<?>)((Map<?,?>)workitem.get("config")).get("tools")).containsAll(
                List.of("autowonder.update_workitem_tags", "autowonder.start_workitem_clarification")));
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {
            PlatformSkillCatalog.OPTIMIZER_SKILL_ID, PlatformSkillCatalog.CONFIGURATION_GUIDE_SKILL_ID})
    void preservesCustomSkillByAliasingOnlyOfficialCopy(String key) {
        var custom = Map.<String,Object>of("id", 457L, "type", "SKILL", "name", key,
                "packageOssRef", "workspace/custom.zip", "config", Map.of("id", key, "instructions", "My optimization rules"));
        var resolved = resolver().resolve(List.of(custom));
        assertTrue(resolved.capabilities().contains(custom));
        assertEquals("platform-" + key, resolved.capabilities().stream()
                .filter(c -> ("official:"+key).equals(c.get("id"))).findFirst().orElseThrow().get("name"));
    }

    @Test
    void recognizesPublishedHistoricalDefinitionsWithoutRevivingRemovedSkills() throws Exception {
        var catalog = new PlatformSkillCatalog().list();
        List<?> history;
        try (var input = getClass().getResourceAsStream("/agents/chief_official_skill_history.json")) {
            history = (List<?>) com.aliyun.autowonder.json.JSON.parse(
                    new String(input.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8));
        }
        assertFalse(history.isEmpty());
        for (var item : history) {
            var entry = (Map<?, ?>) item;
            assertTrue(entry.get("sourceCommit").toString().matches("[0-9a-f]{40}"));
            var config = (Map<?, ?>) entry.get("config");
            var legacy = Map.<String, Object>of("id", 9L, "type", "SKILL", "name", "historical-copy", "config", config);
            var current = new ChiefEffectiveConfigResolver("agent", "soul", catalog);
            assertEquals(current.resolve(List.of()), current.resolve(List.of(legacy)), config.get("id").toString());
            var removed = new ChiefEffectiveConfigResolver("agent", "soul", catalog.stream()
                    .filter(s -> !s.getId().equals(config.get("id"))).toList());
            assertEquals(removed.resolve(List.of()), removed.resolve(List.of(legacy)));
            var custom = new LinkedHashMap<String, Object>();
            config.forEach((key, value) -> custom.put(key.toString(), value));
            custom.put("instructions", "Space-owned custom instruction");
            assertThrows(IllegalArgumentException.class, () -> removed.resolve(List.of(
                    Map.of("id", 9L, "type", "SKILL", "name", "custom", "config", custom))));
        }
    }

    @Test
    void reusesExactLegacyOfficialDefinitionsWithoutMutatingTheirRows() {
        var catalog = new PlatformSkillCatalog();
        var legacy = catalog.list().stream().map(s -> {
            var row = new LinkedHashMap<String, Object>();
            row.put("id", 100L + catalog.list().indexOf(s));
            row.put("type", "SKILL");
            row.put("name", s.getName());
            row.put("config", com.aliyun.autowonder.json.JSON.parse(s.getInstallSpec()));
            return (Map<String, Object>) row;
        }).toList();
        var resolver = new ChiefEffectiveConfigResolver("agent", "soul", catalog.list());
        assertEquals(resolver.resolve(List.of()), resolver.resolve(legacy));
        assertEquals(100L, legacy.get(0).get("id"));
        assertEquals(catalog.list().get(0).getName(), legacy.get(0).get("name"));
    }

    @Test
    void doesNotTreatMatchingDisplayNameAsOfficialOwnership() {
        var catalog = new PlatformSkillCatalog();
        var extra = Map.<String, Object>of("id", 77L, "type", "SKILL", "name", catalog.list().get(0).getName(),
                "config", Map.of("instructions", "space-specific instructions"));
        var result = new ChiefEffectiveConfigResolver("agent", "soul", catalog.list()).resolve(List.of(extra));
        assertEquals(catalog.list().size() + 1, result.capabilities().size());
        assertTrue(result.capabilities().contains(extra));
    }

    @Test
    void changedDefinitionWithOfficialKeyIsNotSilentlyRemoved() {
        var skill = new PlatformSkillCatalog().list().get(0);
        var extra = Map.<String, Object>of("id", 77L, "type", "SKILL", "name", "custom-name",
                "config", Map.of("id", skill.getId(), "instructions", "custom definition"));
        assertThrows(IllegalArgumentException.class, () -> resolver().resolve(List.of(extra)));
    }

    @Test
    void packageBackedExtensionCannotBeDiscardedAsAnOfficialCopy() {
        var skill = new PlatformSkillCatalog().list().get(0);
        var extra = Map.<String, Object>of("id", 77L, "type", "SKILL", "name", skill.getName(),
                "packageOssRef", "private/custom.zip", "config", com.aliyun.autowonder.json.JSON.parse(skill.getInstallSpec()));
        assertThrows(IllegalArgumentException.class, () -> resolver().resolve(List.of(extra)));
    }
    @Test
    void addingTheDirectorySkillKeepsCustomNamesAndDefinitionsUsable() {
        String directory = "autowonder-user-directory";
        var catalog = new PlatformSkillCatalog().list();
        var before = new ChiefEffectiveConfigResolver("agent", "soul", catalog.stream()
                .filter(skill -> !directory.equals(skill.getId())).toList());
        var after = new ChiefEffectiveConfigResolver("agent", "soul", catalog);
        var custom = Map.<String, Object>of("id", 77L, "type", "SKILL", "name", directory,
                "config", Map.of("instructions", "Workspace-owned directory"));
        var customWithId = Map.<String, Object>of("id", 78L, "type", "SKILL", "name", "custom-people",
                "config", Map.of("id", directory, "instructions", "Workspace-owned contacts"));
        var extensions = List.of(custom, customWithId);
        assertTrue(before.resolve(extensions).capabilities().containsAll(extensions));
        var upgraded = after.resolve(extensions);
        assertTrue(upgraded.capabilities().containsAll(extensions));
        assertTrue(upgraded.capabilities().stream().anyMatch(entry ->
                ("official:" + directory).equals(entry.get("id"))
                        && ("platform-" + directory).equals(entry.get("name"))));
    }

    @Test
    void suppliesOfficialCapabilitiesWithoutWorkspaceCopies() {
        var catalog = new PlatformSkillCatalog();
        var result = new ChiefEffectiveConfigResolver("official agent", "official soul", catalog.list())
                .resolve(List.of());
        assertEquals(catalog.list().size(), result.capabilities().size());
        assertTrue(result.systemPrompt().contains("official agent"));
        assertTrue(result.systemPrompt().contains("official soul"));
        assertTrue(result.capabilities().stream().allMatch(c -> "SKILL".equals(c.get("type"))));
        assertTrue(result.capabilities().stream().allMatch(c -> c.get("id").toString().startsWith("official:")));
    }

    @Test
    void executionApprovalCapabilityIsSuppliedAndRefreshedWithoutWorkspaceBindings() {
        var catalog = new PlatformSkillCatalog().list();
        var withoutApproval = catalog.stream()
                .filter(skill -> !PlatformSkillCatalog.EXECUTION_APPROVAL_SKILL_ID.equals(skill.getId())).toList();
        var before = new ChiefEffectiveConfigResolver("agent", "soul", withoutApproval).resolve(List.of());
        var current = new ChiefEffectiveConfigResolver("agent", "soul", catalog).resolve(List.of());
        var capability = current.capabilities().stream()
                .filter(value -> ("official:" + PlatformSkillCatalog.EXECUTION_APPROVAL_SKILL_ID).equals(value.get("id")))
                .findFirst().orElseThrow();
        assertEquals(Boolean.TRUE, capability.get("required"));
        assertTrue(((Map<?, ?>) capability.get("config")).get("instructions").toString()
                .contains("autowonder.propose_platform_actions"));
        assertNotEquals(before.officialFingerprint(), current.officialFingerprint());
        assertNotEquals(before.systemPrompt(), current.systemPrompt());
    }

    @Test
    void executionApprovalInstructionChangeRefreshesTheOfficialFingerprint() {
        var catalog = new ArrayList<>(new PlatformSkillCatalog().list());
        var before = new ChiefEffectiveConfigResolver("agent", "soul", catalog).resolve(List.of());
        var skill = catalog.stream()
                .filter(value -> PlatformSkillCatalog.EXECUTION_APPROVAL_SKILL_ID.equals(value.getId()))
                .findFirst().orElseThrow();
        var changedConfig = new LinkedHashMap<>(com.aliyun.autowonder.json.JSON.parseObject(skill.getInstallSpec()));
        changedConfig.put("instructions", changedConfig.get("instructions") + "\nOfficial instruction update.");
        catalog.set(catalog.indexOf(skill), new PlatformSkillVO(skill.getId(), skill.getType(), skill.getName(),
                skill.getDescription(), com.aliyun.autowonder.json.JSON.toJSONString(changedConfig)));
        var after = new ChiefEffectiveConfigResolver("agent", "soul", catalog).resolve(List.of());
        assertNotEquals(before.officialFingerprint(), after.officialFingerprint());
        assertNotEquals(before.systemPrompt(), after.systemPrompt());
    }

    @Test
    void preservesAndSnapshotsWorkspaceMcpWithoutIncludingSecretsInOfficialFingerprint() {
        var resolver = resolver();
        var config = new LinkedHashMap<String, Object>(Map.of("url", "https://extension.example.test"));
        var extension = new LinkedHashMap<String, Object>(Map.of("id", 71L, "type", "MCP", "name", "workspace-tools", "config", config));
        var result = resolver.resolve(List.of(extension));
        assertEquals(resolver.resolve(List.of()).officialFingerprint(), result.officialFingerprint());
        config.put("url", "https://changed.example.test");
        var copied = result.capabilities().stream().filter(c -> Long.valueOf(71).equals(c.get("id"))).findFirst().orElseThrow();
        assertEquals("https://extension.example.test", ((Map<?, ?>) copied.get("config")).get("url"));
        assertThrows(UnsupportedOperationException.class, () -> result.capabilities().clear());
        assertThrows(UnsupportedOperationException.class, () -> copied.clear());
    }

    @Test
    void fingerprintIsStableAcrossCatalogAndJsonObjectOrdering() {
        var a = new PlatformSkillVO("one", "CODEX_SKILL", "One", "desc", "{\"tools\":[\"a\"],\"kind\":\"codex-skill\"}");
        var b = new PlatformSkillVO("two", "CODEX_SKILL", "Two", "desc", "{\"kind\":\"codex-skill\"}");
        var reordered = new PlatformSkillVO("one", "CODEX_SKILL", "One", "desc", "{\"kind\":\"codex-skill\",\"tools\":[\"a\"]}");
        assertEquals(new ChiefEffectiveConfigResolver("agent", "soul", List.of(a,b)).resolve(List.of()).officialFingerprint(),
                new ChiefEffectiveConfigResolver("agent", "soul", List.of(b,reordered)).resolve(List.of()).officialFingerprint());
    }

    @Test
    void toolOnlyChangeChangesIdentityWithoutAnAgentVersionChange() {
        var skills = new ArrayList<>(new PlatformSkillCatalog().list());
        var before = new ChiefEffectiveConfigResolver("agent", "soul", skills).resolve(List.of());
        var old = skills.get(0);
        skills.set(0, new PlatformSkillVO(old.getId(), old.getType(), old.getName(), old.getDescription(),
                old.getInstallSpec().replace("autowonder.create_workitem", "autowonder.new_test_tool")));
        var after = new ChiefEffectiveConfigResolver("agent", "soul", skills).resolve(List.of());
        assertNotEquals(before.officialFingerprint(), after.officialFingerprint());
        assertNotEquals(before.systemPrompt(), after.systemPrompt());
    }

    @Test
    void doesNotSilentlyDiscardConflictingWorkspaceMcp() {
        assertThrows(IllegalArgumentException.class, () -> resolver().resolve(List.of(
                Map.of("id", 42L, "type", "MCP", "name", "autowonder", "config", Map.of()))));
    }

    @Test
    void rejectsDuplicateOfficialKeysAndBlankIdentity() {
        var first = new PlatformSkillCatalog().list().get(0);
        assertThrows(IllegalArgumentException.class, () -> new ChiefEffectiveConfigResolver("a", "s", List.of(first, first)));
        assertThrows(IllegalArgumentException.class, () -> new ChiefEffectiveConfigResolver(" ", "s", List.of(first)));
    }

    private ChiefEffectiveConfigResolver resolver() {
        return new ChiefEffectiveConfigResolver("agent", "soul", new PlatformSkillCatalog().list());
    }
}
