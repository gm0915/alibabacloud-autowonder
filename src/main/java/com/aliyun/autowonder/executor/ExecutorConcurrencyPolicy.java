package com.aliyun.autowonder.executor;

import com.aliyun.autowonder.websocket.PresenceManager;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

/**
 * Resolves the effective maximum concurrent dispatches for one executor. A new executor (or one
 * following the platform recommended runtime) can use the full configured range; a legacy executor
 * that predates {@code EXECUTOR_CONCURRENCY_V2} keeps its historical limit so a saved larger value
 * never fails to apply.
 */
@Service
public class ExecutorConcurrencyPolicy {

    /** Protocol feature a runtime reports once it accepts the widened concurrency range. */
    public static final String FEATURE = "EXECUTOR_CONCURRENCY_V2";
    public static final int MAX_CONCURRENT_DISPATCHES = 9999;
    public static final int LEGACY_MAX_CONCURRENT_DISPATCHES = 10;
    /** Last legacy runtime release known to predate {@link #FEATURE}. */
    public static final String LEGACY_PRE_SUPPORT_VERSION = "0.3.48";
    /** Last managed runtime release known to predate {@link #FEATURE}. */
    public static final String MANAGED_PRE_SUPPORT_VERSION = "0.4.6";

    private PresenceManager presence;

    @Autowired(required = false)
    public void setPresence(PresenceManager presence) {
        this.presence = presence;
    }

    public static boolean isQca(ExecutorDO executor) {
        return executor != null
                && ("qca".equals(executor.getProviderId()) || "QODER_CLOUD_AGENT".equals(executor.getClientKind()));
    }

    /** Ceiling for the saved executor using its live presence; null when it cannot be determined offline. */
    public Integer ceiling(ExecutorDO executor) {
        if (executor == null) {
            return null;
        }
        PresenceManager.ExecutorPresence live = presence == null
                ? PresenceManager.ExecutorPresence.ABSENT : presence.presenceState(executor.getId());
        return ceiling(executor, live);
    }

    public Integer ceiling(ExecutorDO executor, PresenceManager.ExecutorPresence live) {
        if (executor == null) {
            return null;
        }
        if (isQca(executor)) {
            return MAX_CONCURRENT_DISPATCHES;
        }
        if (live != null && live.online()) {
            return live.protocolFeatures().contains(FEATURE)
                    ? MAX_CONCURRENT_DISPATCHES : LEGACY_MAX_CONCURRENT_DISPATCHES;
        }
        if ("managed".equals(executor.getManagementMode())) {
            // A managed binding's running code is its instance release; only that source is authoritative.
            return null;
        }
        ExecutorLaunchConfigService.LaunchConfig stored = ExecutorLaunchConfigService.parse(executor.getLaunchConfig());
        if (Boolean.TRUE.equals(stored.runtimeVersionPinned) && stored.runtimeVersion != null) {
            return supports(stored.runtimeVersion, LEGACY_PRE_SUPPORT_VERSION)
                    ? MAX_CONCURRENT_DISPATCHES : LEGACY_MAX_CONCURRENT_DISPATCHES;
        }
        // An unpinned executor follows the platform recommendation, which moves to a supporting release.
        return MAX_CONCURRENT_DISPATCHES;
    }

    /** Saved value clamped to the executor's ceiling; an unknown offline ceiling is treated conservatively. */
    public int effective(ExecutorDO executor, int saved) {
        Integer ceiling = ceiling(executor);
        return Math.min(saved, ceiling == null ? LEGACY_MAX_CONCURRENT_DISPATCHES : ceiling);
    }

    /**
     * Ceiling used for the managed protected configuration. It only reads the instance release because
     * the pushed bytes must stay identical between the manager fetch and the readiness verification.
     */
    public int managedCeiling(ExecutorDO executor, String instanceRelease) {
        if (isQca(executor)) {
            return MAX_CONCURRENT_DISPATCHES;
        }
        if (!isParseable(instanceRelease)) {
            // A fresh instance may not have an accepted release yet: fall back to the live worker's
            // declared capability, and stay conservative while it has never been observed.
            Integer live = ceiling(executor);
            return live == null ? LEGACY_MAX_CONCURRENT_DISPATCHES : live;
        }
        return supports(instanceRelease, MANAGED_PRE_SUPPORT_VERSION)
                ? MAX_CONCURRENT_DISPATCHES : LEGACY_MAX_CONCURRENT_DISPATCHES;
    }

    /**
     * Ceiling frozen into a managed binding's saved config version. The protected configuration bytes and the
     * readiness check both read this value so a later instance release upgrade can never change a version's
     * bytes; a re-save refreshes it. Existing bindings without the annotation stay on the conservative limit.
     */
    public int frozenManagedCeiling(ExecutorDO executor) {
        return frozenManagedCeiling(executor,
                ExecutorLaunchConfigService.parse(executor == null ? null : executor.getLaunchConfig())
                        .managedConcurrencyCeiling);
    }

    /** Ceiling from an explicit frozen annotation, e.g. the value just written by a config save. */
    public int frozenManagedCeiling(ExecutorDO executor, Integer frozen) {
        if (isQca(executor)) {
            return MAX_CONCURRENT_DISPATCHES;
        }
        if (frozen == null) {
            return LEGACY_MAX_CONCURRENT_DISPATCHES;
        }
        return Math.max(1, Math.min(frozen, MAX_CONCURRENT_DISPATCHES));
    }

    private static boolean supports(String version, String preSupportVersion) {
        return RuntimeVersion.compare(version, preSupportVersion).orElse(0) > 0;
    }

    private static boolean isParseable(String version) {
        return RuntimeVersion.compare(version, LEGACY_PRE_SUPPORT_VERSION).isPresent();
    }
}
