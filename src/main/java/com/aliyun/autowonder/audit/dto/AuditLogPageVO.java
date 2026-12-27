package com.aliyun.autowonder.audit.dto;

import lombok.Getter;
import lombok.Setter;

import java.util.List;

@Getter
@Setter
public class AuditLogPageVO {
    private List<AuditLogVO> list;
    private boolean hasMore;
    private String nextCursor;
}
