package com.aliyun.autowonder.skill.dto;

import lombok.Getter;
import lombok.Setter;

import java.util.ArrayList;
import java.util.List;

/**
 * 能力被引用清单：只读视图，按数字员工分组并列出当前在线/草稿/待审核版本的引用。
 * 标识符以十进制字符串返回，避免前端 JS 精度丢失。
 */
@Getter
@Setter
public class SkillReferencesVO {
    private String skillId;
    private int agentCount;
    private List<AgentReference> agents = new ArrayList<>();

    @Getter
    @Setter
    public static class AgentReference {
        private String agentId;
        private String agentName;
        private String editingStatus;
        private List<VersionReference> references = new ArrayList<>();
    }

    @Getter
    @Setter
    public static class VersionReference {
        private String source;
        private Integer versionNo;
    }
}
