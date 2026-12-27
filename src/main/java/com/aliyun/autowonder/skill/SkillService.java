package com.aliyun.autowonder.skill;

import com.aliyun.autowonder.json.JSON;
import com.aliyun.autowonder.json.JSONObject;
import com.aliyun.autowonder.agent.AgentSkillDao;
import com.aliyun.autowonder.agent.AgentSkillRefDO;
import com.aliyun.autowonder.category.CategoryService;
import com.aliyun.autowonder.common.error.BizException;
import com.aliyun.autowonder.common.error.ErrorCode;
import com.aliyun.autowonder.common.result.PageResult;
import com.aliyun.autowonder.skill.dto.CreateSkillRequest;
import com.aliyun.autowonder.skill.dto.SkillReferencesVO;
import com.aliyun.autowonder.skill.dto.SkillVO;
import com.aliyun.autowonder.skill.dto.SkillWebVO;
import com.aliyun.autowonder.skill.dto.UpdateSkillDisplayRequest;
import com.aliyun.autowonder.skill.dto.UpdateSkillRequest;
import com.aliyun.autowonder.user.UserAccountStates;
import com.aliyun.autowonder.user.UserDO;
import com.aliyun.autowonder.user.UserDao;
import com.aliyun.autowonder.security.crypto.SecretCrypto;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.dao.DataAccessException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import java.sql.SQLException;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

@Service
public class SkillService {
    @org.springframework.beans.factory.annotation.Autowired
    private com.aliyun.autowonder.dispatch.ManagedWriteGuard managedWrites;


    private static final Logger log = LoggerFactory.getLogger(SkillService.class);
    private static final Pattern MISSING_CATEGORY_TABLE = Pattern.compile("(?i)Table ['`]([^'`]*\\.)?asset_category(?:_ref)?['`] doesn't exist");

    private static final Pattern HTTP_HEADER_NAME = Pattern.compile("^[!#$%&'*+.^_`|~0-9A-Za-z-]+$");
    private static final Set<String> RESERVED_HEADER_NAMES = Set.of("host", "content-length", "connection", "transfer-encoding");

    private final SkillDao skillDao;
    private final AgentSkillDao agentSkillDao;
    private final UserDao userDao;
    private final SecretCrypto secretCrypto;
    private final CategoryService categoryService;

    public SkillService(SkillDao skillDao, AgentSkillDao agentSkillDao, UserDao userDao) {
        this(skillDao, agentSkillDao, userDao, null, null);
    }

    public SkillService(SkillDao skillDao, AgentSkillDao agentSkillDao, UserDao userDao,
                        SecretCrypto secretCrypto) {
        this(skillDao, agentSkillDao, userDao, secretCrypto, null);
    }

    @Autowired
    public SkillService(SkillDao skillDao, AgentSkillDao agentSkillDao, UserDao userDao,
                        SecretCrypto secretCrypto, CategoryService categoryService) {
        this.skillDao = skillDao;
        this.agentSkillDao = agentSkillDao;
        this.userDao = userDao;
        this.secretCrypto = secretCrypto;
        this.categoryService = categoryService;
    }

    @org.springframework.transaction.annotation.Transactional
    public SkillVO create(CreateSkillRequest req, long tenantId, long userId) {
        if(managedWrites!=null) managedWrites.verifyForCommit(tenantId);
        if (req.getName() == null || req.getName().isBlank()) {
            throw new BizException(ErrorCode.SKILL_NAME_REQUIRED);
        }
        if (req.getType() == null || req.getType().isBlank()) {
            throw new BizException(ErrorCode.SKILL_TYPE_REQUIRED);
        }
        rejectGenericPackagedCapabilityWrite(req.getType());
        String name = req.getName().trim();
        if (skillDao.findByTypeAndName(tenantId, req.getType(), name) != null) {
            throw new BizException(ErrorCode.SKILL_DUPLICATE_NAME);
        }
        releaseSoftDeletedNameIfPresent(tenantId, req.getType(), name);
        SkillDO s = new SkillDO();
        s.setTenantId(tenantId);
        s.setType(req.getType());
        s.setName(name);
        s.setInstallSpec(normalizeInstallSpecForStorage(req.getType(), req.getInstallSpec(), null));
        s.setDescription(req.getDescription());
        s.setSourceType("INSTALL_SPEC");
        s.setCreatorId(userId);
        s.setVersion(0);
        skillDao.insert(s);
        return toVO(s);
    }

