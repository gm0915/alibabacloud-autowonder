package com.aliyun.autowonder.workitem.dto;

import lombok.Getter;
import lombok.Setter;
import java.util.Date;
import java.util.List;

@Getter
@Setter
public class CommentVO {
    private Long id;
    private Long workitemId;
    private String authorType;
    private Long authorRef;
    private String contentMd;
    private Date gmtCreate;
    /** The comment was saved, but the listed execution interactions were not started. */
    private List<InteractionWarning> interactionWarnings;

    public record InteractionWarning(String code, String reason, String discussionKey, String message) {}
}
