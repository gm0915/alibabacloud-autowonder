package com.aliyun.autowonder.executor;

import com.aliyun.autowonder.runtimeinstance.ProviderBindingPolicy;
import com.aliyun.autowonder.runtimeinstance.RuntimeInstanceDO;
import com.aliyun.autowonder.runtimeinstance.RuntimeInstanceDao;
import com.aliyun.autowonder.websocket.PresenceManager;
import org.springframework.stereotype.Component;

import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

/**
 * Batch-resolves whether managed executors can accept new dispatches. A managed worker keeps its
 * WebSocket heartbeat after the runtime manager disconnects, so heartbeat alone is not dispatch
 * admission: the owning runtime must also be READY, OPEN and report live manager presence.
 * Legacy executors are not managed bindings and are omitted from {@link #evaluate}.
 */
@Component
public class ManagedExecutorAvailability {

    public static final String REASON_RUNTIME_MANAGER_OFFLINE = "RUNTIME_MANAGER_OFFLINE";
    public static final String REASON_RUNTIME_ADMISSION_CLOSED = "RUNTIME_ADMISSION_CLOSED";
    public static final String REASON_RUNTIME_NOT_READY = "RUNTIME_NOT_READY";

    public record Availability(boolean dispatchable, String unavailableReason,
                               Boolean runtimeManagerOnline, String runtimeLifecycleState,
                               String runtimeAdmissionState) {
    }

    private final RuntimeInstanceDao runtimeInstances;
    private final PresenceManager presence;

    public ManagedExecutorAvailability(RuntimeInstanceDao runtimeInstances, PresenceManager presence) {
        this.runtimeInstances = runtimeInstances;
        this.presence = presence;
    }

    /** Returns one entry per managed executor id; legacy executors are omitted. */
    public Map<Long, Availability> evaluate(long tenantId, Collection<ExecutorDO> executors) {
        Map<Long, Availability> result = new HashMap<>();
        if (executors == null || executors.isEmpty()) {
            return result;
        }
        Set<Long> instanceIds = new LinkedHashSet<>();
        for (ExecutorDO executor : executors) {
            if (isManaged(executor) && executor.getId() != null && executor.getRuntimeInstanceId() != null) {
                instanceIds.add(executor.getRuntimeInstanceId());
            }
        }
        Map<Long, RuntimeInstanceDO> instances = new HashMap<>();
        Map<Long, Boolean> managersOnline = Map.of();
        if (!instanceIds.isEmpty()) {
            for (RuntimeInstanceDO instance : runtimeInstances.listByIds(tenantId, instanceIds)) {
                if (instance != null && instance.getId() != null) {
                    instances.put(instance.getId(), instance);
                }
            }
            managersOnline = presence.runtimeManagersOnline(tenantId, instanceIds);
        }
        for (ExecutorDO executor : executors) {
            if (!isManaged(executor) || executor.getId() == null) {
                continue;
            }
            RuntimeInstanceDO instance = executor.getRuntimeInstanceId() == null ? null
                    : instances.get(executor.getRuntimeInstanceId());
            boolean managerOnline = instance != null
                    && Boolean.TRUE.equals(managersOnline.get(instance.getId()));
            String lifecycle = instance == null ? null : instance.getLifecycleState();
            String admission = instance == null ? null : instance.getAdmissionState();
            boolean runtimeAdmits = ProviderBindingPolicy.runtimeAdmits(instance, managerOnline);
            String reason = null;
            if (!runtimeAdmits) {
                if (instance == null) {
                    reason = REASON_RUNTIME_NOT_READY;
                } else if (!managerOnline) {
                    reason = REASON_RUNTIME_MANAGER_OFFLINE;
                } else if (!"READY".equals(lifecycle)) {
                    reason = REASON_RUNTIME_NOT_READY;
                } else {
                    reason = REASON_RUNTIME_ADMISSION_CLOSED;
                }
            }
            result.put(executor.getId(), new Availability(runtimeAdmits, reason,
                    instance == null ? null : managerOnline, lifecycle, admission));
        }
        return result;
    }

    private static boolean isManaged(ExecutorDO executor) {
        return executor != null && "managed".equals(executor.getManagementMode());
    }
}
