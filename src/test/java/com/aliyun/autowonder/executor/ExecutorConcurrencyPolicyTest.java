package com.aliyun.autowonder.executor;

import com.aliyun.autowonder.websocket.PresenceManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ExecutorConcurrencyPolicyTest {

    private PresenceManager presence;
    private ExecutorConcurrencyPolicy policy;

    @BeforeEach
    void setUp() {
        presence = mock(PresenceManager.class);
        policy = new ExecutorConcurrencyPolicy();
        policy.setPresence(presence);
    }

    private ExecutorDO executor(String clientKind, String managementMode, String providerId, String launchConfig) {
        ExecutorDO executor = new ExecutorDO();
        executor.setId(9L);
        executor.setTenantId(100L);
        executor.setClientKind(clientKind);
        executor.setManagementMode(managementMode);
        executor.setProviderId(providerId);
        executor.setLaunchConfig(launchConfig);
        return executor;
    }

    private PresenceManager.ExecutorPresence live(boolean online, String... features) {
        return new PresenceManager.ExecutorPresence(online, Set.of(features), "0.3.49", null);
    }

    @Test
    void qcaBindingsAlwaysUseTheFullRange() {
        ExecutorDO qca = executor("QODER_CLOUD_AGENT", "managed", "qca", null);
        assertEquals(9999, policy.ceiling(qca));
        assertEquals(9999, policy.managedCeiling(qca, "0.4.6"));
    }

    @Test
    void onlineLegacyExecutorFollowsTheReportedFeature() {
        ExecutorDO legacy = executor("QODER_CLI", "legacy", "qoder", null);
        when(presence.presenceState(9L)).thenReturn(live(true, ExecutorConcurrencyPolicy.FEATURE));
        assertEquals(9999, policy.ceiling(legacy));

        when(presence.presenceState(9L)).thenReturn(live(true, "TASK_MODEL_SELECTION_V1"));
        assertEquals(10, policy.ceiling(legacy));
    }

    @Test
    void offlineLegacyExecutorUsesThePinnedRelease() {
        ExecutorDO legacy = executor("QODER_CLI", "legacy", "qoder",
                "{\"memoryMode\":\"platform\",\"runtimeVersion\":\"0.3.48\",\"runtimeVersionPinned\":true}");
        when(presence.presenceState(9L)).thenReturn(PresenceManager.ExecutorPresence.ABSENT);
        assertEquals(10, policy.ceiling(legacy));

        legacy.setLaunchConfig("{\"memoryMode\":\"platform\",\"runtimeVersion\":\"0.3.49\",\"runtimeVersionPinned\":true}");
        assertEquals(9999, policy.ceiling(legacy));
    }

    @Test
    void offlineUnpinnedLegacyExecutorFollowsThePlatformRecommendation() {
        ExecutorDO legacy = executor("QODER_CLI", "legacy", "qoder",
                "{\"memoryMode\":\"platform\",\"runtimeVersion\":\"0.3.48\",\"runtimeVersionPinned\":false}");
        when(presence.presenceState(9L)).thenReturn(PresenceManager.ExecutorPresence.ABSENT);
        assertEquals(9999, policy.ceiling(legacy));

        legacy.setLaunchConfig("{\"memoryMode\":\"platform\"}");
        assertEquals(9999, policy.ceiling(legacy));
    }

    @Test
    void offlineManagedExecutorCeilingIsUnknownUntilTheInstanceReleaseIsKnown() {
        ExecutorDO managed = executor("QODER_CLI", "managed", "qoder", null);
        when(presence.presenceState(9L)).thenReturn(PresenceManager.ExecutorPresence.ABSENT);
        assertNull(policy.ceiling(managed));
    }

    @Test
    void managedCeilingFollowsTheInstanceRelease() {
        ExecutorDO managed = executor("QODER_CLI", "managed", "qoder", null);
        assertEquals(10, policy.managedCeiling(managed, "0.4.6"));
        assertEquals(9999, policy.managedCeiling(managed, "0.4.7"));
        assertEquals(10, policy.managedCeiling(managed, "dev"));
    }

    @Test
    void managedCeilingFallsBackToTheLiveWorkerBeforeAReleaseIsAccepted() {
        ExecutorDO managed = executor("QODER_CLI", "managed", "qoder", null);
        when(presence.presenceState(9L)).thenReturn(live(true, ExecutorConcurrencyPolicy.FEATURE));
        assertEquals(9999, policy.managedCeiling(managed, null));

        when(presence.presenceState(9L)).thenReturn(live(true, "TASK_MODEL_SELECTION_V1"));
        assertEquals(10, policy.managedCeiling(managed, null));

        when(presence.presenceState(9L)).thenReturn(PresenceManager.ExecutorPresence.ABSENT);
        assertEquals(10, policy.managedCeiling(managed, null));
    }

    @Test
    void effectiveValueIsClampedAndUnknownCeilingStaysConservative() {
        ExecutorDO legacy = executor("QODER_CLI", "legacy", "qoder",
                "{\"memoryMode\":\"platform\",\"runtimeVersion\":\"0.3.48\",\"runtimeVersionPinned\":true}");
        when(presence.presenceState(9L)).thenReturn(PresenceManager.ExecutorPresence.ABSENT);
        assertEquals(10, policy.effective(legacy, 9999));
        assertEquals(5, policy.effective(legacy, 5));

        ExecutorDO managed = executor("QODER_CLI", "managed", "qoder", null);
        when(presence.presenceState(9L)).thenReturn(PresenceManager.ExecutorPresence.ABSENT);
        assertEquals(10, policy.effective(managed, 9999));
    }

    @Test
    void nullExecutorAndMissingPresenceAreHandled() {
        assertNull(policy.ceiling((ExecutorDO) null));
        assertNull(policy.ceiling((ExecutorDO) null, PresenceManager.ExecutorPresence.ABSENT));
        assertFalse(ExecutorConcurrencyPolicy.isQca(null));

        ExecutorDO legacy = executor("QODER_CLI", "legacy", "qoder", "{\"memoryMode\":\"platform\"}");
        assertEquals(9999, policy.ceiling(legacy, null));
    }

    @Test
    void qcaIsRecognizedByProviderOrClientKind() {
        assertTrue(ExecutorConcurrencyPolicy.isQca(executor("QODER_CLI", "managed", "qca", null)));
        assertTrue(ExecutorConcurrencyPolicy.isQca(executor("QODER_CLOUD_AGENT", "managed", null, null)));
        assertEquals(9999, policy.ceiling(executor("QODER_CLI", "managed", "qca", null)));
    }

    @Test
    void pinnedFlagWithoutAVersionFollowsThePlatformRecommendation() {
        ExecutorDO legacy = executor("QODER_CLI", "legacy", "qoder",
                "{\"memoryMode\":\"platform\",\"runtimeVersionPinned\":true}");
        when(presence.presenceState(9L)).thenReturn(PresenceManager.ExecutorPresence.ABSENT);
        assertEquals(9999, policy.ceiling(legacy));
    }

    @Test
    void presenceIsReadThroughTheManagerForTheSavedExecutor() {
        ExecutorDO legacy = executor("QODER_CLI", "legacy", "qoder", null);
        when(presence.presenceState(9L)).thenReturn(live(true, ExecutorConcurrencyPolicy.FEATURE));
        assertEquals(9999, policy.ceiling(legacy));
        assertEquals(9999, policy.effective(legacy, 9999));
    }

    @Test
    void frozenManagedCeilingReadsTheSavedAnnotationConservatively() {
        ExecutorDO unfrozen = executor("QODER_CLI", "managed", "qoder",
                "{\"memoryMode\":\"platform\",\"maxConcurrentDispatches\":9999}");
        assertEquals(10, policy.frozenManagedCeiling(unfrozen));

        ExecutorDO wide = executor("QODER_CLI", "managed", "qoder",
                "{\"memoryMode\":\"platform\",\"maxConcurrentDispatches\":9999,\"managedConcurrencyCeiling\":9999}");
        assertEquals(9999, policy.frozenManagedCeiling(wide));

        ExecutorDO narrow = executor("QODER_CLI", "managed", "qoder",
                "{\"memoryMode\":\"platform\",\"maxConcurrentDispatches\":9999,\"managedConcurrencyCeiling\":10}");
        assertEquals(10, policy.frozenManagedCeiling(narrow));

        ExecutorDO clamped = executor("QODER_CLI", "managed", "qoder",
                "{\"memoryMode\":\"platform\",\"managedConcurrencyCeiling\":10000}");
        assertEquals(9999, policy.frozenManagedCeiling(clamped));

        ExecutorDO qca = executor("QODER_CLOUD_AGENT", "managed", "qca", null);
        assertEquals(9999, policy.frozenManagedCeiling(qca));

        assertEquals(10, policy.frozenManagedCeiling((ExecutorDO) null));
    }
}
