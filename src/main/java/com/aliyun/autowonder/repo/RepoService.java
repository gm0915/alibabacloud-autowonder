package com.aliyun.autowonder.repo;

import com.aliyun.autowonder.agent.AgentRepoPermDao;
import com.aliyun.autowonder.agent.AgentRepoRefDO;
import com.aliyun.autowonder.common.error.BizException;
import com.aliyun.autowonder.common.error.ErrorCode;
import com.aliyun.autowonder.common.i18n.SystemMessages;
import com.aliyun.autowonder.common.result.PageResult;
import com.aliyun.autowonder.repo.dto.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.List;

@Service
public class RepoService {
    @org.springframework.beans.factory.annotation.Autowired
    private com.aliyun.autowonder.dispatch.ManagedWriteGuard managedWrites;
    @org.springframework.beans.factory.annotation.Autowired
    private com.aliyun.autowonder.security.crypto.SecretCrypto secretCrypto;


    private final RepoDao repoDao;
    private final RepoConclusionDao conclusionDao;
    private final RepoRelationDao relationDao;
    private final AgentRepoPermDao agentRepoPermDao;
    private final RepoConnectionTester connectionTester;

    public RepoService(RepoDao repoDao, RepoConclusionDao conclusionDao,
                       RepoRelationDao relationDao, AgentRepoPermDao agentRepoPermDao,
                       RepoConnectionTester connectionTester) {
        this.repoDao = repoDao;
        this.conclusionDao = conclusionDao;
        this.relationDao = relationDao;
        this.agentRepoPermDao = agentRepoPermDao;
        this.connectionTester = connectionTester;
    }

    @org.springframework.transaction.annotation.Transactional
    public RepoVO create(CreateRepoRequest req, long tenantId, long userId) {
        if(managedWrites!=null) managedWrites.verifyForCommit(tenantId);
        if (req.getName() == null || req.getName().isBlank()) {
            throw new BizException(ErrorCode.REPO_NAME_REQUIRED);
        }
        if (req.getUrl() == null || req.getUrl().isBlank()) {
            throw new BizException(ErrorCode.REPO_URL_REQUIRED);
        }
        String name = req.getName().trim();
        rejectInvalidName(name);
        RepoDO repo = new RepoDO();
        repo.setTenantId(tenantId);
        repo.setName(name);
        repo.setUrl(req.getUrl().trim());
        repo.setDefaultBranch(req.getDefaultBranch());
        repo.setDesignBaseBranch(designBase(req.getDesignBaseBranch()));
        repo.setDescription(req.getDescription());
        repo.setScanStatus("UNSCANNED");
        repo.setCreatorId(userId);
        repo.setVersion(0);
        if (req.getAccessToken() != null) {
            validateAccessToken(repo.getUrl(), req.getAccessToken());
            repo.setAccessTokenRef(encryptAccessToken(req.getAccessToken()));
            repo.setAccessTokenUpdatedAt(new java.util.Date());
        }
        repoDao.insert(repo);
        return toVO(repo);
    }

    public RepoVO get(long id) {
        RepoDO repo = repoDao.findById(id);
        if (repo == null) {
            throw new BizException(ErrorCode.REPO_NOT_FOUND);
        }
        return toVO(repo);
    }

    public RepoVO get(long id, long tenantId) {
        RepoDO repo = repoDao.findById(id);
        if (repo == null || repo.getTenantId() == null || repo.getTenantId() != tenantId) {
            throw new BizException(ErrorCode.REPO_NOT_FOUND);
        }
        return toVO(repo);
    }

    public List<RepoVO> list(long tenantId, int page, int size) {
        int p = Math.max(page, 1);
        int sz = Math.min(Math.max(size, 1), 100);
        int offset = (p - 1) * sz;
        List<RepoVO> result = new ArrayList<>();
        for (RepoDO repo : repoDao.list(tenantId, offset, sz)) {
            result.add(toVO(repo));
        }
        return result;
    }

