package com.aliyun.autowonder.skill.dto;

import lombok.Getter;
import lombok.Setter;

/** Web 端专用返回体：在通用 SkillVO 之上附加展示字段，MCP 与自进化快照仍使用 SkillVO。 */
@Getter
@Setter
public class SkillWebVO extends SkillVO {
    private String displayName;
    private String displayDescription;
    private Integer displayVersion;
}
