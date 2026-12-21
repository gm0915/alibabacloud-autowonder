package com.aliyun.autowonder.dispatch;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DispatchFailureClassifierTest {

    private static final String EMPTY_CATALOG = "qoder could not switch to model \"dfmodel\": "
            + "session/set_model: Invalid or unavailable model; this session exposed no models, "
            + "so the Qoder model catalog was unavailable when the session was created "
            + "(provider=qoder requested_model=dfmodel executor_version=v0.2.163)";
    private static final String ABSENT_MODEL = "qoder could not switch to model \"dfmodel\": "
            + "session/set_model: Invalid or unavailable model; "
            + "models available to this session: qmodel_a, qmodel_b";

    @Test
    void emptyCatalogIsACredentialFailure() {
        DispatchFailureClassifier.Diagnosis diagnosis = DispatchFailureClassifier.diagnose(EMPTY_CATALOG);
        assertEquals(DispatchFailureClassifier.CATEGORY_AUTH_OR_ACCESS, diagnosis.category());
        assertEquals(DispatchFailureClassifier.STAGE_MODEL_CATALOG_EMPTY, diagnosis.stage());
        assertTrue(diagnosis.catalogEmpty());
    }

    @Test
    void populatedCatalogMissingTheModelIsAModelFailure() {
        DispatchFailureClassifier.Diagnosis diagnosis = DispatchFailureClassifier.diagnose(ABSENT_MODEL);
        assertEquals(DispatchFailureClassifier.CATEGORY_MODEL_UNAVAILABLE, diagnosis.category());
        assertEquals(DispatchFailureClassifier.STAGE_MODEL_UNAVAILABLE, diagnosis.stage());
        assertFalse(diagnosis.catalogEmpty());
    }

    @Test
    void unrelatedAndEmptyErrorsAreNotDiagnosed() {
        assertNull(DispatchFailureClassifier.diagnose(null));
        assertNull(DispatchFailureClassifier.diagnose("  "));
        assertNull(DispatchFailureClassifier.diagnose("qoder semantic inactivity timeout after 10m0s"));
    }

    @Test
    void modelCredentialCategoryRecognizesOnlyTheDeterministicFamily() {
        assertTrue(DispatchFailureClassifier.isModelCredentialCategory(
                DispatchFailureClassifier.CATEGORY_AUTH_OR_ACCESS));
        assertTrue(DispatchFailureClassifier.isModelCredentialCategory(
                DispatchFailureClassifier.CATEGORY_MODEL_UNAVAILABLE));
        assertFalse(DispatchFailureClassifier.isModelCredentialCategory("agent_error.provider_server_error"));
        assertFalse(DispatchFailureClassifier.isModelCredentialCategory(null));
    }

    @Test
    void effectiveCategoryOnlyFillsMissingOrUnknown() {
        assertEquals(DispatchFailureClassifier.CATEGORY_AUTH_OR_ACCESS,
                DispatchFailureClassifier.effectiveCategory(DispatchFailureClassifier.UNKNOWN_CATEGORY, EMPTY_CATALOG));
        assertEquals(DispatchFailureClassifier.CATEGORY_MODEL_UNAVAILABLE,
                DispatchFailureClassifier.effectiveCategory(null, ABSENT_MODEL));
        assertEquals("tool_hook_blocked",
                DispatchFailureClassifier.effectiveCategory("tool_hook_blocked", ABSENT_MODEL));
        assertEquals("agent_error.unknown",
                DispatchFailureClassifier.effectiveCategory("agent_error.unknown", "unrelated failure"));
        assertNull(DispatchFailureClassifier.effectiveCategory(null, "unrelated failure"));
    }
}