    /** 无软删除占位时不执行释放 UPDATE，避免 RR 下空匹配 UPDATE 持有 uk_type_name 间隙锁。 */
    private void releaseSoftDeletedNameIfPresent(long tenantId, String type, String name) {
        if (skillDao.countSoftDeletedName(tenantId, type, name) > 0) {
            skillDao.releaseSoftDeletedName(tenantId, type, name);
        }
    }

    public SkillVO get(long id) {
        SkillDO s = skillDao.findById(id);
        if (s == null) {
            throw new BizException(ErrorCode.SKILL_NOT_FOUND);
        }
        return toVOWithCategory(s);
    }

    /** Web 端详情：附带展示字段，通用 SkillVO/MCP/自进化快照保持原契约。 */
    public SkillWebVO getWeb(long id) {
        SkillDO s = skillDao.findById(id);
        if (s == null) {
            throw new BizException(ErrorCode.SKILL_NOT_FOUND);
        }
        SkillWebVO vo = toWebVO(s);
        if (categoryService != null && s.getTenantId() != null) {
            List<SkillVO> wrapper = new ArrayList<>(1);
            wrapper.add(vo);
            enrichCategory(wrapper, s.getTenantId());
        }
        return vo;
    }

    /** CLI 下载端点使用：按空间校验收录归属，跨空间按无权限拒绝，避免仅凭令牌 subjectId 读取他空间包。 */
    public SkillVO getInTenant(long id, long tenantId) {
        SkillDO s = skillDao.findById(id);
        if (s == null) {
            throw new BizException(ErrorCode.SKILL_NOT_FOUND);
        }
        if (!Long.valueOf(tenantId).equals(s.getTenantId())) {
            throw new BizException(ErrorCode.NO_PERMISSION);
        }
        return toVOWithCategory(s);
    }

    private SkillVO toVOWithCategory(SkillDO s) {
        SkillVO vo = toVO(s);
        if (categoryService != null && s.getTenantId() != null) {
            enrichCategory(List.of(vo), s.getTenantId());
        }
        return vo;
    }

    /**
     * 只读查询引用指定能力的数字员工及其版本来源。按员工合并、按版本去重；
     * 若既有的引用计数仍会阻断删除，但有效引用明细少于计数，说明存在跨空间/已删除等脏引用，
     * 此时返回冲突错误而不是误报“无引用”。
     */
    public SkillReferencesVO listReferences(long id, long tenantId) {
        SkillDO skill = skillDao.findById(id);
        if (skill == null || skill.getTenantId() == null || skill.getTenantId() != tenantId) {
            throw new BizException(ErrorCode.SKILL_NOT_FOUND);
        }
        int blockingCount = agentSkillDao.countBySkillId(id, tenantId);
        List<AgentSkillRefDO> rows = agentSkillDao.listActiveRefsBySkillId(id, tenantId);
        if (rows == null) {
            rows = List.of();
        }
        if (blockingCount > rows.size()) {
            throw new BizException(ErrorCode.CONFLICT);
        }
        Map<Long, SkillReferencesVO.AgentReference> grouped = new LinkedHashMap<>();
        Map<Long, Set<Long>> seenVersions = new HashMap<>();
        for (AgentSkillRefDO row : rows) {
            if (row.getAgentId() == null) {
                throw new BizException(ErrorCode.CONFLICT);
            }
            String source = row.getRefSource();
            if (!AgentSkillRefDO.SOURCE_ONLINE.equals(source)
                    && !AgentSkillRefDO.SOURCE_DRAFT.equals(source)
                    && !AgentSkillRefDO.SOURCE_PENDING_REVIEW.equals(source)) {
                throw new BizException(ErrorCode.CONFLICT);
            }
            SkillReferencesVO.AgentReference agent = grouped.computeIfAbsent(row.getAgentId(), key -> {
                SkillReferencesVO.AgentReference created = new SkillReferencesVO.AgentReference();
                created.setAgentId(String.valueOf(key));
                created.setAgentName(row.getAgentName());
                created.setEditingStatus(row.getEditingStatus());
                return created;
            });
            if (agent.getEditingStatus() == null && row.getEditingStatus() != null) {
                agent.setEditingStatus(row.getEditingStatus());
            }
            Set<Long> versions = seenVersions.computeIfAbsent(row.getAgentId(), key -> new HashSet<>());
            if (row.getAgentVersionId() != null && !versions.add(row.getAgentVersionId())) {
                continue;
            }
            SkillReferencesVO.VersionReference reference = new SkillReferencesVO.VersionReference();
            reference.setSource(source);
            reference.setVersionNo(row.getVersionNo());
            agent.getReferences().add(reference);
        }
        SkillReferencesVO vo = new SkillReferencesVO();
        vo.setSkillId(String.valueOf(id));
        vo.setAgents(new ArrayList<>(grouped.values()));
        vo.setAgentCount(grouped.size());
        return vo;
    }