    public PageResult<RepoVO> page(long tenantId, int page, int size) {
        int p = Math.max(page, 1);
        int sz = Math.min(Math.max(size, 1), 100);
        return new PageResult<>(list(tenantId, p, sz), repoDao.countByTenant(tenantId), p, sz);
    }

    @Transactional
    public RepoVO update(long id, UpdateRepoRequest req, long tenantId, long userId) {
        if(managedWrites!=null) managedWrites.verifyForCommit(tenantId);
        RepoDO repo = repoDao.findById(id);
        if (repo == null || repo.getTenantId() == null || repo.getTenantId() != tenantId) {
            throw new BizException(ErrorCode.REPO_NOT_FOUND);
        }
        String name = requiredField(req.isNamePresent(), req.getName(), repo.getName(),
                ErrorCode.REPO_NAME_REQUIRED);
        rejectInvalidName(name);
        String url = requiredField(req.isUrlPresent(), req.getUrl(), repo.getUrl(),
                ErrorCode.REPO_URL_REQUIRED);
        String defaultBranch = optionalField(req.isDefaultBranchPresent(),
                req.getDefaultBranch(), repo.getDefaultBranch());
        String description = optionalField(req.isDescriptionPresent(),
                req.getDescription(), repo.getDescription());
        String tokenRef = repo.getAccessTokenRef();
        java.util.Date tokenUpdatedAt = repo.getAccessTokenUpdatedAt();
        if (req.isAccessTokenPresent()) {
            if (req.getAccessToken() == null) {
                tokenRef = null;
                tokenUpdatedAt = null;
            } else {
                validateAccessToken(url, req.getAccessToken());
                tokenRef = encryptAccessToken(req.getAccessToken());
                tokenUpdatedAt = new java.util.Date();
            }
        } else if (tokenRef != null) {
            requireHttps(url);
            if (!sameRepositoryHost(repo.getUrl(), url)) {
                throw tokenError("host_changed");
            }
        }
        int rows = repoDao.update(id, tenantId, name, url, defaultBranch,
                description, repo.getVersion(), userId);
        if (rows == 0) {
            throw new BizException(ErrorCode.REPO_VERSION_CONFLICT);
        }
        if (req.isAccessTokenPresent() && repoDao.updateAccessToken(id, tenantId, tokenRef, tokenUpdatedAt, repo.getVersion() + 1) == 0) {
            throw new BizException(ErrorCode.REPO_VERSION_CONFLICT);
        }
        if (req.isDesignBaseBranchPresent()) {
            repoDao.updateDesignBaseBranch(id, tenantId, designBase(req.getDesignBaseBranch()));
        }
        return get(id, tenantId);
    }

    private void validateAccessToken(String url, String token) {
        if (token.isBlank() || token.length() > 4096 || !token.equals(token.strip()) || token.chars().anyMatch(Character::isISOControl)) {
            throw tokenError("invalid");
        }
        requireHttps(url);
    }

    private void requireHttps(String url) {
        try {
            var parsed = java.net.URI.create(url);
            if ("https".equalsIgnoreCase(parsed.getScheme()) && parsed.getHost() != null
                    && parsed.getRawQuery() == null && parsed.getRawFragment() == null
                    && isAllowedTokenUrlUserInfo(parsed)) {
                return;
            }
        } catch (IllegalArgumentException ignored) { }
        throw tokenError("https_required");
    }

    private boolean isAllowedTokenUrlUserInfo(java.net.URI parsed) {
        String rawUserInfo = parsed.getRawUserInfo();
        if (rawUserInfo == null) {
            return true;
        }
        if ("github.com".equalsIgnoreCase(parsed.getHost())) {
            return false;
        }
        String userInfo = parsed.getUserInfo();
        return !rawUserInfo.isEmpty() && rawUserInfo.indexOf(':') < 0
                && userInfo != null && !userInfo.isEmpty() && userInfo.indexOf(':') < 0
                && userInfo.equals(userInfo.strip())
                && userInfo.chars().noneMatch(c -> Character.isWhitespace(c) || Character.isISOControl(c));
    }

