package com.aliyun.autowonder.runtimeinstance;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import java.util.List;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.*;
import static com.aliyun.autowonder.runtimeinstance.ManagedProtocol.*;
import static com.aliyun.autowonder.runtimeinstance.RuntimeWorkerLifecycleService.*;

class NativeUsageRetentionTest {
    final ObjectMapper json = new ObjectMapper();
    final String origin = "a".repeat(64);
    final Scope target = new Scope(Decimal.of(20), Decimal.of(3), Decimal.of(1), "RUNNING", "RUNNING", "WHEN_IDLE");
    final PendingNativeUsage first = new PendingNativeUsage(origin, "b".repeat(64), "call-1", "session", "c".repeat(64));
    final PendingNativeUsage second = new PendingNativeUsage(origin, "b".repeat(64), "call-2", "session", "d".repeat(64));
    Map<String,PendingOrigin> origins(long generation) {
        return Map.of(origin, new PendingOrigin(new ExecutionFence(Decimal.of(20), Decimal.of(generation), Decimal.of(1),
                null, Decimal.of(80), Decimal.of(1)), origin));
    }

    @Test void retainsCompleteCurrentAndContinuousOlderCalls() {
        assertEquals(List.of(first, second), retainNativeUsages(origins(3), target, null, List.of(first, second)));
        var prior = json.valueToTree(Map.of("retainedNativeUsages", List.of(first, second)));
        assertEquals(List.of(second, first), retainNativeUsages(origins(1), target, prior, List.of(second, first)));
    }

    @Test void rejectsMissingAddedChangedOrBrokenContinuousScopes() {
        var prior = json.valueToTree(Map.of("retainedNativeUsages", List.of(first, second)));
        var changed = new PendingNativeUsage(origin, first.sourceKey(), first.callId(), "different-session", first.sourceScopeSha256());
        for (var incoming : List.of(List.of(first), List.<PendingNativeUsage>of(), List.of(changed, second), List.of(first, second, changed)))
            assertThrows(SecurityException.class, () -> retainNativeUsages(origins(1), target, prior, incoming));
        assertThrows(SecurityException.class, () -> retainNativeUsages(origins(1), target, null, List.of(first, second)));
    }

    @Test void rejectsUnverifiedOriginMalformedAndDuplicateCalls() {
        assertThrows(SecurityException.class, () -> retainNativeUsages(Map.of(), target, null, List.of(first)));
        assertThrows(SecurityException.class, () -> retainNativeUsages(origins(3), target, null, List.of(first, first)));
        var changed = new PendingNativeUsage(origin, first.sourceKey(), first.callId(), "another-session", first.sourceScopeSha256());
        assertThrows(SecurityException.class, () -> retainNativeUsages(origins(3), target, null, List.of(first, changed)));
        var invalid = new PendingNativeUsage(origin, "not-a-source-hash", "call", "session", first.sourceScopeSha256());
        assertThrows(SecurityException.class, () -> retainNativeUsages(origins(3), target, null, List.of(invalid)));
    }

    @Test void boundsPreparationAndAllowsRetiredWholeOrigin() {
        assertThrows(SecurityException.class, () -> retainNativeUsages(origins(3), target, null,
                java.util.Collections.nCopies(257, first)));
        var prior = json.valueToTree(Map.of("retainedNativeUsages", List.of(first, second)));
        assertTrue(retainNativeUsages(Map.of(), target, prior, List.of()).isEmpty());
    }
}
