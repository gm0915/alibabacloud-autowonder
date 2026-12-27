package com.aliyun.autowonder.runtimeinstance;
import org.junit.jupiter.api.Test;
import java.util.Set;
import static org.junit.jupiter.api.Assertions.*;
class ManagedCompatibilityGateTest {
    @Test void disabledManagedDoesNotRejectLegacy() {
        var gate = new ManagedCompatibilityGate(false, () -> false, Set.of());
        assertThrows(ManagedCompatibilityGate.Unavailable.class, gate::requireEnabled);
        assertDoesNotThrow(() -> gate.requireMode(null));
        assertDoesNotThrow(() -> gate.requireMode("legacy"));
        assertThrows(ManagedCompatibilityGate.Unavailable.class, () -> gate.requireMode("managed"));
        assertThrows(IllegalArgumentException.class, () -> gate.requireMode(""));
    }
    @Test void enabledRequiresLocalSchemaAndProtocol() {
        assertThrows(ManagedCompatibilityGate.Unavailable.class,
            () -> new ManagedCompatibilityGate(true, () -> false, Set.of("v1")).requireSchemaAndProtocol());
        assertThrows(ManagedCompatibilityGate.Unavailable.class,
            () -> new ManagedCompatibilityGate(true, () -> true, Set.of("v2")).requireSchemaAndProtocol());
        var gate = new ManagedCompatibilityGate(true, () -> true, Set.of("v1"));
        assertDoesNotThrow(gate::requireEnabled);
        assertDoesNotThrow(gate::requireSchemaAndProtocol);
        assertDoesNotThrow(() -> gate.requireMode("managed"));
    }
}
