package com.aliyun.autowonder.dispatch;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.i18n.LocaleContextHolder;

import java.util.List;
import java.util.Locale;

import static org.junit.jupiter.api.Assertions.*;

class HandoffFailureMessagesTest {

    @AfterEach
    void resetLocale() {
        LocaleContextHolder.resetLocaleContext();
    }

    @Test
    void mapsEveryGuidedReasonToItsSemanticMessageKey() {
        assertEquals("handoff.failure.target_agent_has_no_sdlc",
                HandoffFailureMessages.messageKey("TARGET_AGENT_HAS_NO_SDLC"));
        assertEquals("handoff.failure.target_sdlc_has_no_steps",
                HandoffFailureMessages.messageKey("TARGET_SDLC_HAS_NO_STEPS"));
        assertEquals("handoff.failure.agent_offline",
                HandoffFailureMessages.messageKey(DispatchFailureReason.AGENT_OFFLINE));
        assertEquals("handoff.failure.sdlc_disabled",
                HandoffFailureMessages.messageKey(DispatchFailureReason.SDLC_DISABLED));
        assertEquals("handoff.failure.target_unresolved",
                HandoffFailureMessages.messageKey("TARGET_UNRESOLVED"));
        assertEquals("handoff.failure.target_not_workspace_member",
                HandoffFailureMessages.messageKey("TARGET_NOT_WORKSPACE_MEMBER"));
        assertNull(HandoffFailureMessages.messageKey("SOURCE_SUPERSEDED"));
        assertNull(HandoffFailureMessages.messageKey(null));
    }

    @Test
    void rendersChineseMessageWithTargetNameRoleCodeAndCandidateAmbiguity() {
        LocaleContextHolder.setLocale(Locale.CHINA);
        HandoffFailureDetail detail = new HandoffFailureDetail("TARGET_AGENT_HAS_NO_SDLC", "AGENT", 12L,
                "FS开发数字人", "FS_DEV", List.of("AGENT_SDLC_BINDING"),
                "handoff.suggestion.bind_agent_sdlc", 2);

        String message = HandoffFailureMessages.render(detail);

        assertNotNull(message);
        assertTrue(message.contains("FS开发数字人"));
        assertTrue(message.contains("FS_DEV"));
        assertTrue(message.contains("SDLC"));
        assertTrue(message.contains("2"));
    }

    @Test
    void rendersEnglishMessageForEnglishViewers() {
        LocaleContextHolder.setLocale(Locale.US);
        HandoffFailureDetail detail = new HandoffFailureDetail("TARGET_SDLC_HAS_NO_STEPS", "AGENT", 12L,
                "FS Dev", "FS_DEV", List.of("SDLC_STEPS"), "handoff.suggestion.configure_sdlc_steps", null);

        String message = HandoffFailureMessages.render(detail);

        assertNotNull(message);
        assertTrue(message.startsWith("Handoff failed"));
        assertTrue(message.contains("FS Dev"));
        assertTrue(message.contains("FS_DEV"));
        assertFalse(message.contains("{0}"));
    }

    @Test
    void fallsBackToRoleCodeWhenTheTargetNameIsMissing() {
        LocaleContextHolder.setLocale(Locale.CHINA);
        HandoffFailureDetail detail = new HandoffFailureDetail("AGENT_OFFLINE", "AGENT", 12L,
                null, "FS_DEV", List.of("AGENT_ONLINE"), "handoff.suggestion.bring_agent_online", 1);

        String message = HandoffFailureMessages.render(detail);

        assertNotNull(message);
        assertTrue(message.contains("FS_DEV"));
        assertFalse(message.contains("-（FS_DEV）"));
    }

    @Test
    void unresolvedTargetMessageOnlyNeedsTheRoleCode() {
        LocaleContextHolder.setLocale(Locale.CHINA);
        HandoffFailureDetail detail = new HandoffFailureDetail("TARGET_UNRESOLVED", "AGENT", null,
                null, "reviewer", List.of("ONLINE_AGENT"), "handoff.suggestion.assign_online_agent_or_human", null);

        String message = HandoffFailureMessages.render(detail);

        assertNotNull(message);
        assertTrue(message.contains("reviewer"));
    }

    @Test
    void memberRejectionMessageUsesTheResolvedHumanId() {
        LocaleContextHolder.setLocale(Locale.CHINA);
        HandoffFailureDetail detail = new HandoffFailureDetail("TARGET_NOT_WORKSPACE_MEMBER", "HUMAN", 77L,
                "张三", null, List.of(), "handoff.suggestion.assign_workspace_member", null);

        String message = HandoffFailureMessages.render(detail);

        assertNotNull(message);
        assertTrue(message.contains("77"));
    }

    @Test
    void rendersRepairSuggestionInRequestAndExplicitLocale() {
        LocaleContextHolder.setLocale(Locale.CHINA);
        HandoffFailureDetail detail = new HandoffFailureDetail("TARGET_AGENT_HAS_NO_SDLC", "AGENT", 12L,
                "FS开发数字人", "FS_DEV", List.of("AGENT_SDLC_BINDING"),
                "handoff.suggestion.bind_agent_sdlc", 1);

        String zh = HandoffFailureMessages.renderSuggestion(detail);
        assertNotNull(zh);
        assertTrue(zh.contains("SDLC"));

        String en = HandoffFailureMessages.renderSuggestion(detail, Locale.US);
        assertNotNull(en);
        assertTrue(en.contains("SDLC"));
        assertFalse(en.contains("{0}"));
    }

    @Test
    void suggestionIsNullWhenMissingOrKeyUnknown() {
        LocaleContextHolder.setLocale(Locale.CHINA);
        assertNull(HandoffFailureMessages.renderSuggestion(null));
        assertNull(HandoffFailureMessages.renderSuggestion(new HandoffFailureDetail("AGENT_OFFLINE", "AGENT", 1L,
                "x", "QA", List.of(), null, null)));
        assertNull(HandoffFailureMessages.renderSuggestion(new HandoffFailureDetail("AGENT_OFFLINE", "AGENT", 1L,
                "x", "QA", List.of(), "handoff.suggestion.unknown_key", null)));
    }

    @Test
    void fallsBackToTargetRefWhenNameAndRoleCodeAreMissing() {
        LocaleContextHolder.setLocale(Locale.CHINA);
        HandoffFailureDetail detail = new HandoffFailureDetail("AGENT_OFFLINE", "AGENT", 12L,
                null, null, List.of("AGENT_ONLINE"), "handoff.suggestion.bring_agent_online", 1);

        String message = HandoffFailureMessages.render(detail);

        assertNotNull(message);
        assertTrue(message.contains("12"));
    }

    @Test
    void unknownReasonAndNullDetailRenderNothing() {
        LocaleContextHolder.setLocale(Locale.CHINA);
        assertNull(HandoffFailureMessages.render(null));
        assertNull(HandoffFailureMessages.render(new HandoffFailureDetail("SOURCE_SUPERSEDED", "AGENT", 1L,
                "x", "QA", List.of(), null, null)));
    }
}
