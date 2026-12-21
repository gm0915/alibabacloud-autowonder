package com.aliyun.autowonder.environment;

import com.aliyun.autowonder.common.error.BizException;
import com.aliyun.autowonder.common.error.ErrorCode;

import java.util.Locale;

/** 环境变量存储方式：SECRET 加密存储并以脱敏值返回，PLAIN 明文存储并可直接查看。 */
public enum EnvironmentVariableValueType {
    SECRET,
    PLAIN;

    static final String INVALID_MESSAGE_KEY = "environment.value_type_invalid";

    /** 请求未携带类型时返回 null，由调用方决定默认值或沿用存量类型。 */
    public static EnvironmentVariableValueType parseRequest(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw BizException.keyed(ErrorCode.PARAM_INVALID, INVALID_MESSAGE_KEY, new Object[0],
                    "不支持的存储方式，仅支持 SECRET 或 PLAIN");
        }
    }

    /** 存量行可能没有类型（迁移前写入）或带有未知值，一律按私密处理。 */
    public static EnvironmentVariableValueType fromStored(String stored) {
        return PLAIN.name().equalsIgnoreCase(stored) ? PLAIN : SECRET;
    }
}
