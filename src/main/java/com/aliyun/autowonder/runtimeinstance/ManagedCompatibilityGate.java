package com.aliyun.autowonder.runtimeinstance;

import java.util.Objects;
import java.util.Set;
import java.util.function.BooleanSupplier;

/** Local candidate opt-in only. No deployment, role or fleet policy. No existing consumer is enabled. */
public final class ManagedCompatibilityGate {
    private final boolean enabled;
    private final BooleanSupplier schemaReady;
    private final Set<String> protocols;
    public ManagedCompatibilityGate(boolean enabled, BooleanSupplier schemaReady, Set<String> protocols) {
        this.enabled = enabled;
        this.schemaReady = Objects.requireNonNull(schemaReady);
        this.protocols = Set.copyOf(protocols);
    }
    public void requireEnabled() { if (!enabled) throw new Unavailable("managed mode disabled"); }
    public void requireSchemaAndProtocol() {
        if (!protocols.contains("v1") || !schemaReady.getAsBoolean()) throw new Unavailable("managed schema/protocol unavailable");
    }
    /** Authoritative persisted mode, never an untrusted request's downgrade hint. NULL is legacy. */
    public void requireMode(String mode) {
        if (mode == null || mode.equals("legacy")) return;
        if (!mode.equals("managed")) throw new IllegalArgumentException("unsupported management mode");
        requireEnabled(); requireSchemaAndProtocol();
    }
    public static final class Unavailable extends IllegalStateException {
        public Unavailable(String message) { super(message); }
    }
}
