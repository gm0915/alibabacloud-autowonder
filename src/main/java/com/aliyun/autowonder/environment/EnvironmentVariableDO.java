package com.aliyun.autowonder.environment;

import com.aliyun.autowonder.common.entity.BaseDO;
import lombok.Getter;
import lombok.Setter;

@Getter
@Setter
public class EnvironmentVariableDO extends BaseDO {
    private String name;
    /** SECRET 行的 SecretCrypto 密文引用；PLAIN 行为空串。 */
    private String credentialRef;
    /** PLAIN 行的明文值；SECRET 行为 null。 */
    private String plainValue;
    /** SECRET / PLAIN；迁移前存量行为 null，按 SECRET 处理。 */
    private String valueType;
    private String description;
    private String descriptionLabelKey;
    private Integer onlineMountCount;
    private Integer draftMountCount;
}
