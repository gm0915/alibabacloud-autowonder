package com.aliyun.autowonder.environment;

import com.aliyun.autowonder.audit.AuditLogRecord;
import com.aliyun.autowonder.audit.AuditLogService;
import com.aliyun.autowonder.common.error.BizException;
import com.aliyun.autowonder.common.error.ErrorCode;
import com.aliyun.autowonder.security.crypto.SecretCrypto;
import com.aliyun.autowonder.common.i18n.SystemMessages;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Objects;
import java.util.regex.Pattern;

@Service
public class EnvironmentVariableService {
    private static final String MASK = "**";
    private static final Pattern NAME_PATTERN = Pattern.compile("[A-Za-z_][A-Za-z0-9_]*");

    private final EnvironmentVariableDao dao;
    private final SecretCrypto secretCrypto;
    private final AuditLogService auditLogService;

    public EnvironmentVariableService(EnvironmentVariableDao dao, SecretCrypto secretCrypto,
                                      AuditLogService auditLogService) {
        this.dao = dao;
        this.secretCrypto = secretCrypto;
        this.auditLogService = auditLogService;
    }

    public List<EnvironmentVariableVO> list(long tenantId) {
        return dao.listActive(tenantId).stream()
                .map(variable -> toVO(variable, variable.getOnlineMountCount(), variable.getDraftMountCount()))
                .toList();
    }

    @Transactional
    public EnvironmentVariableVO create(long tenantId, long userId,
                                        CreateEnvironmentVariableRequest request) {
        if (request == null || request.getValue() == null) {
            throw new BizException(ErrorCode.ENVIRONMENT_VARIABLE_VALUE_REQUIRED);
        }
        String name = validateName(request.getName());
        ensureNameAvailable(tenantId, name, null);

        EnvironmentVariableValueType requestedType =
                EnvironmentVariableValueType.parseRequest(request.getValueType());
        EnvironmentVariableValueType valueType = requestedType == null
                ? EnvironmentVariableValueType.SECRET : requestedType;
        EnvironmentVariableDO variable = new EnvironmentVariableDO();
        variable.setTenantId(tenantId);
        variable.setName(name);
        variable.setValueType(valueType.name());
        variable.setCredentialRef(credentialRefFor(valueType, request.getValue()));
        variable.setPlainValue(plainValueFor(valueType, request.getValue()));
        variable.setDescription(normalizeDescription(request.getDescription()));
        variable.setDescriptionLabelKey(EnvironmentVariablePreset.labelKeyFor(request.getPresetKey(), name));
        variable.setCreatorId(userId);
        variable.setModifierId(userId);
        variable.setVersion(0);
        try {
            dao.insert(variable);
        } catch (DuplicateKeyException e) {
            throw new BizException(ErrorCode.ENVIRONMENT_VARIABLE_NAME_CONFLICT);
        }
        EnvironmentVariableDO persisted = requireActive(tenantId, variable.getId());
        audit(tenantId, userId, "CREATE", persisted);
        return toVO(persisted, 0, 0);
    }

