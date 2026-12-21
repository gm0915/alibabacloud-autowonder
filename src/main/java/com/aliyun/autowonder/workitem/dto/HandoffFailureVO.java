package com.aliyun.autowonder.workitem.dto;

import lombok.Getter;
import lombok.Setter;

import java.util.List;

/** Structured, user-facing explanation of a rejected cross-employee handoff. */
@Getter
@Setter
public class HandoffFailureVO {
    private String reasonCode;
    private String targetType;
    private Long targetRef;
    private String targetName;
    private String targetRoleCode;
    private List<String> missingItems;
    private String suggestionKey;
    /** Localized repair hint rendered from the suggestion key in the current request language. */
    private String suggestion;
    private Integer candidateCount;
    /** Localized message for the current request language; null when no guided message exists. */
    private String message;
}