    /**
     * 按 (类型, 名称) 精确查找未删除记录。安装幂等判断必须用它，不能按类型分页扫描：
     * 类型是高基数时目标记录可能落在分页之外，导致重复安装被判重或重复上传。
     */
    public SkillVO findByTypeAndName(long tenantId, String type, String name) {
        SkillDO s = skillDao.findByTypeAndName(tenantId, type, name);
        if (s == null) {
            return null;
        }
        SkillVO vo = toVO(s);
        if (categoryService != null && s.getTenantId() != null) {
            enrichCategory(List.of(vo), s.getTenantId());
        }
        return vo;
    }

    public List<SkillVO> list(long tenantId, String type, int page, int size) {
        return list(tenantId, type, null, false, false, page, size);
    }

    /**
     * 分类检索：categoryId 与 uncategorized 互斥；includeDescendants 为 true 时展开子分类；
     * 两者都不传时保持原有查询行为。
     */
    public List<SkillVO> list(long tenantId, String type, Long categoryId, boolean includeDescendants,
                              boolean uncategorized, int page, int size) {
        List<Long> categoryIds = resolveCategoryFilter(tenantId, categoryId, includeDescendants, uncategorized);
        return listByCategoryIds(tenantId, type, categoryIds, uncategorized, page, size);
    }

    public PageResult<SkillVO> listPage(long tenantId, String type, int page, int size) {
        return listPage(tenantId, type, null, false, false, page, size);
    }

    public PageResult<SkillVO> listPage(long tenantId, String type, Long categoryId, boolean includeDescendants,
                                        boolean uncategorized, int page, int size) {
        int p = Math.max(page, 1);
        int sz = Math.min(Math.max(size, 1), 100);
        List<Long> categoryIds = resolveCategoryFilter(tenantId, categoryId, includeDescendants, uncategorized);
        List<SkillVO> list = listByCategoryIds(tenantId, type, categoryIds, uncategorized, p, sz);
        long total = skillDao.count(tenantId, type, categoryIds, uncategorized);
        return new PageResult<>(list, total, p, sz);
    }

    /** Web 端分页列表：一次查询回收展示字段，避免逐行额外查库。 */
    public PageResult<SkillWebVO> listPageWeb(long tenantId, String type, Long categoryId, boolean includeDescendants,
                                              boolean uncategorized, int page, int size) {
        int p = Math.max(page, 1);
        int sz = Math.min(Math.max(size, 1), 100);
        List<Long> categoryIds = resolveCategoryFilter(tenantId, categoryId, includeDescendants, uncategorized);
        int offset = (p - 1) * sz;
        List<SkillWebVO> result = new ArrayList<>();
        Map<Long, UserDisplayName> userNameCache = new HashMap<>();
        for (SkillDO s : skillDao.list(tenantId, type, categoryIds, uncategorized, offset, sz)) {
            SkillWebVO vo = new SkillWebVO();
            fillVO(vo, s, userNameCache);
            applyDisplay(vo, s);
            result.add(vo);
        }
        List<SkillVO> enrichTarget = new ArrayList<>(result);
        enrichCategory(enrichTarget, tenantId);
        long total = skillDao.count(tenantId, type, categoryIds, uncategorized);
        return new PageResult<>(result, total, p, sz);
    }