    @Transactional
    public EnvironmentVariableVO update(long tenantId, long userId, long id,
                                        UpdateEnvironmentVariableRequest request) {
        EnvironmentVariableDO current = requireActive(tenantId, id);
        if (request == null) {
            throw new BizException(ErrorCode.PARAM_INVALID);
        }
        if (request.isUpdateValue() == null) {
            throw BizException.keyed(ErrorCode.PARAM_INVALID, "environment.update_value_required", new Object[0], "updateValue 参数必须显式提供");
        }
        String name = validateName(request.getName());
        ensureNameAvailable(tenantId, name, id);
        String description = normalizeDescription(request.getDescription());
        EnvironmentVariableValueType currentType =
                EnvironmentVariableValueType.fromStored(current.getValueType());
        EnvironmentVariableValueType requestedType =
                EnvironmentVariableValueType.parseRequest(request.getValueType());
        EnvironmentVariableValueType targetType = requestedType == null ? currentType : requestedType;
        // 私密转明文是单向公开动作：绝不解密或沿用原密文，必须重新输入新值。
        if (currentType == EnvironmentVariableValueType.SECRET
                && targetType == EnvironmentVariableValueType.PLAIN) {
            requireReplacementValueForSecretToPlain(request);
        }
        // 名称或说明被用户修改后，预置说明来源失效；仅更新值/版本时保留来源键。
        boolean presetSourceChanged = !name.equals(current.getName())
                || !Objects.equals(description, current.getDescription());
        String descriptionLabelKey = presetSourceChanged ? null : current.getDescriptionLabelKey();
        int rows;
        try {
            if (Boolean.TRUE.equals(request.isUpdateValue())) {
                if (request.getValue() == null) {
                    throw new BizException(ErrorCode.ENVIRONMENT_VARIABLE_VALUE_REQUIRED);
                }
                rows = dao.updateValue(tenantId, id, name, description, targetType.name(),
                        credentialRefFor(targetType, request.getValue()),
                        plainValueFor(targetType, request.getValue()), userId, current.getVersion());
            } else if (targetType != currentType) {
                // 私密转明文已在上方强制要求新值，此处只剩明文转私密：以库内明文加密。
                String existingValue = readStoredPlainValue(current);
                rows = dao.updateValue(tenantId, id, name, description, targetType.name(),
                        credentialRefFor(targetType, existingValue),
                        plainValueFor(targetType, existingValue), userId, current.getVersion());
            } else {
                rows = dao.updateMetadata(tenantId, id, name, description, userId, current.getVersion());
            }
        } catch (DuplicateKeyException e) {
            throw new BizException(ErrorCode.ENVIRONMENT_VARIABLE_NAME_CONFLICT);
        }
        if (rows == 0) {
            throw new BizException(ErrorCode.ENVIRONMENT_VARIABLE_VERSION_CONFLICT);
        }
        dao.updateDescriptionLabelKey(tenantId, id, descriptionLabelKey);
        EnvironmentVariableDO persisted = requireActive(tenantId, id);
        audit(tenantId, userId, "UPDATE", persisted);
        List<EnvironmentVariableDO> mounts = dao.countMounts(tenantId, id);
        EnvironmentVariableDO mount = mounts == null || mounts.isEmpty() ? null : mounts.get(0);
        return mount == null
                ? toVO(persisted, 0, 0)
                : toVO(persisted, mount.getOnlineMountCount(), mount.getDraftMountCount());
    }

    @Transactional
    public void delete(long tenantId, long userId, long id) {
        EnvironmentVariableDO variable = dao.findActiveByIdForUpdate(tenantId, id);
        if (variable == null) {
            throw new BizException(ErrorCode.ENVIRONMENT_VARIABLE_NOT_FOUND);
        }
        List<EnvironmentVariableReference> references = dao.listActiveReferences(tenantId, id);
        if (references != null && !references.isEmpty()) {
            throw BizException.keyed(ErrorCode.ENVIRONMENT_VARIABLE_DELETE_IN_USE,
                    "environment.references_in_use", new Object[]{displayReferences(references)},
                    describeReferences(references));
        }
        if (dao.softDelete(tenantId, id, variable.getVersion(), userId) == 0) {
            throw new BizException(ErrorCode.ENVIRONMENT_VARIABLE_VERSION_CONFLICT);
        }
        audit(tenantId, userId, "DELETE", variable);
    }

    private EnvironmentVariableDO requireActive(long tenantId, long id) {
        EnvironmentVariableDO variable = dao.findActiveById(tenantId, id);
        if (variable == null) {
            throw new BizException(ErrorCode.ENVIRONMENT_VARIABLE_NOT_FOUND);
        }
        return variable;
    }

    private void ensureNameAvailable(long tenantId, String name, Long currentId) {
        EnvironmentVariableDO conflict = dao.findActiveByNameIgnoreCase(tenantId, name);
        if (conflict != null && !conflict.getId().equals(currentId)) {
            throw new BizException(ErrorCode.ENVIRONMENT_VARIABLE_NAME_CONFLICT);
        }
    }

    private String validateName(String rawName) {
        String name = rawName == null ? "" : rawName.trim();
        if (name.length() > 128 || !NAME_PATTERN.matcher(name).matches()) {
            throw new BizException(ErrorCode.ENVIRONMENT_VARIABLE_NAME_INVALID);
        }
        if (EnvironmentVariableNamePolicy.isReserved(name)) {
            throw new BizException(ErrorCode.ENVIRONMENT_VARIABLE_NAME_RESERVED);
        }
        return name;
    }

    private String normalizeDescription(String description) {
        if (description == null) {
            return null;
        }
        String trimmed = description.trim();
        if (trimmed.length() > 512) {
            throw BizException.keyed(ErrorCode.PARAM_INVALID, "environment.description_too_long", new Object[]{512}, "环境变量说明不能超过512个字符");
        }
        return trimmed.isEmpty() ? null : trimmed;
    }

