package com.aliyun.autowonder.dispatch;

import com.aliyun.autowonder.common.i18n.SystemMessages;

import java.util.Locale;

/**
 * Renders the user-facing explanation of a rejected handoff. The rendering happens on the read
 * path so each viewer gets the message in their own language; the raw reason code stays in the
 * dispatch error and in the structured detail for diagnostics.
 */
public final class HandoffFailureMessages {

    private static final String NAME_UNKNOWN = "-";

    private HandoffFailureMessages() {
    }

    /** Semantic message key for a rejection reason, or null for reasons without a guided message. */
    public static String messageKey(String reasonCode) {
        if (reasonCode == null) {
            return null;
        }
        return switch (reasonCode) {
            case "TARGET_AGENT_HAS_NO_SDLC" -> "handoff.failure.target_agent_has_no_sdlc";
            case "TARGET_SDLC_HAS_NO_STEPS" -> "handoff.failure.target_sdlc_has_no_steps";
            case DispatchFailureReason.AGENT_OFFLINE -> "handoff.failure.agent_offline";
            case DispatchFailureReason.SDLC_DISABLED -> "handoff.failure.sdlc_disabled";
            case "TARGET_UNRESOLVED" -> "handoff.failure.target_unresolved";
            case "TARGET_NOT_WORKSPACE_MEMBER" -> "handoff.failure.target_not_workspace_member";
            default -> null;
        };
    }

    /** Localized, actionable message, or null when the reason has no guided message. */
    public static String render(HandoffFailureDetail detail) {
        if (detail == null) {
            return null;
        }
        String key = messageKey(detail.reasonCode());
        if (key == null) {
            return null;
        }
        String message = SystemMessages.render(key, messageArgs(detail), null);
        if (message == null) {
            return null;
        }
        String ambiguity = ambiguitySuffix(detail);
        return ambiguity == null ? message : message + " " + ambiguity;
    }

    /** Localized repair hint for the structured suggestion key, or null when none is defined. */
    public static String renderSuggestion(HandoffFailureDetail detail) {
        return renderSuggestion(detail, null);
    }

    /** Localized repair hint rendered explicitly in the given locale; null falls back to the request locale. */
    public static String renderSuggestion(HandoffFailureDetail detail, Locale locale) {
        if (detail == null || detail.suggestionKey() == null || detail.suggestionKey().isBlank()) {
            return null;
        }
        String text = locale == null
                ? SystemMessages.render(detail.suggestionKey(), new Object[0], null)
                : SystemMessages.render(detail.suggestionKey(), new Object[0], null, locale);
        return text == null || text.isBlank() ? null : text;
    }

    private static Object[] messageArgs(HandoffFailureDetail detail) {
        return switch (detail.reasonCode()) {
            case "TARGET_UNRESOLVED" -> new Object[]{roleCodeOrFallback(detail)};
            case "TARGET_NOT_WORKSPACE_MEMBER" -> new Object[]{detail.targetRef() == null ? NAME_UNKNOWN : detail.targetRef()};
            default -> new Object[]{displayName(detail), roleCodeOrFallback(detail)};
        };
    }

    private static String ambiguitySuffix(HandoffFailureDetail detail) {
        Integer candidates = detail.candidateCount();
        if (candidates == null || candidates <= 1) {
            return null;
        }
        return SystemMessages.render("handoff.failure.multiple_candidates",
                new Object[]{candidates, displayName(detail)}, null);
    }

    private static String displayName(HandoffFailureDetail detail) {
        if (detail.targetName() != null && !detail.targetName().isBlank()) {
            return detail.targetName();
        }
        if (detail.targetRoleCode() != null && !detail.targetRoleCode().isBlank()) {
            return detail.targetRoleCode();
        }
        return detail.targetRef() == null ? NAME_UNKNOWN : String.valueOf(detail.targetRef());
    }

    private static String roleCodeOrFallback(HandoffFailureDetail detail) {
        return detail.targetRoleCode() == null || detail.targetRoleCode().isBlank()
                ? NAME_UNKNOWN : detail.targetRoleCode();
    }
}
