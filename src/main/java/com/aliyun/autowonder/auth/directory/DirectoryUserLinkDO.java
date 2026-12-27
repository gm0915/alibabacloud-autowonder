package com.aliyun.autowonder.auth.directory;

import lombok.Getter;
import lombok.Setter;

import java.util.Date;

/** 来源人员与内部账号的映射（directory_user_link）。脱管时保留历史行（RELEASED）， 只有 ACTIVE 行参与展示与同步。 */
@Getter
@Setter
public class DirectoryUserLinkDO {
    private Long id;
    private Long sourceId;

    /** 来源人员稳定标识。 */
    private String externalId;

    /** AW 内部用户 ID。 */
    private Long userId;

    /** ACTIVE/RELEASED。 */
    private String status;

    private Date linkedAt;
    private Date releasedAt;
    private Date gmtCreate;
    private Date gmtModified;
}
