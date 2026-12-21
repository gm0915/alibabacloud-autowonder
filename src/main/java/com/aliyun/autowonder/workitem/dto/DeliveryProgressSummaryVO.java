package com.aliyun.autowonder.workitem.dto;

import lombok.Getter;
import lombok.Setter;

@Getter
@Setter
public class DeliveryProgressSummaryVO {
    /** Opaque cursor over lifecycle events and delivery state; changes whenever the full progress payload can change. */
    private String revision;
    /** 仍有执行在推进，前端据此保持高频轮询。 */
    private Boolean active;
    /** 交付闸门是否已关闭。 */
    private Boolean closed;
}