    /**
     * 仅修改展示字段。锁定当前记录并校验归属、类型与双版本；与默认值相同写 NULL，等值不落库。
     * 不修改技术标识、description、包信息、内容版本、modifier_id 与 gmt_modified。
     */
    @Transactional
    public SkillWebVO updateDisplay(long id, UpdateSkillDisplayRequest req, long tenantId, long userId) {
        if (managedWrites != null) managedWrites.verifyForCommit(tenantId);
        if (req == null || req.getVersion() == null || req.getDisplayVersion() == null) {
            throw BizException.keyed(ErrorCode.PARAM_INVALID, "skill.display_fields_required", new Object[]{},
                    "缺少 displayName、displayDescription、version 或 displayVersion 参数");
        }
        String normalizedName = SkillDisplaySupport.requireDisplayName(req.getDisplayName());
        String rawDescription = SkillDisplaySupport.requireDisplayDescription(req.getDisplayDescription());
        SkillDO current = skillDao.findByIdForUpdate(id);
        if (current == null || current.getTenantId() == null || current.getTenantId() != tenantId) {
            throw new BizException(ErrorCode.SKILL_NOT_FOUND);
        }
        if (!"SKILL".equals(current.getType()) || !"OSS_ZIP".equals(current.getSourceType())) {
            throw BizException.keyed(ErrorCode.PARAM_INVALID, "skill.display_unsupported", new Object[]{},
                    "仅上传包形式的 SKILL 能力支持自定义展示信息");
        }
        int expectedDisplayVersion = SkillDisplaySupport.displayVersionOf(current);
        if (current.getVersion() == null || !current.getVersion().equals(req.getVersion())
                || expectedDisplayVersion != req.getDisplayVersion()) {
            throw new BizException(ErrorCode.SKILL_VERSION_CONFLICT);
        }
        String storedName = SkillDisplaySupport.storedDisplayName(normalizedName, current.getName());
        String storedDescription = SkillDisplaySupport.storedDisplayDescription(rawDescription, current.getDescription());
        if (java.util.Objects.equals(storedName, current.getDisplayName())
                && java.util.Objects.equals(storedDescription, current.getDisplayDescription())) {
            return getWeb(id);
        }
        int rows = skillDao.updateDisplay(id, tenantId, storedName, storedDescription,
                req.getVersion(), req.getDisplayVersion());
        if (rows == 0) {
            throw new BizException(ErrorCode.SKILL_VERSION_CONFLICT);
        }
        return getWeb(id);
    }

    private List<SkillVO> listByCategoryIds(long tenantId, String type, List<Long> categoryIds,
                                            boolean uncategorized, int page, int size) {
        int p = Math.max(page, 1);
        int sz = Math.min(Math.max(size, 1), 100);
        int offset = (p - 1) * sz;
        List<SkillVO> result = new ArrayList<>();
        Map<Long, UserDisplayName> userNameCache = new HashMap<>();
        for (SkillDO s : skillDao.list(tenantId, type, categoryIds, uncategorized, offset, sz)) {
            result.add(toVO(s, userNameCache));
        }
        enrichCategory(result, tenantId);
        return result;
    }

    private List<Long> resolveCategoryFilter(long tenantId, Long categoryId, boolean includeDescendants,
                                             boolean uncategorized) {
        if (categoryId != null && uncategorized) {
            throw BizException.keyed(ErrorCode.PARAM_INVALID, "skill.category_filters_conflict", new Object[]{}, "分类筛选与未分类筛选互斥，不能同时使用");
        }
        if (categoryId == null) {
            return null;
        }
        if (categoryId <= 0) {
            throw BizException.keyed(ErrorCode.PARAM_INVALID, "skill.category_id_invalid", new Object[]{}, "分类 ID 不合法");
        }
        return includeDescendants
                ? categoryService.categoryAndDescendantIds(tenantId, categoryId)
                : List.of(categoryId);
    }

    private void enrichCategory(List<? extends SkillVO> vos, long tenantId) {
        if (categoryService == null || vos.isEmpty()) {
            return;
        }
        List<Long> skillIds = new ArrayList<>(vos.size());
        for (SkillVO vo : vos) {
            skillIds.add(vo.getId());
        }
        try {
            Map<Long, Long> categoryIds = categoryService.mapCategoryIdsByAssets(tenantId, skillIds);
            if (categoryIds.isEmpty()) {
                return;
            }
            Map<Long, String> paths = categoryService.mapCategoryPaths(tenantId);
            for (SkillVO vo : vos) {
                Long categoryId = categoryIds.get(vo.getId());
                if (categoryId != null) {
                    vo.setCategoryId(categoryId);
                    vo.setCategoryPath(paths.get(categoryId));
                }
            }
        } catch (DataAccessException ex) {
            // 分类是展示附加信息；仅兼容 MySQL 分类表尚未创建，不吞掉其他数据库错误。
            for (Throwable cause = ex; cause != null; cause = cause.getCause()) {
                if (cause instanceof SQLException sql && sql.getErrorCode() == 1146
                        && "42S02".equals(sql.getSQLState())
                        && MISSING_CATEGORY_TABLE.matcher(String.valueOf(sql.getMessage())).find()) {
                    log.warn("Category tables unavailable; returning skills without category metadata, tenantId={}", tenantId);
                    return;
                }
            }
            throw ex;
        }
    }

