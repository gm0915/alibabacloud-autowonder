package com.aliyun.autowonder.integration.wecom;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WecomDeliveryFailureTest {

    @Test
    void onlyUnwrittenFramesStayRetryable() {
        assertTrue(WecomDeliveryFailure.retryable("transportFailure").isRetryable());
        assertTrue(WecomDeliveryFailure.rateLimited("rateLimited45009").isRetryable());
        assertFalse(WecomDeliveryFailure.unknown("ackTimeout").isRetryable());
        assertTrue(WecomDeliveryFailure.unknown("ackTimeout").isUnknown());
        assertFalse(WecomDeliveryFailure.authFailed("auth40001").isRetryable());
        assertFalse(WecomDeliveryFailure.targetInvalid("target81013").isRetryable());
        assertFalse(WecomDeliveryFailure.permanent("business93000").isRetryable());
        assertFalse(WecomDeliveryFailure.permanent("business93000").isUnknown());
    }

    @Test
    void legacyBooleanConstructorKeepsItsMeaning() {
        assertTrue(new WecomDeliveryFailure(true, "connectionUnavailable").isRetryable());
        assertFalse(new WecomDeliveryFailure(false, "channelNotReady").isRetryable());
        assertEquals(WecomDeliveryFailure.Category.PERMANENT,
                new WecomDeliveryFailure(false, "channelNotReady").getCategory());
    }

    @Test
    void storedCodesRoundTripWithTheirCategory() {
        WecomDeliveryFailure unknown = WecomDeliveryFailure.unknown("ackTimeout");
        assertEquals("UNKNOWN:ackTimeout", unknown.storedCode());
        WecomDeliveryFailure restored = WecomDeliveryFailure.fromStoredCode(unknown.storedCode());
        assertEquals(WecomDeliveryFailure.Category.UNKNOWN, restored.getCategory());
        assertEquals("ackTimeout", restored.getCode());

        assertEquals(WecomDeliveryFailure.Category.RATE_LIMITED,
                WecomDeliveryFailure.fromStoredCode("RATE_LIMITED:rateLimited45009").getCategory());
        assertEquals(WecomDeliveryFailure.Category.PERMANENT,
                WecomDeliveryFailure.fromStoredCode("not-a-category").getCategory());
        assertEquals(WecomDeliveryFailure.Category.PERMANENT,
                WecomDeliveryFailure.fromStoredCode(null).getCategory());
        assertEquals("unknownFailure",
                WecomDeliveryFailure.fromStoredCode(" ").getCode());
    }

    @Test
    void causeAndCodeArePreserved() {
        IllegalStateException cause = new IllegalStateException("boom");
        WecomDeliveryFailure failure = new WecomDeliveryFailure(
                WecomDeliveryFailure.Category.UNKNOWN, "ackTimeout", cause);
        assertEquals(cause, failure.getCause());
        assertEquals("ackTimeout", failure.getCode());
        assertTrue(failure.getMessage().contains("UNKNOWN"));
        assertNull(WecomDeliveryFailure.fromStoredCode("PERMANENT:business93000").getCause());
    }
}