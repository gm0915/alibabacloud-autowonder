package com.aliyun.autowonder.im.dto;

import lombok.Getter;
import lombok.Setter;

import javax.validation.Valid;
import javax.validation.constraints.Size;

/**
 * One atomic channel change: robot mode, the Feishu subscription mode and both bot drafts share
 * one expected channel version. Legacy single-purpose endpoints are not accepted here.
 */
@Getter
@Setter
public class UpdateImChannelConfigRequest {
    private Integer expectedVersion;
    @Size(max = 16)
    private String robotMode;
    @Size(max = 16)
    private String subscriptionMode;
    @Valid
    private ImBotUpdate unified;
    @Valid
    private ImBotUpdate notify;
    @Valid
    private ImBotUpdate group;
    /** Saved identity change with existing group bindings requires an explicit confirmation. */
    private boolean impactConfirmed;
}