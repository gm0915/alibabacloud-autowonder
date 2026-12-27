package com.aliyun.autowonder.dispatch.dto;

import lombok.Getter;
import lombok.Setter;

import java.util.ArrayList;
import java.util.List;

/**
 * Browser-visible live activity contract for one dispatch. Every field is derived from persisted
 * {@code dispatch_runtime_event} rows through an allowlist, so no raw runtime log is ever exposed.
 */
@Getter
@Setter
public class DispatchLiveActivityVO {

    private String schemaVersion = "1";
    private Long dispatchId;
    private Long agentId;
    private Long workitemId;
    private String sourceType;
    private Integer attempt;
    private String dispatchStatus;
    /** Current executor inventory: RUNNING, RECOVERING, UNKNOWN; null for inactive dispatches. */
    private String runtimeState;
    /** False when {@code afterSeq} already covers every persisted event; {@code actions} is then empty. */
    private boolean changed = true;
    private Long lastSeq;
    /** Event time of the newest displayable action, ISO-8601; null when the runtime has not reported yet. */
    private String lastUpdatedAt;
    /** Newest action that is still RUNNING; null when the agent finished or failed its last action. */
    private Action currentAction;
    /** Newest actions first, already windowed to the requested limit. */
    private List<Action> actions = new ArrayList<>();
    /**
     * Displayable actions projected into this response. A first page only reads a bounded recent
     * window, so this is not a full dispatch count; a delta read reports only newly persisted actions.
     */
    private int totalActions;
    /** True when older events exist outside the returned window; the client must page for history. */
    private boolean truncated;
    /**
     * True when a bounded first page found nothing displayable and no older events exist, including
     * old runtimes that never reported events.
     */
    private boolean awaitingRuntime;
    /**
     * Terminal artifact delivery diagnostic for the current dispatch attempt, when the runtime
     * reported {@code upload.delivery_failed}. Null for every other execution; it never rewrites
     * {@code dispatchStatus}, {@code runtimeState} or the business result.
     */
    private Delivery delivery;
    /**
     * Model or credential failure of a terminal dispatch attempt. Null unless the persisted error
     * carries a session/set_model or empty model-catalog signature, so the panel can show the real
     * stage (and the full catalog suffix) instead of a stale repository-preparation action.
     */
    private Failure failure;

    @Getter
    @Setter
    public static class Failure {
        /** Always {@code FAILED}: this object describes a model/credential failure diagnosis. */
        private String state;
        private String category;
        /** {@code MODEL_CATALOG_EMPTY} or {@code MODEL_UNAVAILABLE}. */
        private String stage;
        /** True when the session exposed no models; the cause is the credential/catalog fetch. */
        private boolean catalogEmpty;
        /** Model and credential failures are not retried on the business retry budget. */
        private boolean retryable;
        /** True when a human must fix the credential or model configuration before retrying. */
        private boolean manualActionRequired;
        /** Full sanitized runtime error, including the appended model-catalog suffix. */
        private String message;
        private String occurredAt;
    }

    @Getter
    @Setter
    public static class Delivery {
        /** Always {@code FAILED}: this object describes artifact delivery, not task status. */
        private String state;
        private String code;
        private String message;
        private Integer attempts;
        private Integer maxAttempts;
        private String lastFailureAt;
        private boolean autoRetryStopped;
    }

    @Getter
    @Setter
    public static class Action {
        private String eventId;
        private Long seq;
        /** ISO-8601 event time reported by the runtime. */
        private String eventTime;
        private String eventType;
        /** Stable display category, e.g. {@code SDLC_STEP}, {@code FILE_EDIT}, {@code COMMAND}. */
        private String actionType;
        /** Human readable, sanitized and length bounded summary. */
        private String summary;
        /** Assigned only by the server when no safe reported summary exists. */
        private String summaryOrigin;
        /** Existing sanitized, length-bounded target used in that fallback. */
        private String summaryTarget;
        /** {@code RUNNING}, {@code COMPLETED}, {@code FAILED}, {@code PAUSED}, {@code RESUMED}, {@code CANCELLED} or {@code INFO}. */
        private String status;
        private Long stepId;
        private String stepKey;
        private String stepName;
        private Long agentId;
        private Long dispatchId;
        private Integer attempt;
    }
}