    @org.springframework.transaction.annotation.Transactional
    public SkillVO update(long id, UpdateSkillRequest req, long tenantId, long userId) {
        if(managedWrites!=null) managedWrites.verifyForCommit(tenantId);
        SkillDO s = skillDao.findById(id);
        if (s == null) {
            throw new BizException(ErrorCode.SKILL_NOT_FOUND);
        }
        rejectGenericPackagedCapabilityWrite(req.getType() != null ? req.getType() : s.getType());
        String name = req.getName() != null ? req.getName().trim() : s.getName();
        String type = req.getType() != null ? req.getType() : s.getType();
        String installSpec = req.getInstallSpec() != null ? normalizeInstallSpecForStorage(type, req.getInstallSpec(), s.getInstallSpec()) : s.getInstallSpec();
        String description = req.getDescription() != null ? req.getDescription() : s.getDescription();
        int rows = skillDao.update(id, tenantId, name, type, installSpec, description, s.getVersion(), userId);
        if (rows == 0) {
            throw new BizException(ErrorCode.SKILL_VERSION_CONFLICT);
        }
        return get(id);
    }

	@org.springframework.transaction.annotation.Transactional
	public SkillVO createFromPackageReference(CreateSkillRequest req, PackageReference packageReference,
											 long tenantId, long userId) {
        if(managedWrites!=null) managedWrites.verifyForCommit(tenantId);
		requirePackageReference(packageReference);
		if (req.getName() == null || req.getName().isBlank()) {
			throw new BizException(ErrorCode.SKILL_NAME_REQUIRED);
		}
		if (req.getType() == null || req.getType().isBlank()) {
			throw new BizException(ErrorCode.SKILL_TYPE_REQUIRED);
		}
		rejectGenericPackagedCapabilityWrite(req.getType());
		String name = req.getName().trim();
		if (skillDao.findByTypeAndName(tenantId, req.getType(), name) != null) {
			throw new BizException(ErrorCode.SKILL_DUPLICATE_NAME);
		}
		releaseSoftDeletedNameIfPresent(tenantId, req.getType(), name);
		SkillDO skill = new SkillDO();
		skill.setTenantId(tenantId);
		skill.setType(req.getType());
		skill.setName(name);
        skill.setInstallSpec(normalizeInstallSpecForStorage(req.getType(), req.getInstallSpec(), null));
		skill.setDescription(req.getDescription());
		skill.setSourceType("OSS_ZIP");
		skill.setPackageOssRef(packageReference.ossRef());
		skill.setPackageFileName(packageReference.fileName());
		skill.setPackageSize(packageReference.size());
		skill.setPackageMd5(packageReference.md5());
		skill.setCreatorId(userId);
		skill.setVersion(0);
		skillDao.insert(skill);
		return toVO(skill);
	}

	@org.springframework.transaction.annotation.Transactional
	public SkillVO updateFromPackageReference(long id, UpdateSkillRequest req, PackageReference packageReference,
											 long tenantId, long userId) {
        if(managedWrites!=null) managedWrites.verifyForCommit(tenantId);
		requirePackageReference(packageReference);
		SkillDO current = skillDao.findById(id);
		if (current == null || current.getTenantId() == null || current.getTenantId() != tenantId) {
			throw new BizException(ErrorCode.SKILL_NOT_FOUND);
		}
		String type = req.getType() == null ? current.getType() : req.getType();
		rejectGenericPackagedCapabilityWrite(type);
		String installSpec = req.getInstallSpec() == null ? current.getInstallSpec()
                : normalizeInstallSpecForStorage(type, req.getInstallSpec(), current.getInstallSpec());
		String name = req.getName() == null ? current.getName() : req.getName().trim();
		String description = req.getDescription() == null ? current.getDescription() : req.getDescription();
		int rows = skillDao.updatePackage(id, tenantId, type, installSpec, name, description,
				"OSS_ZIP", packageReference.ossRef(), packageReference.fileName(),
				packageReference.size(), packageReference.md5(), current.getVersion(), userId);
		if (rows == 0) {
			throw new BizException(ErrorCode.SKILL_VERSION_CONFLICT);
		}
		return get(id);
	}

