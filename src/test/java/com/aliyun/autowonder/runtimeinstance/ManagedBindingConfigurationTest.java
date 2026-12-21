package com.aliyun.autowonder.runtimeinstance;

import com.aliyun.autowonder.executor.ExecutorDO;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class ManagedBindingConfigurationTest {

    private static ExecutorDO binding(String concurrency) {
        ExecutorDO binding = new ExecutorDO();
        binding.setId(20L);
        binding.setTenantId(7L);
        binding.setProviderId("qoder");
        binding.setConfigVersion(3);
        binding.setLaunchConfig("{\"memoryMode\":\"none\",\"maxConcurrentDispatches\":" + concurrency
                + ",\"model\":\"auto\",\"reasoningEffort\":\"medium\",\"contextWindow\":\"260000\"}");
        return binding;
    }

    private static ExecutorDO frozen(String concurrency, int ceiling) {
        ExecutorDO binding = binding(concurrency);
        binding.setLaunchConfig(ManagedBindingConfiguration.withFrozenCeiling(binding.getLaunchConfig(), ceiling));
        return binding;
    }

    private static int concurrency(String configJson) {
        try {
            return new ObjectMapper().readTree(configJson).path("maxConcurrentDispatches").asInt();
        } catch (Exception invalid) {
            throw new AssertionError(invalid);
        }
    }

    @Test
    void protectedConfigUsesTheCeilingFrozenIntoTheSavedVersion() {
        assertEquals(10, concurrency(ManagedBindingConfiguration.of(frozen("9999", 10)).configJson()));
        assertEquals(9999, concurrency(ManagedBindingConfiguration.of(frozen("9999", 9999)).configJson()));
        assertEquals(5, concurrency(ManagedBindingConfiguration.of(frozen("5", 10)).configJson()));
        assertEquals(5, concurrency(ManagedBindingConfiguration.of(frozen("5", 9999)).configJson()));
    }

    @Test
    void protectedConfigStaysByteStableAcrossRepeatedReadsOfOneVersion() {
        ExecutorDO binding = frozen("9999", 10);
        var first = ManagedBindingConfiguration.of(binding);
        // No instance release participates in the bytes: this config version cannot move on upgrade.
        var second = ManagedBindingConfiguration.of(binding);
        assertEquals(10, concurrency(second.configJson()));
        assertEquals(first.configSha256(), second.configSha256());
        assertEquals(first.configRef(), second.configRef());
        assertNotEquals(ManagedBindingConfiguration.of(frozen("9999", 9999)).configSha256(), first.configSha256());
    }

    @Test
    void legacyBindingsWithoutTheAnnotationKeepTheConservativeLimit() {
        assertEquals(10, concurrency(ManagedBindingConfiguration.of(binding("9999")).configJson()));
        assertEquals(5, concurrency(ManagedBindingConfiguration.of(binding("5")).configJson()));
    }

    @Test
    void bindingWithoutSavedConcurrencyResolvesTheDefaultInItsProtectedVersion() {
        ExecutorDO binding = new ExecutorDO();
        binding.setId(20L);
        binding.setTenantId(7L);
        binding.setProviderId("qoder");
        binding.setConfigVersion(3);
        binding.setLaunchConfig("{\"model\":\"auto\"}");

        var first = ManagedBindingConfiguration.of(binding);

        assertEquals(10, concurrency(first.configJson()));
        assertEquals("platform", memoryMode(first.configJson()));
        assertEquals("binding:20:3", first.configRef());
        // The missing value resolves deterministically, so this config version keeps one payload.
        assertEquals(first.configSha256(), ManagedBindingConfiguration.of(binding).configSha256());
    }

    private static String memoryMode(String configJson) {
        try {
            return new ObjectMapper().readTree(configJson).path("memoryMode").asText();
        } catch (Exception invalid) {
            throw new AssertionError(invalid);
        }
    }

    @Test
    void qcaBindingsDefaultToTheFullRangeWithoutAnAnnotation() {
        ExecutorDO qca = binding("9999");
        qca.setProviderId("qca");
        assertEquals(9999, concurrency(ManagedBindingConfiguration.of(qca).configJson()));
    }

    @Test
    void frozenCeilingAnnotationPreservesTheSavedConfigFields() {
        String merged = ManagedBindingConfiguration.withFrozenCeiling(binding("9999").getLaunchConfig(), 10);
        try {
            var tree = new ObjectMapper().readTree(merged);
            assertEquals(10, tree.path("managedConcurrencyCeiling").asInt());
            assertEquals(9999, tree.path("maxConcurrentDispatches").asInt());
            assertEquals("auto", tree.path("model").asText());
        } catch (Exception invalid) {
            throw new AssertionError(invalid);
        }
        assertNull(ManagedBindingConfiguration.withFrozenCeiling(null, 10));
        assertEquals("   ", ManagedBindingConfiguration.withFrozenCeiling("   ", 10));
        assertEquals("[1,2]", ManagedBindingConfiguration.withFrozenCeiling("[1,2]", 10));
        assertEquals("{bad", ManagedBindingConfiguration.withFrozenCeiling("{bad", 10));
    }
}
