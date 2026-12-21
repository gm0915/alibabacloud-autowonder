package com.aliyun.autowonder.auth.directory;

import com.aliyun.autowonder.auth.directory.dto.DirectorySourceVO;
import com.aliyun.autowonder.auth.directory.dto.UpdateDirectorySourceRequest;
import com.aliyun.autowonder.auth.federation.FederationConnectionDO;
import com.aliyun.autowonder.auth.federation.FederationConnectionDao;
import com.aliyun.autowonder.common.error.BizException;
import com.aliyun.autowonder.common.error.ErrorCode;

import lombok.Getter;
import lombok.Setter;

import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/** 目录来源的查询与管理写入：平台管理员可见全部来源（含已暂停）。 名称解析、存在性校验与混合用途关联校验集中在这里；凭据摘要永不进入返回对象。 */
@Service
public class DirectorySourceService {

    private static final int MAX_NAME_LENGTH = 128;

    @org.springframework.beans.factory.annotation.Autowired private DirectoryWriteDao writeDao;

    private final DirectorySourceDao directorySourceDao;
    private final FederationConnectionDao federationConnectionDao;

    public DirectorySourceService(
            DirectorySourceDao directorySourceDao,
            FederationConnectionDao federationConnectionDao) {
        this.directorySourceDao = directorySourceDao;
        this.federationConnectionDao = federationConnectionDao;
    }

    /** 全部来源的 {id, name}，按 id 升序；快照等只读调用沿用该最小投影。 */
    public List<SourceItem> listSources() {
        List<SourceItem> items = new ArrayList<>();
        for (DirectorySourceDO source : directorySourceDao.listAll()) {
            SourceItem item = new SourceItem();
            item.setId(source.getId());
            item.setName(source.getName());
            items.add(item);
        }
        return items;
    }

    /** 平台管理「已配置连接」的目录来源列表，含脱敏管理字段。 */
    public List<DirectorySourceVO> listSourceDetails() {
        List<DirectorySourceVO> items = new ArrayList<>();
        for (DirectorySourceDO source : directorySourceDao.listAll()) {
            items.add(toVO(source));
        }
        return items;
    }

    /** 单条目录来源的脱敏详情。 */
    public DirectorySourceVO getSource(Long sourceId) {
        return toVO(findRequired(sourceId));
    }

    /** 按 sourceId 更新名称、启停与关联连接。省略字段保持原值；写入后重新读取返回。 关联连接必须存在且未被其他来源占用，避免同名/同号实例在混合用途中串用。 */
    @org.springframework.transaction.annotation.Transactional
    public DirectorySourceVO updateSource(Long sourceId, UpdateDirectorySourceRequest request) {
        DirectorySourceDO current =
                writeDao == null ? findRequired(sourceId) : writeDao.lockSource(sourceId);
        if (current == null)
            throw new BizException(ErrorCode.FEDERATION_DIRECTORY_SOURCE_NOT_FOUND);
        UpdateDirectorySourceRequest update =
                request == null ? new UpdateDirectorySourceRequest() : request;

        String name = update.getName() == null ? current.getName() : update.getName().trim();
        if (name == null || name.isEmpty() || name.length() > MAX_NAME_LENGTH) {
            throw new BizException(ErrorCode.FEDERATION_DIRECTORY_SOURCE_NAME_INVALID);
        }

        Integer enabled = current.getEnabled();
        if (update.getEnabled() != null) {
            if (update.getEnabled() != 0 && update.getEnabled() != 1) {
                throw new BizException(ErrorCode.FEDERATION_DIRECTORY_SOURCE_STATUS_INVALID);
            }
            enabled = update.getEnabled();
        }

        Long connectionId = current.getConnectionId();
        if (Boolean.TRUE.equals(update.getClearConnection())) {
            if (update.getConnectionId() != null) {
                throw new BizException(ErrorCode.FEDERATION_CONFIG_INVALID);
            }
            connectionId = null;
        } else if (update.getConnectionId() != null) {
            connectionId = update.getConnectionId();
        }
        if (!Objects.equals(connectionId, current.getConnectionId()) && connectionId != null) {
            if (writeDao != null && writeDao.objectCount(sourceId) > 0) {
                throw new BizException(ErrorCode.FEDERATION_DIRECTORY_SOURCE_LINK_CONFLICT);
            }
            validateLink(sourceId, connectionId);
        }

        if (update.getEnabled() != null && Integer.valueOf(1).equals(enabled) && writeDao != null) {
            DirectoryConfigurationDO configuration = writeDao.configuration(sourceId);
            if (configuration == null
                    || !Objects.equals(
                            configuration.getVersion(), configuration.getCheckedVersion())) {
                throw new BizException(ErrorCode.FEDERATION_CONFIG_INVALID);
            }
        }

        current.setName(name);
        current.setEnabled(enabled);
        current.setConnectionId(connectionId);
        directorySourceDao.update(current);
        return toVO(findRequired(sourceId));
    }

    /** 快照等按 id 读取的入口：不存在统一报目录来源不可见，避免与普通资源 404 混淆。 */
    public DirectorySourceDO findRequired(Long sourceId) {
        DirectorySourceDO source = sourceId == null ? null : directorySourceDao.findById(sourceId);
        if (source == null) {
            throw new BizException(ErrorCode.FEDERATION_DIRECTORY_SOURCE_NOT_FOUND);
        }
        return source;
    }

    private void validateLink(Long sourceId, Long connectionId) {
        FederationConnectionDO connection = federationConnectionDao.findById(connectionId);
        if (connection == null) {
            throw new BizException(ErrorCode.FEDERATION_DIRECTORY_SOURCE_LINK_CONFLICT);
        }
        DirectorySourceDO linked = directorySourceDao.findByConnectionId(connectionId);
        if (linked != null && !Objects.equals(linked.getId(), sourceId)) {
            throw new BizException(ErrorCode.FEDERATION_DIRECTORY_SOURCE_LINK_CONFLICT);
        }
    }

    private DirectorySourceVO toVO(DirectorySourceDO source) {
        DirectorySourceVO vo = new DirectorySourceVO();
        vo.setId(source.getId());
        vo.setName(source.getName());
        vo.setSourceType(source.getSourceType());
        vo.setConnectionId(source.getConnectionId());
        if (source.getConnectionId() != null) {
            FederationConnectionDO connection =
                    federationConnectionDao.findById(source.getConnectionId());
            vo.setConnectionName(connection == null ? null : connection.getName());
            vo.setPurpose("MIXED");
        } else {
            vo.setPurpose("DIRECTORY");
        }
        vo.setTenantScope(source.getTenantScope());
        vo.setCredentialConfigured(
                source.getCredentialHash() != null && !source.getCredentialHash().isBlank());
        vo.setCredentialHint(source.getCredentialHint());
        vo.setEnabled(source.getEnabled());
        vo.setLastSuccessfulSyncAt(source.getLastSuccessfulSyncAt());
        vo.setGmtModified(source.getGmtModified());
        return vo;
    }

    /** 来源下拉与名称映射的最小投影。 */
    @Getter
    @Setter
    public static class SourceItem {
        private Long id;
        private String name;
    }
}
