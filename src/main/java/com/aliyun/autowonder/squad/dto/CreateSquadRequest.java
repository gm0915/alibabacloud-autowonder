package com.aliyun.autowonder.squad.dto;

import lombok.Getter;
import lombok.Setter;

import java.util.List;

@Getter
@Setter
public class CreateSquadRequest {
    private String name;
    private String description;
    private Long ownerId;
    private List<Long> agentIds;
    private boolean initialPlanning;
}