    private EnvironmentVariableVO toVO(EnvironmentVariableDO variable, Integer onlineMountCount,
                                       Integer draftMountCount) {
        EnvironmentVariableValueType valueType =
                EnvironmentVariableValueType.fromStored(variable.getValueType());
        String value = valueType == EnvironmentVariableValueType.PLAIN
                ? variable.getPlainValue() : MASK;
        return new EnvironmentVariableVO(variable.getId(), variable.getName(), value, valueType.name(),
                variable.getDescription(), variable.getDescriptionLabelKey(),
                variable.getGmtCreate(), variable.getGmtModified(),
                variable.getVersion(), mountCount(onlineMountCount), mountCount(draftMountCount));
    }

    /** 私密行落在 credential_ref，明文行落在 plain_value；同一行只保留一种表示。 */
    private String credentialRefFor(EnvironmentVariableValueType valueType, String value) {
        return valueType == EnvironmentVariableValueType.PLAIN ? "" : secretCrypto.encrypt(value);
    }

    private String plainValueFor(EnvironmentVariableValueType valueType, String value) {
        return valueType == EnvironmentVariableValueType.PLAIN ? value : null;
    }

    private String readStoredPlainValue(EnvironmentVariableDO variable) {
        String plain = variable.getPlainValue();
        if (plain == null) {
            throw valueConversionFailed();
        }
        return plain;
    }

    /** 私密转明文只接受显式替换，且新值不能为空或空白；绝不读取或解密原密文。 */
    private void requireReplacementValueForSecretToPlain(UpdateEnvironmentVariableRequest request) {
        if (!Boolean.TRUE.equals(request.isUpdateValue())
                || request.getValue() == null
                || request.getValue().isBlank()) {
            throw BizException.keyed(ErrorCode.PARAM_INVALID,
                    "environment.secret_to_plain_value_required", new Object[0],
                    "私密环境变量转为明文时必须重新输入新值");
        }
    }

    private BizException valueConversionFailed() {
        return BizException.keyed(ErrorCode.SYSTEM_ERROR, "environment.value_conversion_failed",
                new Object[0], "环境变量原值无法读取，无法切换存储方式");
    }

    private static int mountCount(Integer value) {
        return value == null ? 0 : value;
    }

    private void audit(long tenantId, long userId, String action, EnvironmentVariableDO variable) {
        AuditLogRecord record = new AuditLogRecord();
        record.setTenantId(tenantId);
        record.setActorId(userId);
        record.setActorType("HUMAN");
        record.setModule("ENVIRONMENT_VARIABLE");
        record.setAction(action);
        record.setTargetType("ENVIRONMENT_VARIABLE");
        record.setTargetId(variable.getId());
        record.setTriggerType("EVENT");
        record.setTriggerSource("WEB");
        record.setEventType("ENVIRONMENT_VARIABLE_LIBRARY");
        record.detail("name", variable.getName());
        record.detail("valueType",
                EnvironmentVariableValueType.fromStored(variable.getValueType()).name());
        auditLogService.recordRequired(record);
    }

    private String displayReferences(List<EnvironmentVariableReference> references) {
        // ponytail: Current-operation text; a future cached client needs explicit source projection to change languages.
        return references.stream().map(ref -> {
            String name = ref.getAgentName() == null || ref.getAgentName().isBlank()
                    ? SystemMessages.render("environment.agent_fallback", null, "数字员工") : ref.getAgentName();
            boolean online = "ONLINE".equals(ref.getRefType());
            String key = ref.getVersionNo() == null
                    ? (online ? "environment.reference_online" : "environment.reference_editing")
                    : (online ? "environment.reference_online_version" : "environment.reference_editing_version");
            return SystemMessages.render(key,
                    new Object[]{name, String.valueOf(ref.getAgentId()), String.valueOf(ref.getVersionNo())}, null);
        }).collect(java.util.stream.Collectors.joining(
                SystemMessages.render("environment.reference_separator", null, "；")));
    }

    private String describeReferences(List<EnvironmentVariableReference> references) {
        String detail = references.stream().map(ref -> {
            String name = ref.getAgentName() == null || ref.getAgentName().isBlank()
                    ? "数字员工" : ref.getAgentName();
            String kind = "ONLINE".equals(ref.getRefType()) ? "在线版本" : "编辑草稿";
            String version = ref.getVersionNo() == null ? "" : " v" + ref.getVersionNo();
            return name + "(#" + ref.getAgentId() + ") " + kind + version;
        }).reduce((left, right) -> left + "；" + right).orElse("");
        return "环境变量仍被数字员工引用,无法删除:" + detail
                + "。请先在对应草稿解除挂载并发布后再删除。";
    }
}
