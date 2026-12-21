package com.aliyun.autowonder.auth.directory;

import com.fasterxml.jackson.annotation.JsonIgnore;

import lombok.Getter;
import lombok.Setter;

import java.util.Date;

@Getter
@Setter
public class DirectoryProposalDO {
    private String id;
    private Long sourceId;
    private Long version;
    private String status;
    private Date createdAt;
    private Long reviewedBy;
    private String statsJson;
    @JsonIgnore private String payloadJson;
    @JsonIgnore private String fingerprint;
}
