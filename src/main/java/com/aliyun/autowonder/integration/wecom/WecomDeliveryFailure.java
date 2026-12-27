package com.aliyun.autowonder.integration.wecom;

/**
 * A WeCom transport or acknowledgement failure classified for the notification retry policy.
 *
 * <p>Only failures where the frame was never written are retryable. An acknowledgement timeout
 * after the frame left the socket stays "unknown" and is never resent automatically, rate-limit
 * responses are retryable with backoff, and authentication or invalid-target responses are
 * permanent.</p>
 */
public class WecomDeliveryFailure extends RuntimeException {

    public enum Category {
        /** The frame never reached the socket, so resending cannot duplicate a message. */
        RETRYABLE,
        /** Rate or frequency control: retry later with backoff. */
        RATE_LIMITED,
        /** The frame was written but no acknowledgement arrived: outcome unknown, never resend. */
        UNKNOWN,
        /** The bot credentials were rejected until they are corrected. */
        AUTH_FAILED,
        /** The target conversation or user cannot receive this message. */
        TARGET_INVALID,
        /** Any other provider-side rejection or pre-send validation failure. */
        PERMANENT
    }

    private final Category category;
    private final String code;

    public WecomDeliveryFailure(Category category, String code, Throwable cause) {
        super("WeCom delivery failed category=" + category + " code=" + code, cause);
        this.category = category;
        this.code = code;
    }

    public WecomDeliveryFailure(Category category, String code) {
        this(category, code, null);
    }

    public WecomDeliveryFailure(boolean retryable, String code, Throwable cause) {
        this(retryable ? Category.RETRYABLE : Category.PERMANENT, code, cause);
    }

    public WecomDeliveryFailure(boolean retryable, String code) {
        this(retryable ? Category.RETRYABLE : Category.PERMANENT, code, null);
    }

    public static WecomDeliveryFailure retryable(String code) {
        return new WecomDeliveryFailure(Category.RETRYABLE, code);
    }

    public static WecomDeliveryFailure rateLimited(String code) {
        return new WecomDeliveryFailure(Category.RATE_LIMITED, code);
    }

    public static WecomDeliveryFailure unknown(String code) {
        return new WecomDeliveryFailure(Category.UNKNOWN, code);
    }

    public static WecomDeliveryFailure authFailed(String code) {
        return new WecomDeliveryFailure(Category.AUTH_FAILED, code);
    }

    public static WecomDeliveryFailure targetInvalid(String code) {
        return new WecomDeliveryFailure(Category.TARGET_INVALID, code);
    }

    public static WecomDeliveryFailure permanent(String code) {
        return new WecomDeliveryFailure(Category.PERMANENT, code);
    }

    public Category getCategory() {
        return category;
    }

    public boolean isRetryable() {
        return category == Category.RETRYABLE || category == Category.RATE_LIMITED;
    }

    public boolean isUnknown() {
        return category == Category.UNKNOWN;
    }

    public String getCode() {
        return code;
    }

    /** Encodes the category with the diagnostic code for persistent queue rows. */
    public String storedCode() {
        return category.name() + ":" + code;
    }

    static WecomDeliveryFailure fromStoredCode(String stored) {
        if (stored == null || stored.isBlank()) {
            return permanent("unknownFailure");
        }
        int separator = stored.indexOf(':');
        if (separator <= 0) {
            return permanent(stored);
        }
        String categoryName = stored.substring(0, separator);
        String code = stored.substring(separator + 1);
        for (Category candidate : Category.values()) {
            if (candidate.name().equals(categoryName)) {
                return new WecomDeliveryFailure(candidate, code);
            }
        }
        return permanent(stored);
    }
}