	private void requirePackageReference(PackageReference packageReference) {
		if (packageReference == null || packageReference.ossRef() == null || packageReference.ossRef().isBlank()) {
			throw new BizException(ErrorCode.PARAM_INVALID);
		}
	}

	public record PackageReference(String ossRef, String fileName, Long size, String md5) {
	}

    @Transactional
    public void delete(long id, long tenantId, long userId) {
        if(managedWrites!=null) managedWrites.verifyForCommit(tenantId);
        SkillDO s = skillDao.findByIdForUpdate(id);
        if (s == null || s.getTenantId() == null || s.getTenantId() != tenantId) {
            throw new BizException(ErrorCode.SKILL_NOT_FOUND);
        }
        if (agentSkillDao.countBySkillId(id, tenantId) > 0) {
            throw new BizException(ErrorCode.SKILL_DELETE_IN_USE);
        }
        int rows = skillDao.softDelete(id, tenantId, s.getVersion(), userId);
        if (rows == 0) {
            throw new BizException(ErrorCode.SKILL_VERSION_CONFLICT);
        }
        if (categoryService != null) {
            categoryService.removeSkillCategory(id, tenantId);
        }
    }

    private SkillVO toVO(SkillDO s) {
        return toVO(s, new HashMap<>());
    }

    private SkillVO toVO(SkillDO s, Map<Long, UserDisplayName> userNameCache) {
        SkillVO vo = new SkillVO();
        fillVO(vo, s, userNameCache);
        return vo;
    }

    private SkillWebVO toWebVO(SkillDO s) {
        SkillWebVO vo = new SkillWebVO();
        fillVO(vo, s, new HashMap<>());
        applyDisplay(vo, s);
        return vo;
    }

    private void applyDisplay(SkillWebVO vo, SkillDO s) {
        vo.setDisplayName(s.getDisplayName() != null ? s.getDisplayName() : s.getName());
        vo.setDisplayDescription(s.getDisplayDescription() != null
                ? s.getDisplayDescription() : SkillDisplaySupport.defaultDescription(s.getDescription()));
        vo.setDisplayVersion(SkillDisplaySupport.displayVersionOf(s));
    }

    private void fillVO(SkillVO vo, SkillDO s, Map<Long, UserDisplayName> userNameCache) {
        vo.setId(s.getId());
        vo.setType(s.getType());
        vo.setName(s.getName());
        vo.setInstallSpec(displayInstallSpec(s.getInstallSpec()));
        vo.setDescription(s.getDescription());
        vo.setSourceType(s.getSourceType() == null ? "INSTALL_SPEC" : s.getSourceType());
        vo.setPackageOssRef(s.getPackageOssRef());
        vo.setPackageFileName(s.getPackageFileName());
        vo.setPackageSize(s.getPackageSize());
        vo.setPackageMd5(s.getPackageMd5());
        vo.setVersion(s.getVersion());
        vo.setGmtCreate(s.getGmtCreate());
        vo.setGmtModified(s.getGmtModified());
        Long modifierId = s.getModifierId() != null ? s.getModifierId() : s.getCreatorId();
        vo.setModifierId(modifierId);
        UserDisplayName modifier = displayUserName(modifierId, userNameCache);
        vo.setModifierName(modifier == null ? null : modifier.name());
        if (modifier != null && modifier.fallback()) vo.setModifierNameKind("USER_ID_FALLBACK");
    }

    private record UserDisplayName(String name, boolean fallback) {}

    private UserDisplayName displayUserName(Long userId, Map<Long, UserDisplayName> userNameCache) {
        if (userId == null) {
            return null;
        }
        if (userNameCache.containsKey(userId)) {
            return userNameCache.get(userId);
        }
        UserDO user = userDao.findByIdIncludingDeleted(userId);
        String resolved = user == null ? null : UserAccountStates.displayName(user);
        String displayName;
        boolean fallback = false;
        if (resolved == null || resolved.isBlank()) {
            displayName = "用户 #" + userId;
            fallback = true;
        } else {
            displayName = resolved;
        }
        UserDisplayName result = new UserDisplayName(displayName, fallback);
        userNameCache.put(userId, result);
        return result;
    }