    private boolean sameRepositoryHost(String previousUrl, String nextUrl) {
        try {
            String previousHost = java.net.URI.create(previousUrl).getHost();
            String nextHost = java.net.URI.create(nextUrl).getHost();
            return previousHost != null && previousHost.equalsIgnoreCase(nextHost);
        } catch (IllegalArgumentException ignored) {
            return false;
        }
    }

    private String encryptAccessToken(String token) {
        try { return secretCrypto.encrypt(token); }
        catch (RuntimeException unsafe) { throw tokenError("store_failed"); }
    }

    private BizException tokenError(String key) {
        return BizException.keyed(ErrorCode.PARAM_INVALID, "repo.access_token." + key, null,
                "Repository access token configuration rejected");
    }

    private String designBase(String raw) {
        if (raw == null || raw.isBlank()) return null;
        String branch = raw.trim();
        if (!branch.matches("[A-Za-z0-9][A-Za-z0-9._/-]{0,127}") || branch.equals("HEAD")
                || branch.startsWith("refs/") || branch.startsWith("autowonder-design/")
                || branch.contains("..") || branch.contains("//")
                || java.util.Arrays.stream(branch.split("/", -1))
                    .anyMatch(part -> part.isEmpty() || part.startsWith(".") || part.endsWith(".") || part.endsWith(".lock"))) {
            throw BizException.keyed(ErrorCode.PARAM_INVALID, "repo.design_base.invalid", null, "Invalid design base branch");
        }
        return branch;
    }

    private String requiredField(boolean present, String value, String current, ErrorCode missing) {
        if (!present) {
            return current;
        }
        if (value == null || value.isBlank()) {
            throw new BizException(missing);
        }
        return value.trim();
    }

    private void rejectInvalidName(String name) {
        String problem = RepoNameValidator.validate(name);
        if (problem != null) {
            throw BizException.keyed(ErrorCode.REPO_NAME_INVALID,
                    "repo.name." + RepoNameValidator.inspect(name).name().toLowerCase(java.util.Locale.ROOT),
                    new Object[]{name == null ? null : name.trim()}, problem);
        }
    }

    private String optionalField(boolean present, String value, String current) {
        return present ? value : current;
    }

    @Transactional
    public void delete(long id, long tenantId, long userId) {
        if(managedWrites!=null) managedWrites.verifyForCommit(tenantId);
        RepoDO repo = repoDao.findById(id);
        if (repo == null) {
            throw new BizException(ErrorCode.REPO_NOT_FOUND);
        }
        List<AgentRepoRefDO> activeRefs = agentRepoPermDao.listActiveRefsByRepoId(id, tenantId);
        if (!activeRefs.isEmpty()) {
            throw BizException.keyed(ErrorCode.REPO_DELETE_IN_USE, "repo.delete_in_use",
                    new Object[]{displayActiveRefs(activeRefs)}, describeActiveRefs(activeRefs));
        }
        int rows = repoDao.softDelete(id, tenantId, repo.getVersion(), userId);
        if (rows == 0) {
            throw new BizException(ErrorCode.REPO_VERSION_CONFLICT);
        }
        conclusionDao.deleteByRepoId(id, tenantId);
        relationDao.deleteByRepoId(id, tenantId);
    }

    // ponytail: These display arguments use the synchronous request locale; a future deferred consumer needs its own structured response projection.
    private String displayActiveRefs(List<AgentRepoRefDO> refs) {
        List<String> rows = new ArrayList<>();
        for (AgentRepoRefDO ref : refs) {
            String name = ref.getAgentName() == null || ref.getAgentName().isBlank()
                    ? SystemMessages.render("repo.ref.agent_fallback", null, "数字员工") : ref.getAgentName();
            String type = AgentRepoRefDO.TYPE_ONLINE.equals(ref.getRefType()) ? "online" : "editing";
            String key = "repo.ref." + type + (ref.getVersionNo() == null ? "" : "_version");
            rows.add(SystemMessages.render(key,
                    new Object[]{name, String.valueOf(ref.getAgentId()), String.valueOf(ref.getVersionNo())}, name));
        }
        return String.join(SystemMessages.render("repo.ref.separator", null, "；"), rows);
    }

