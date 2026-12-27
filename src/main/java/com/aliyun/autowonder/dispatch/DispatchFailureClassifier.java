package com.aliyun.autowonder.dispatch;

import java.util.Locale;

/**
 * Recognizes model or credential failures that older runtimes reported without a structured
 * failure category. A Qoder session whose frozen model snapshot is empty rejects every
 * {@code session/set_model} call as "Invalid or unavailable model"; the runtime appends the
 * catalog snapshot, so the text distinguishes an empty catalog (credential/catalog problem)
 * from a populated catalog missing the requested model.
 *
 * <p>The classifier never invents a category for a transcript that already carries a specific
 * one: it only fills a missing or {@code agent_error.unknown} category, so newer runtimes stay
 * authoritative and unrelated business failures keep their existing classification.
 */
public final class DispatchFailureClassifier {

    public static final String CATEGORY_AUTH_OR_ACCESS = "agent_error.provider_auth_or_access";
    public static final String CATEGORY_MODEL_UNAVAILABLE = "agent_error.model_not_found_or_unavailable";
    public static final String STAGE_MODEL_CATALOG_EMPTY = "MODEL_CATALOG_EMPTY";
    public static final String STAGE_MODEL_UNAVAILABLE = "MODEL_UNAVAILABLE";
    public static final String UNKNOWN_CATEGORY = "agent_error.unknown";

    private DispatchFailureClassifier() {
    }

    /** One model/credential diagnosis: the failover category, the display stage and the cause. */
    public record Diagnosis(String category, String stage, boolean catalogEmpty) {
    }

    /** Returns a diagnosis for a set_model rejection or empty-catalog signature, else null. */
    public static Diagnosis diagnose(String error) {
        if (error == null || error.isBlank()) {
            return null;
        }
        String lower = error.toLowerCase(Locale.ROOT);
        boolean catalogEmpty = containsAny(lower,
                "this session exposed no models",
                "model catalog was unavailable");
        boolean modelSwitch = containsAny(lower,
                "could not switch to model",
                "session/set_model",
                "invalid or unavailable model");
        if (!catalogEmpty && !modelSwitch) {
            return null;
        }
        return catalogEmpty
                ? new Diagnosis(CATEGORY_AUTH_OR_ACCESS, STAGE_MODEL_CATALOG_EMPTY, true)
                : new Diagnosis(CATEGORY_MODEL_UNAVAILABLE, STAGE_MODEL_UNAVAILABLE, false);
    }

    /** True when the category names the deterministic model/credential family. */
    public static boolean isModelCredentialCategory(String category) {
        return CATEGORY_AUTH_OR_ACCESS.equals(category) || CATEGORY_MODEL_UNAVAILABLE.equals(category);
    }

    /** Fills a missing or unknown category from the error text; a specific category is kept. */
    public static String effectiveCategory(String reportedCategory, String error) {
        if (reportedCategory != null && !reportedCategory.isBlank()
                && !UNKNOWN_CATEGORY.equals(reportedCategory)) {
            return reportedCategory;
        }
        Diagnosis diagnosis = diagnose(error);
        return diagnosis == null ? reportedCategory : diagnosis.category();
    }

    private static boolean containsAny(String value, String... needles) {
        for (String needle : needles) {
            if (value.contains(needle)) {
                return true;
            }
        }
        return false;
    }
}
