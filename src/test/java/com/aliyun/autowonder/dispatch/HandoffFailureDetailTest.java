package com.aliyun.autowonder.dispatch;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class HandoffFailureDetailTest {

    @Test
    void roundTripsThroughJsonWithEveryStructuredField() {
        HandoffFailureDetail detail = new HandoffFailureDetail("TARGET_SDLC_HAS_NO_STEPS", "AGENT", 12L,
                "FS开发", "FS_DEV", List.of("SDLC_STEPS"), "handoff.suggestion.configure_sdlc_steps", 2);

        HandoffFailureDetail parsed = HandoffFailureDetail.fromJson(detail.toJson().toJSONString());

        assertNotNull(parsed);
        assertEquals("TARGET_SDLC_HAS_NO_STEPS", parsed.reasonCode());
        assertEquals("AGENT", parsed.targetType());
        assertEquals(12L, parsed.targetRef());
        assertEquals("FS开发", parsed.targetName());
        assertEquals("FS_DEV", parsed.targetRoleCode());
        assertEquals(List.of("SDLC_STEPS"), parsed.missingItems());
        assertEquals("handoff.suggestion.configure_sdlc_steps", parsed.suggestionKey());
        assertEquals(2, parsed.candidateCount());
    }

    @Test
    void toleratesMissingArraysAndRejectsUnusablePayloads() {
        HandoffFailureDetail minimal = HandoffFailureDetail.fromJson("{\"reasonCode\":\"AGENT_OFFLINE\"}");
        assertNotNull(minimal);
        assertEquals(List.of(), minimal.missingItems());
        assertNull(minimal.targetRef());
        assertNull(minimal.candidateCount());

        assertNull(HandoffFailureDetail.fromJson((String) null));
        assertNull(HandoffFailureDetail.fromJson("   "));
        assertNull(HandoffFailureDetail.fromJson("{}"));
        assertNull(HandoffFailureDetail.fromJson("{not-json"));
    }

    @Test
    void nullMissingItemsBecomeAnEmptyList() {
        HandoffFailureDetail detail = new HandoffFailureDetail("AGENT_OFFLINE", "AGENT", 1L,
                null, null, null, null, null);

        assertEquals(List.of(), detail.missingItems());
    }
}