    private String describeActiveRefs(List<AgentRepoRefDO> refs) {
        StringBuilder detail = new StringBuilder();
        for (AgentRepoRefDO ref : refs) {
            if (detail.length() > 0) {
                detail.append("；");
            }
            String name = ref.getAgentName() == null || ref.getAgentName().isBlank()
                    ? "数字员工" : ref.getAgentName();
            detail.append(name).append("(#").append(ref.getAgentId()).append(") ")
                    .append(AgentRepoRefDO.TYPE_ONLINE.equals(ref.getRefType()) ? "在线版本" : "编辑草稿");
            if (ref.getVersionNo() != null) {
                detail.append(" v").append(ref.getVersionNo());
            }
        }
        return "仓库仍被数字员工引用,无法删除:" + detail
                + "。请先在对应版本解除该仓库权限,或发布解除后的新版本再删除仓库。";
    }

    public void startScan(long id, long tenantId, long userId) {
        RepoDO repo = repoDao.findById(id);
        if (repo == null) {
            throw new BizException(ErrorCode.REPO_NOT_FOUND);
        }
        repoDao.updateScanStatus(id, tenantId, "SCANNING", repo.getVersion(), userId);
    }

    public RepoConnectionTestResult testConnection(TestRepoConnectionRequest req) {
        return connectionTester.test(req);
    }

    public RepoConclusionVO getConclusion(long repoId) {
        RepoDO repo = repoDao.findById(repoId);
        if (repo == null) {
            throw new BizException(ErrorCode.REPO_NOT_FOUND);
        }
        RepoConclusionDO c = conclusionDao.findByRepoId(repoId);
        if (c == null) {
            return null;
        }
        return toConclusionVO(c);
    }

    public RepoConclusionVO updateConclusion(long repoId, UpdateConclusionRequest req,
                                              long tenantId, long userId) {
        RepoDO repo = repoDao.findById(repoId);
        if (repo == null) {
            throw new BizException(ErrorCode.REPO_NOT_FOUND);
        }
        RepoConclusionDO existing = conclusionDao.findByRepoId(repoId);
        if (existing == null) {
            RepoConclusionDO c = new RepoConclusionDO();
            c.setTenantId(tenantId);
            c.setRepoId(repoId);
            c.setPurpose(req.getPurpose());
            c.setKeyBusiness(req.getKeyBusiness());
            c.setUpstreams(req.getUpstreams());
            c.setDownstreams(req.getDownstreams());
            c.setSummaryMd(req.getSummaryMd());
            c.setCreatorId(userId);
            c.setVersion(0);
            conclusionDao.insert(c);
            return toConclusionVO(c);
        } else {
            int rows = conclusionDao.update(existing.getId(), tenantId,
                    req.getPurpose(), req.getKeyBusiness(),
                    req.getUpstreams(), req.getDownstreams(),
                    req.getSummaryMd(), existing.getVersion(), userId);
            if (rows == 0) {
                throw new BizException(ErrorCode.REPO_VERSION_CONFLICT);
            }
            RepoConclusionDO updated = conclusionDao.findByRepoId(repoId);
            return toConclusionVO(updated);
        }
    }

    public List<RepoRelationVO> listRelationsByRepoId(long tenantId, long repoId) {
        List<RepoRelationVO> result = new ArrayList<>();
        for (RepoRelationDO r : relationDao.listByRepoId(tenantId, repoId)) {
            result.add(toRelationVO(r));
        }
        return result;
    }

    public List<RepoRelationVO> listRelations(long tenantId) {
        List<RepoRelationVO> result = new ArrayList<>();
        for (RepoRelationDO r : relationDao.listByTenantId(tenantId)) {
            result.add(toRelationVO(r));
        }
        return result;
    }

