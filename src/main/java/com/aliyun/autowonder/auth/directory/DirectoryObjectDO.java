package com.aliyun.autowonder.auth.directory;

import lombok.Getter;
import lombok.Setter;

import java.util.Date;

/**
 * 来源目录对象（directory_object）：人员、组织、组三类共用一张表，以 {@code (source_id, object_type, external_id)} 唯一。{@code
 * attributes_json} 是脱敏后的 来源字段投影，可选字段缺失或格式异常时按“无该字段”处理。
 */
@Getter
@Setter
public class DirectoryObjectDO {
    private Long id;
    private Long sourceId;

    /** USER/ORG/GROUP。 */
    private String objectType;

    /** 来源内稳定标识（员工 userId、部门 ID、SCIM 资源 id）。 */
    private String externalId;

    private String displayName;

    /** 组织/组的父节点稳定标识，用于还原层级。 */
    private String parentExternalId;

    private String attributesJson;

    /** 1 在职/有效 / 0 已停用或移出。 */
    private Integer active;

    private Date gmtCreate;
    private Date gmtModified;
}
