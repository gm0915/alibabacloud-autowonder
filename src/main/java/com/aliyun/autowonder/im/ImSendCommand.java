package com.aliyun.autowonder.im;

/**
 * One outbound IM message. {@code logicalKey} is an optional stable business key: when a caller
 * retries the same message and the provider has to queue it, the retry resolves to the same
 * queued frame instead of sending twice. Providers that send synchronously may ignore it.
 */
public record ImSendCommand(
        String provider,
        String externalUserId,
        String title,
        String markdown,
        String logicalKey) {

    /** Compatibility constructor for callers without a stable logical key. */
    public ImSendCommand(String provider, String externalUserId, String title, String markdown) {
        this(provider, externalUserId, title, markdown, null);
    }
}