    private String normalizeInstallSpecForStorage(String type, String installSpec, String previousInstallSpec) {
        if (installSpec == null) {
            return null;
        }
        String trimmed = installSpec.trim();
        if (trimmed.isEmpty()) {
            return JSON.toJSONString("");
        }
        try {
            Object parsed = JSON.parse(trimmed);
            if ("MCP".equalsIgnoreCase(type)) {
                if (!(parsed instanceof JSONObject)) {
                    throw BizException.keyed(ErrorCode.PARAM_INVALID, "skill.mcp_object_required", new Object[]{}, "MCP 配置必须是 JSON 对象");
                }
                return normalizeMcpConfig((JSONObject) parsed, parseMcpConfig(previousInstallSpec)).toJSONString();
            }
            return trimmed;
        } catch (BizException e) {
            throw e;
        } catch (RuntimeException ignored) {
            return JSON.toJSONString(installSpec);
        }
    }

    private JSONObject normalizeMcpConfig(JSONObject source, JSONObject previous) {
        JSONObject config = new JSONObject(true);
        config.putAll(source);
        String transport = config.getString("transport");
        if (transport == null || transport.isBlank()) {
            transport = "http";
        }
        transport = transport.trim().toLowerCase();
        if (!Set.of("http", "sse", "stdio").contains(transport)) {
            throw BizException.keyed(ErrorCode.PARAM_INVALID, "skill.mcp_transport_invalid", new Object[]{}, "MCP 连接方式仅支持 HTTP、SSE 或 stdio");
        }
        config.put("transport", transport);
        if ("stdio".equals(transport)) {
            if (config.getString("command") == null || config.getString("command").isBlank()) {
                throw BizException.keyed(ErrorCode.PARAM_INVALID, "skill.mcp_command_required", new Object[]{}, "MCP 本地命令不能为空");
            }
            if (config.get("headers") != null || config.get("timeoutSeconds") != null) {
                throw BizException.keyed(ErrorCode.PARAM_INVALID, "skill.mcp_stdio_options_unsupported", new Object[]{}, "stdio MCP 不支持请求头或超时配置");
            }
            config.put("env", normalizeEnv(config.get("env"), previous == null ? null : previous.get("env")));
            return config;
        }
        String url = config.getString("url");
        if (url == null || !url.matches("^https?://[^\\s]+$")) {
            throw BizException.keyed(ErrorCode.PARAM_INVALID, "skill.mcp_url_invalid", new Object[]{}, "MCP 地址必须是 HTTP/HTTPS URL");
        }
        config.put("url", url.trim());
        config.put("headers", normalizeHeaders(config.get("headers"), previous == null ? null : previous.get("headers")));
        Integer timeout = config.getInteger("timeoutSeconds");
        if (timeout == null) {
            timeout = 60;
        }
        if (timeout < 1 || timeout > 600) {
            throw BizException.keyed(ErrorCode.PARAM_INVALID, "skill.mcp_timeout_invalid", new Object[]{}, "MCP 超时时间必须在 1 到 600 秒之间");
        }
        config.put("timeoutSeconds", timeout);
        return config;
    }

    private JSONObject normalizeHeaders(Object source, Object previous) {
        return normalizeValues(source, previous, "MCP Headers", HTTP_HEADER_NAME, true);
    }

    private static final Pattern ENV_NAME = Pattern.compile("^[A-Za-z_][A-Za-z0-9_]*$");

    private JSONObject normalizeEnv(Object source, Object previous) {
        return normalizeValues(source, previous, "MCP Env", ENV_NAME, false);
    }

    private JSONObject normalizeValues(Object source, Object previous, String label, Pattern namePattern, boolean header) {
        JSONObject headers = new JSONObject(true);
        if (source == null) {
            return headers;
        }
        if (!(source instanceof Map)) {
            throw BizException.keyed(ErrorCode.PARAM_INVALID, "skill.values_object_required", new Object[]{label}, label + " 必须是键值对象");
        }
        Map<?, ?> raw = (Map<?, ?>) source;
        if (raw.size() > 32) {
            throw BizException.keyed(ErrorCode.PARAM_INVALID, "skill.values_limit", new Object[]{label, 32}, label + " 最多支持 32 项");
        }
        Set<String> names = new java.util.HashSet<>();
        for (Map.Entry<?, ?> entry : raw.entrySet()) {
            String name = entry.getKey() == null ? "" : String.valueOf(entry.getKey()).trim();
            Object rawValue = entry.getValue();
            String normalizedName = name.toLowerCase();
            if (!namePattern.matcher(name).matches() || (header && RESERVED_HEADER_NAMES.contains(normalizedName))) {
                throw BizException.keyed(ErrorCode.PARAM_INVALID, "skill.values_name_invalid", new Object[]{label, name}, label + " 名称不合法: " + name);
            }
            if (!names.add(normalizedName)) {
                throw BizException.keyed(ErrorCode.PARAM_INVALID, "skill.values_name_duplicate", new Object[]{label, name}, label + " 名称不能重复: " + name);
            }
            Object value = normalizeSecretValue(rawValue, previousValue(previous, name));
            if (value instanceof JSONObject) { headers.put(name, value); continue; }
            String literal = String.valueOf(value);
            if (literal.indexOf('\r') >= 0 || literal.indexOf('\n') >= 0 || literal.length() > 4096) {
                throw BizException.keyed(ErrorCode.PARAM_INVALID, "skill.values_value_invalid", new Object[]{label, name}, label + " 值不合法: " + name);
            }
            headers.put(name, literal);
        }
        return headers;
    }

