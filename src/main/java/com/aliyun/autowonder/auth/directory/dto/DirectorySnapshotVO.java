package com.aliyun.autowonder.auth.directory.dto;

import lombok.Getter;
import lombok.Setter;

import java.util.ArrayList;
import java.util.Date;
import java.util.List;

/** 目录来源的只读快照（平台管理员预览）。结构与同步任务使用的层级/成员关系一致， 只包含脱敏字段：不含凭据、不含来源原始响应。 */
@Getter
@Setter
public class DirectorySnapshotVO {
    private Long sourceId;
    private String sourceName;
    private Date lastSuccessfulSyncAt;

    /** 组织与组，按 id 升序。 */
    private List<Organization> organizations = new ArrayList<>();

    /** 有效人员，按 sourceMemberId 升序。 */
    private List<Record> records = new ArrayList<>();

    /** 组织节点：{@code kind} 为 DEPARTMENT（ORG）或 GROUP。 */
    @Getter
    @Setter
    public static class Organization {
        private String id;
        private String name;
        private String kind;
        private String parentId;

        /** 来源 attributesJson 中明示的负责人；缺失或格式异常时为 null。 */
        private String managerId;
    }

    /** 人员行：来源标识、所属部门/组与内部账号映射。 */
    @Getter
    @Setter
    public static class Record {
        /** 来源人员稳定标识（directory_object.external_id）。 */
        private String sourceMemberId;

        /** 来源 SCIM 资源 id（attributesJson.scimExternalId），无则 null。 */
        private String scimExternalId;

        private String displayName;
        private List<String> departmentIds = new ArrayList<>();

        /** 来源明示的主部门（isPrimary = 1 的 ORG 目标），无则 null。 */
        private String primaryDepartmentId;

        private List<String> groupIds = new ArrayList<>();

        /** 已绑定内部账号时非空。 */
        private Long userId;

        /** attributesJson.userName 或空；快照不反查用户表。 */
        private String username;

        private String managerId;

        /** 创建来源证据暂不在快照中解析，保留 null。 */
        private String creationOrigin;

        /** 该账号绑定的全部有效来源名称（含跨来源），未绑定时为空列表。 */
        private List<String> managedSources = new ArrayList<>();
    }
}
