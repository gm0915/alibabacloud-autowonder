package com.aliyun.autowonder.environment;

import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import javax.validation.constraints.NotNull;

@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
public class UpdateEnvironmentVariableRequest {
    private String name;
    private String description;
    @NotNull
    private Boolean updateValue;
    private String value;
    /** SECRET / PLAIN；不传时保持变量已有类型。 */
    private String valueType;

    public Boolean isUpdateValue() {
        return updateValue;
    }

    public UpdateEnvironmentVariableRequest(String name, String description, Boolean updateValue, String value) {
        this(name, description, updateValue, value, null);
    }
}
