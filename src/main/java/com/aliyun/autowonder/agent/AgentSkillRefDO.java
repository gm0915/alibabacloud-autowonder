package com.aliyun.autowonder.agent;

import lombok.Getter;
import lombok.Setter;

/**
 * 能力的有效引用来源：仅未删除数字员工的当前在线版本或当前编辑/待审版本命中，
 * 同时带出当前编辑版本状态，便于识别“草稿已解绑”“解绑待审核”。
 */
@Getter
@Setter
public class AgentSkillRefDO {
    public static final String SOURCE_ONLINE = "ONLINE";
    public static final String SOURCE_DRAFT = "DRAFT";
    public static final String SOURCE_PENDING_REVIEW = "PENDING_REVIEW";

    private Long agentId;
    private String agentName;
    private Long agentVersionId;
    private Integer versionNo;
    private String refSource;
    private String editingStatus;
}
