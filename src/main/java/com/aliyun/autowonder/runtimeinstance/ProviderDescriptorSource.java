package com.aliyun.autowonder.runtimeinstance;

/** Trusted platform adapter extension point. Future providers implement this source and their
 * version-matched adapter; request/heartbeat DTOs cannot self-declare VERIFIED. */
public interface ProviderDescriptorSource {
    ProviderBindingPolicy.Descriptor descriptor(String providerId, String adapterContractVersion);
    default ProviderBindingPolicy.Descriptor descriptor(ProviderBindingPolicy.ProviderConfig config) {
        return descriptor(config.providerId(), config.adapterContractVersion());
    }
}
