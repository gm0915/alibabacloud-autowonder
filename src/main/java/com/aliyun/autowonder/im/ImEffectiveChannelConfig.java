package com.aliyun.autowonder.im;

/**
 * Resolved channel state used by runtime connectors. Credentials stay inside this object and are
 * never serialized to the API.
 */
public record ImEffectiveChannelConfig(String provider, String robotMode, String subscriptionMode,
        Integer version, boolean legacyConflict, EffectiveBot unified, EffectiveBot notifyBot,
        EffectiveBot groupBot) {

    public static final String MODE_COMBINED = "COMBINED";
    public static final String MODE_SPLIT = "SPLIT";
    public static final String PURPOSE_UNIFIED = "UNIFIED";
    public static final String PURPOSE_NOTIFY = "NOTIFY";
    public static final String PURPOSE_GROUP_CHAT = "GROUP_CHAT";

    public record EffectiveBot(String purpose, Long configId, String appKey, String robotCode,
            String baseUrl, boolean enabled, boolean ready, String appSecret,
            String verificationToken, String encryptKey, String credentialRef, Integer version,
            long routeVersion) {
    }
}