package com.aliyun.autowonder.workitem.dto;

import lombok.Getter;
import lombok.Setter;

/** Saves execution targets only; starting delivery is a separate, approval-gated operation. */
@Getter
@Setter
public class ConfigureDeliveryRequest {
    private Long agentId;
    private Long sdlcId;
    private Long squadId;
}
