package com.aliyun.autowonder.im.dto;

import lombok.Getter;
import lombok.Setter;

/** Whole-channel configuration: one unified bot or two split bots, plus the channel version. */
@Getter
@Setter
public class ImChannelConfigVO {
    private String provider;
    private boolean selected;
    private String robotMode;
    private String subscriptionMode;
    private Integer version;
    /** True when a GROUP_CHAT row is persisted, regardless of its enabled flag. */
    private boolean savedGroupConfigured;
    /** Same identity but different stored credentials; the channel still runs per purpose until saved. */
    private boolean legacyConflict;
    private boolean fixedMode;
    private ImBotConfigVO unified;
    private ImBotConfigVO notify;
    private ImBotConfigVO group;
}