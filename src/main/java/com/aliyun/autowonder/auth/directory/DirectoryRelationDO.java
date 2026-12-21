package com.aliyun.autowonder.auth.directory;

import lombok.Getter;
import lombok.Setter;

import java.util.Date;

/** 来源目录成员关系边（directory_relation）：人员/组加入部门或组的一条边， {@code is_primary = 1} 表示来源明示的主部门。 */
@Getter
@Setter
public class DirectoryRelationDO {
    private Long id;
    private Long sourceId;

    /** USER/GROUP。 */
    private String ownerType;

    private String ownerExternalId;

    /** MEMBER_OF 成员关系；MANAGED_BY 负责人关系，不构成组织成员授权。 */
    private String relationType;

    /** 被加入的部门/组稳定标识。 */
    private String targetExternalId;

    /** 1 来源明示的主部门。 */
    private Integer isPrimary;

    private Date gmtCreate;
    private Date gmtModified;
}
