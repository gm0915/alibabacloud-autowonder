package com.aliyun.autowonder.sdlc.dto;

import lombok.Getter;
import lombok.Setter;

import java.util.ArrayList;
import java.util.List;

/**
 * Semantic diff between two SDLC content versions. Steps are matched by stable identity
 * (code when present, otherwise name) so a reorder is reported as an order change rather
 * than a delete plus an add.
 */
@Getter
@Setter
public class SdlcVersionDiffVO {

    private Integer baseVersionNo;
    private Integer targetVersionNo;
    private List<FieldChange> metaChanges = new ArrayList<>();
    private List<StepDiff> steps = new ArrayList<>();
    private int addedCount;
    private int removedCount;
    private int changedCount;
    private int unchangedCount;

    public boolean isIdentical() {
        return metaChanges.isEmpty() && addedCount == 0 && removedCount == 0 && changedCount == 0;
    }

    @Getter
    @Setter
    public static class FieldChange {
        private String field;
        private String baseValue;
        private String targetValue;

        public FieldChange() {
        }

        public FieldChange(String field, String baseValue, String targetValue) {
            this.field = field;
            this.baseValue = baseValue;
            this.targetValue = targetValue;
        }
    }

    @Getter
    @Setter
    public static class StepDiff {
        /** ADDED / REMOVED / CHANGED / UNCHANGED */
        private String status;
        private String name;
        private Integer baseStepOrder;
        private Integer targetStepOrder;
        private boolean orderChanged;
        private List<FieldChange> changes = new ArrayList<>();
    }
}
