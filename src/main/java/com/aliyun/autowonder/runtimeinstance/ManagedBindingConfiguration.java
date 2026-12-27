package com.aliyun.autowonder.runtimeinstance;

import com.aliyun.autowonder.executor.ExecutorConcurrencyPolicy;
import com.aliyun.autowonder.executor.ExecutorDO;
import com.aliyun.autowonder.executor.ExecutorLaunchConfigService;
import com.aliyun.autowonder.executor.ExecutorLaunchOptionsService;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.LinkedHashMap;

/** Credential-free, exact-byte configuration for the protected Manager/Worker channel. */
final class ManagedBindingConfiguration {
    private static final ObjectMapper JSON = new ObjectMapper();
    record Applied(ManagedProtocol.Decimal configVersion, String configRef, String configSha256, String configJson) {}
    static String managerState(String stored) { return "READY".equals(stored) ? "RUNNING" : stored; }
    static ManagedProtocol.BindingSpec managerBinding(ManagedProtocol.BindingSpec value) {
        return new ManagedProtocol.BindingSpec(value.executorId(), value.agentId(), value.configVersion(),
                value.providerId(), managerState(value.desiredState()), value.desiredRelease(), value.configRef());
    }
    static String managerFrozenInventory(String stored) {
        if(stored==null || stored.getBytes(StandardCharsets.UTF_8).length>4*1024*1024)
            throw new IllegalStateException("frozen inventory unavailable");
        try {
            var root=JSON.readTree(stored);boolean changed=false;
            for(String field:java.util.List.of("bindings","deployments")) {
                var values=root.path(field);
                if(values.isMissingNode()) continue;
                if(!values.isArray() || values.size()>10000) throw new IllegalArgumentException();
                for(var value:values) if("READY".equals(value.path("desiredState").asText())) {
                    ((com.fasterxml.jackson.databind.node.ObjectNode)value).put("desiredState","RUNNING");changed=true;
                }
            }
            return changed?JSON.writeValueAsString(root):stored;
        } catch(Exception invalid) { throw new IllegalStateException("frozen inventory unavailable"); }
    }
    static Applied of(ExecutorDO binding) {
        if (binding.getConfigVersion() == null || binding.getConfigVersion() <= 0)
            throw new IllegalStateException("binding configuration unavailable");
        try {
            // Do not use LaunchConfig.parse's legacy malformed-JSON fallback as configuration proof.
            var raw = binding.getLaunchConfig();
            if (raw == null || raw.getBytes(StandardCharsets.UTF_8).length > 65536
                    || !JSON.readTree(raw).isObject()) throw new IllegalArgumentException();
            var config = JSON.readValue(raw, ExecutorLaunchConfigService.LaunchConfig.class);
            // The ceiling is frozen into the saved config version: the same version must keep the same bytes
            // even after the instance release (and therefore the live ceiling) changes.
            int ceiling = frozenCeiling(binding, config.managedConcurrencyCeiling);
            var safe = new LinkedHashMap<String,Object>();
            safe.put("memoryMode", memoryMode(config.memoryMode));
            safe.put("maxConcurrentDispatches", Math.min(
                    ExecutorLaunchConfigService.resolveMaxConcurrentDispatches(config.maxConcurrentDispatches), ceiling));
            safe.put("model", config.model);
            safe.put("reasoningEffort", config.reasoningEffort);
            safe.put("contextWindow", config.contextWindow);
            safe.put("workspaceRoot", config.workspaceRoot);
            safe.put("daemonName", config.daemonName);
            safe.put("debug", Boolean.TRUE.equals(config.debug));
            // Runtime version pins/model upgrade policy remain existing server release/per-turn policy.
            String bytes = JSON.writeValueAsString(safe);
            return new Applied(ManagedProtocol.Decimal.of(binding.getConfigVersion()),
                    "binding:" + binding.getId() + ":" + binding.getConfigVersion(), sha256(bytes), bytes);
        } catch (Exception invalid) { throw new IllegalStateException("binding configuration unavailable"); }
    }

    private static int frozenCeiling(ExecutorDO binding, Integer frozen) {
        if (ExecutorConcurrencyPolicy.isQca(binding)) return ExecutorConcurrencyPolicy.MAX_CONCURRENT_DISPATCHES;
        if (frozen == null) return ExecutorConcurrencyPolicy.LEGACY_MAX_CONCURRENT_DISPATCHES;
        return Math.max(1, Math.min(frozen, ExecutorConcurrencyPolicy.MAX_CONCURRENT_DISPATCHES));
    }

    /** Server-managed annotation kept alongside the binding row; never enters the protected config bytes. */
    static String withFrozenCeiling(String launchConfig, int ceiling) {
        if (launchConfig == null || launchConfig.isBlank()) return launchConfig;
        try {
            if (!(JSON.readTree(launchConfig) instanceof ObjectNode object)) return launchConfig;
            object.put("managedConcurrencyCeiling", ceiling);
            return JSON.writeValueAsString(object);
        } catch (Exception invalid) { return launchConfig; }
    }
    private static String memoryMode(String value) {
        if (value == null || value.isBlank()) return ExecutorLaunchOptionsService.DEFAULT_MEMORY_MODE;
        if (!java.util.Set.of("platform", "provider-local", "none").contains(value)) throw new IllegalArgumentException();
        return value;
    }
    static String sha256(String value) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(value.getBytes(StandardCharsets.UTF_8))); }
        catch (java.security.NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }
}
