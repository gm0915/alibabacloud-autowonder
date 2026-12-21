package com.aliyun.autowonder.im;

import lombok.Getter;
import lombok.Setter;

import java.util.Date;

/** Channel-level robot mode and event-subscription settings, one row per provider. */
@Getter
@Setter
public class ImChannelSettingsDO {
    private String provider;
    private String robotMode;
    private String subscriptionMode;
    private Integer version;
    /** True once the channel was saved through the atomic configuration entry. */
    private Integer explicitSaved;
    private Date gmtCreate;
    private Date gmtModified;
}