    @Transactional
    public RepoRelationVO createRelation(CreateRelationRequest req, long tenantId, long userId) {
        if(managedWrites!=null) managedWrites.verifyForCommit(tenantId);
        if (req.getFromRepoId().equals(req.getToRepoId())) {
            throw new BizException(ErrorCode.REPO_RELATION_SELF_REF);
        }
        RepoDO fromRepo = repoDao.findById(req.getFromRepoId());
        if (fromRepo == null || fromRepo.getTenantId() == null || fromRepo.getTenantId() != tenantId) {
            throw new BizException(ErrorCode.REPO_NOT_FOUND);
        }
        RepoDO toRepo = repoDao.findById(req.getToRepoId());
        if (toRepo == null || toRepo.getTenantId() == null || toRepo.getTenantId() != tenantId) {
            throw new BizException(ErrorCode.REPO_NOT_FOUND);
        }
        RepoRelationDO existing = relationDao.findByUkIncludeDeleted(tenantId, req.getFromRepoId(),
                req.getToRepoId(), req.getRelationType());
        if (existing != null) {
            if (existing.getIsDeleted() == 0) {
                throw new BizException(ErrorCode.REPO_RELATION_DUPLICATE);
            }
            relationDao.undelete(existing.getId(), tenantId,
                    req.getDescription(), req.getAiSessionId(), userId);
            RepoRelationDO restored = relationDao.findById(existing.getId());
            if (restored == null) {
                throw new BizException(ErrorCode.REPO_RELATION_NOT_FOUND);
            }
            return toRelationVO(restored);
        }
        RepoRelationDO relation = new RepoRelationDO();
        relation.setTenantId(tenantId);
        relation.setFromRepoId(req.getFromRepoId());
        relation.setToRepoId(req.getToRepoId());
        relation.setRelationType(req.getRelationType());
        relation.setDescription(req.getDescription());
        relation.setAiSessionId(req.getAiSessionId());
        relation.setCreatorId(userId);
        relationDao.insert(relation);
        return toRelationVO(relation);
    }

    @org.springframework.transaction.annotation.Transactional
    public void deleteRelation(long relationId, long tenantId) {
        if(managedWrites!=null) managedWrites.verifyForCommit(tenantId);
        RepoRelationDO relation = relationDao.findById(relationId);
        if (relation == null || relation.getTenantId() == null || relation.getTenantId() != tenantId) {
            throw new BizException(ErrorCode.REPO_RELATION_NOT_FOUND);
        }
        relationDao.softDelete(relationId, tenantId);
    }

    private RepoVO toVO(RepoDO repo) {
        RepoVO vo = new RepoVO();
        vo.setId(repo.getId());
        vo.setName(repo.getName());
        vo.setUrl(repo.getUrl());
        vo.setDefaultBranch(repo.getDefaultBranch());
        vo.setDesignBaseBranch(repo.getDesignBaseBranch());
        vo.setDescription(repo.getDescription());
        vo.setScanStatus(repo.getScanStatus());
        vo.setVersion(repo.getVersion());
        vo.setGmtCreate(repo.getGmtCreate());
        vo.setHasAccessToken(repo.getAccessTokenRef() != null);
        vo.setAccessTokenUpdatedAt(repo.getAccessTokenUpdatedAt());
        return vo;
    }

    private RepoConclusionVO toConclusionVO(RepoConclusionDO c) {
        RepoConclusionVO vo = new RepoConclusionVO();
        vo.setId(c.getId());
        vo.setRepoId(c.getRepoId());
        vo.setPurpose(c.getPurpose());
        vo.setKeyBusiness(c.getKeyBusiness());
        vo.setUpstreams(c.getUpstreams());
        vo.setDownstreams(c.getDownstreams());
        vo.setSummaryMd(c.getSummaryMd());
        vo.setAiSessionId(c.getAiSessionId());
        vo.setVersion(c.getVersion());
        vo.setGmtCreate(c.getGmtCreate());
        return vo;
    }

    private RepoRelationVO toRelationVO(RepoRelationDO r) {
        RepoRelationVO vo = new RepoRelationVO();
        vo.setId(r.getId());
        vo.setFromRepoId(r.getFromRepoId());
        vo.setToRepoId(r.getToRepoId());
        vo.setRelationType(r.getRelationType());
        vo.setDescription(r.getDescription());
        vo.setAiSessionId(r.getAiSessionId());
        vo.setGmtCreate(r.getGmtCreate());
        return vo;
    }
}
