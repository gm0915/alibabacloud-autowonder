package com.aliyun.autowonder.agent.dto;

import lombok.Getter;
import lombok.Setter;

import java.util.List;

@Getter
@Setter
public class CreateAgentRequest {
    private String name;
    private String avatarUrl;
    private String roleName;
    private String roleCode;
    /** REST compatibility field containing the digital worker's SOUL.md Markdown content. */
    private String businessBackground;
    /** REST compatibility field containing the digital worker's AGENT.md Markdown content. */
    private String responsibilities;
    /** Optional SDLC workflow bound to the initial draft version; null means unbound. */
    private Long sdlcId;
    /** Optional evolution mode written to the initial draft identityJson; blank keeps it unset. */
    private String evolutionMode;
    /** Optional repository permissions written to the initial draft version; one entry per repository. */
    private List<RepoPermRequest> repoPerms;
    /** Optional capability ids written to the initial draft version. */
    private List<Long> skillIds;
    /** Optional active environment variable ids written to the initial draft version. */
    private List<Long> environmentVariableIds;
}
