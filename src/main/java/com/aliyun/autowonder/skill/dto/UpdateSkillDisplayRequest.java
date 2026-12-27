package com.aliyun.autowonder.skill.dto;

import lombok.Getter;
import lombok.Setter;

@Getter
@Setter
public class UpdateSkillDisplayRequest {
    private Integer version;
    private Integer displayVersion;
    private String displayName;
    private String displayDescription;
}