    private Object normalizeSecretValue(Object raw, Object previous) {
        if (!(raw instanceof Map)) return raw == null ? "" : String.valueOf(raw);
        Map<?, ?> value = (Map<?, ?>) raw;
        boolean secret = Boolean.TRUE.equals(value.get("secret"))
                || "true".equalsIgnoreCase(String.valueOf(value.get("secret")))
                || "secretRef".equals(String.valueOf(value.get("kind")));
        if (!secret) return raw == null ? "" : String.valueOf(raw);
        String plain = value.get("value") == null ? "" : String.valueOf(value.get("value"));
        if (plain.isBlank()) {
            if (previous instanceof Map && "secretRef".equals(String.valueOf(((Map<?, ?>) previous).get("kind")))) {
                return previous;
            }
            throw BizException.keyed(ErrorCode.PARAM_INVALID, "skill.secret_initial_value_required", new Object[]{}, "私密配置首次保存时必须填写值");
        }
        if (secretCrypto == null) throw new IllegalStateException("密文存储未配置，无法保存私密 MCP 配置");
        String ref = secretCrypto.encrypt(plain);
        if (ref == null || ref.isBlank()) throw new IllegalStateException("密文存储未返回私密配置引用");
        JSONObject stored = new JSONObject(true);
        stored.put("kind", "secretRef");
        stored.put("ref", ref);
        return stored;
    }

    private static Object previousValue(Object previous, String name) {
        if (!(previous instanceof Map)) return null;
        for (Map.Entry<?, ?> entry : ((Map<?, ?>) previous).entrySet()) {
            if (name.equalsIgnoreCase(String.valueOf(entry.getKey()))) return entry.getValue();
        }
        return null;
    }

    private static JSONObject parseMcpConfig(String installSpec) {
        if (installSpec == null || installSpec.isBlank()) return null;
        try { return JSON.parseObject(installSpec); } catch (RuntimeException ignored) { return null; }
    }

    private String displayInstallSpec(String installSpec) {
        if (installSpec == null) {
            return null;
        }
        try {
            Object parsed = JSON.parse(installSpec);
            if (parsed instanceof String) {
                return (String) parsed;
            }
            if (parsed instanceof JSONObject) return maskMcpSecrets((JSONObject) parsed).toJSONString();
        } catch (RuntimeException ignored) {
            return installSpec;
        }
        return installSpec;
    }

    private static JSONObject maskMcpSecrets(JSONObject source) {
        JSONObject copy = new JSONObject(true); copy.putAll(source);
        for (String key : List.of("headers", "env")) {
            Object raw = copy.get(key);
            if (!(raw instanceof Map)) continue;
            JSONObject values = new JSONObject(true);
            for (Map.Entry<?, ?> entry : ((Map<?, ?>) raw).entrySet()) {
                Object value = entry.getValue();
                if (value instanceof Map && "secretRef".equals(String.valueOf(((Map<?, ?>) value).get("kind")))) {
                    JSONObject masked = new JSONObject(true); masked.put("kind", "secretRef"); masked.put("secret", true);
                    values.put(String.valueOf(entry.getKey()), masked);
                } else values.put(String.valueOf(entry.getKey()), value);
            }
            copy.put(key, values);
        }
        return copy;
    }

    private static void rejectGenericPackagedCapabilityWrite(String type) {
        String normalized = type == null ? "" : type.trim();
        if ("PLUGIN".equalsIgnoreCase(normalized) || "HOOK".equalsIgnoreCase(normalized)) {
            throw BizException.keyed(ErrorCode.PARAM_INVALID, "skill.package_install_required", new Object[]{}, "插件和 Runtime Hook 必须通过安装包入口配置");
        }
    }
}
