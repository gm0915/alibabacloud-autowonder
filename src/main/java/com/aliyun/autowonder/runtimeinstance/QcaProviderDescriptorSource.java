package com.aliyun.autowonder.runtimeinstance;

import java.util.Set;
import org.springframework.stereotype.Component;

/** Cloud binding creation semantics only. Worker signing/adapter admission remains independently gated. */
@Component
public final class QcaProviderDescriptorSource implements ProviderDescriptorSource {
    @Override public ProviderBindingPolicy.Descriptor descriptor(String provider, String version) {
        return "qca".equals(provider) ? new ProviderBindingPolicy.Descriptor(provider, version, Set.of("task"), false) : null;
    }
    @Override public ProviderBindingPolicy.Descriptor descriptor(ProviderBindingPolicy.ProviderConfig config) {
        if (!"qca".equals(config.providerId())) return null;
        var capabilities = Set.copyOf(config.environmentRef().capabilities());
        boolean qualified = "v1".equals(config.adapterContractVersion())
                && "remote".equals(config.environmentRef().kind())
                && config.accountScopeRef().matches("aw-qca:[0-9a-f-]{36}")
                && !config.environmentRef().opaqueId().isBlank()
                && config.environmentRef().capabilities().size() == capabilities.size()
                && capabilities.contains("task")
                && Set.of("task", "conversation").containsAll(capabilities);
        return new ProviderBindingPolicy.Descriptor("qca", config.adapterContractVersion(), capabilities, qualified);
    }
}
