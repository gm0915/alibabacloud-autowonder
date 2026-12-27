package com.aliyun.autowonder.environment;

import lombok.Getter;
import lombok.Setter;

/** Internal persistence projection for resolving one agent-version environment snapshot. */
@Getter
@Setter
public class AgentEnvironmentVariableSnapshotRow {
    private Long refTenantId;
    private Long agentVersionId;
    private Long environmentVariableId;
    private Long variableId;
    private Long variableTenantId;
    private String name;
    private String credentialRef;
    private String valueType;
    private String plainValue;

    /** 存量行没有类型时按私密处理，只有显式 PLAIN 才走明文。 */
    public boolean isPlainValue() {
        return EnvironmentVariableValueType.PLAIN.name().equalsIgnoreCase(valueType);
    }
}
