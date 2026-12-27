package com.aliyun.autowonder.dispatch;

import com.aliyun.autowonder.json.JSONArray;
import com.aliyun.autowonder.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/**
 * Structured detail for a rejected cross-employee handoff. It keeps the raw reason code while
 * carrying enough context (target identity, missing configuration, repair hint) for localized UI.
 */
public record HandoffFailureDetail(
        String reasonCode,
        String targetType,
        Long targetRef,
        String targetName,
        String targetRoleCode,
        List<String> missingItems,
        String suggestionKey,
        Integer candidateCount) {

    /** Runtime event type persisted for the rejected handoff of a dispatch. */
    public static final String EVENT_TYPE = "dispatch.handoff_rejected";

    public HandoffFailureDetail {
        missingItems = missingItems == null ? List.of() : List.copyOf(missingItems);
    }

    public JSONObject toJson() {
        JSONArray items = new JSONArray();
        missingItems.forEach(items::add);
        return new JSONObject()
                .fluentPut("reasonCode", reasonCode)
                .fluentPut("targetType", targetType)
                .fluentPut("targetRef", targetRef)
                .fluentPut("targetName", targetName)
                .fluentPut("targetRoleCode", targetRoleCode)
                .fluentPut("missingItems", items)
                .fluentPut("suggestionKey", suggestionKey)
                .fluentPut("candidateCount", candidateCount);
    }

    /** Parses a persisted detail JSON, or returns null when the payload is unusable. */
    public static HandoffFailureDetail fromJson(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return fromJson(JSONObject.parseObject(raw));
        } catch (RuntimeException malformed) {
            return null;
        }
    }

    public static HandoffFailureDetail fromJson(JSONObject json) {
        if (json == null || json.getString("reasonCode") == null) {
            return null;
        }
        List<String> missing = new ArrayList<>();
        JSONArray items = json.getJSONArray("missingItems");
        if (items != null) {
            for (Object item : items) {
                if (item != null) {
                    missing.add(String.valueOf(item));
                }
            }
        }
        return new HandoffFailureDetail(
                json.getString("reasonCode"),
                json.getString("targetType"),
                json.getLong("targetRef"),
                json.getString("targetName"),
                json.getString("targetRoleCode"),
                missing,
                json.getString("suggestionKey"),
                json.getInteger("candidateCount"));
    }
}
