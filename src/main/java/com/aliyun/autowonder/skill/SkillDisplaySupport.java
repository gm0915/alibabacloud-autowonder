package com.aliyun.autowonder.skill;

import com.aliyun.autowonder.common.error.BizException;
import com.aliyun.autowonder.common.error.ErrorCode;

/** 展示名称/描述的规范化与存储规则：与默认值相同存 NULL（跟随默认），显式空串可清空描述。 */
final class SkillDisplaySupport {
    static final int MAX_NAME_LENGTH = 128;
    static final int MAX_DESCRIPTION_LENGTH = 2048;

    private SkillDisplaySupport() {}

    static String requireDisplayName(String raw) {
        if (raw == null) {
            throw BizException.keyed(ErrorCode.PARAM_INVALID, "skill.display_fields_required", new Object[]{},
                    "缺少 displayName、displayDescription、version 或 displayVersion 参数");
        }
        String trimmed = raw.trim();
        int length = trimmed.codePointCount(0, trimmed.length());
        if (length < 1 || length > MAX_NAME_LENGTH) {
            throw BizException.keyed(ErrorCode.PARAM_INVALID, "skill.display_name_invalid", new Object[]{},
                    "展示名称去掉首尾空白后必须为 1 到 128 个字符");
        }
        return trimmed;
    }

    static String requireDisplayDescription(String raw) {
        if (raw == null) {
            throw BizException.keyed(ErrorCode.PARAM_INVALID, "skill.display_fields_required", new Object[]{},
                    "缺少 displayName、displayDescription、version 或 displayVersion 参数");
        }
        int length = raw.codePointCount(0, raw.length());
        if (length > MAX_DESCRIPTION_LENGTH) {
            throw BizException.keyed(ErrorCode.PARAM_INVALID, "skill.display_description_too_long", new Object[]{},
                    "展示描述最多 2048 个字符");
        }
        return raw;
    }

    static String optionalDisplayName(String raw) {
        if (raw == null) {
            return null;
        }
        return requireDisplayName(raw);
    }

    static String optionalDisplayDescription(String raw) {
        if (raw == null) {
            return null;
        }
        return requireDisplayDescription(raw);
    }

    static String storedDisplayName(String normalizedName, String technicalName) {
        return normalizedName.equals(technicalName) ? null : normalizedName;
    }

    static String storedDisplayDescription(String rawDescription, String technicalDescription) {
        return rawDescription.equals(defaultDescription(technicalDescription)) ? null : rawDescription;
    }

    static String defaultDescription(String technicalDescription) {
        return technicalDescription == null ? "" : technicalDescription;
    }

    static int displayVersionOf(SkillDO skill) {
        return skill.getDisplayVersion() == null ? 0 : skill.getDisplayVersion();
    }
}
