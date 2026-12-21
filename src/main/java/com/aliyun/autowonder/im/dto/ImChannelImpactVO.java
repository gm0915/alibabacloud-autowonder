package com.aliyun.autowonder.im.dto;

import lombok.Getter;
import lombok.Setter;

/** Binding impact of the draft identity. Only aggregate counts cross the API boundary. */
@Getter
@Setter
public class ImChannelImpactVO {
    private String provider;
    private String robotMode;
    private boolean savedGroupConfigured;
    private boolean sameIdentity;
    private boolean identityChanged;
    private int groupBindingCount;
    /** True when a changed identity affects bound groups and saving needs explicit confirmation. */
    private boolean requireConfirmation;
    private String currentGroupAppKey;
    private String currentGroupRobotCode;
    private String newGroupAppKey;
    private String newGroupRobotCode;
}