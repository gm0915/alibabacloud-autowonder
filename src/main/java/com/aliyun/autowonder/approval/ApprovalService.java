package com.aliyun.autowonder.approval;

import com.aliyun.autowonder.common.error.BizException;
import com.aliyun.autowonder.common.error.ErrorCode;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.context.event.EventListener;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Timestamp;
import java.util.*;

/**
 * Execution approval workflow: published policy versions, Chief classification records,
 * frozen execution specs, approval rounds/votes and business approval grants.
 */
@Service
public class ApprovalService implements ApprovalLifecycleHook {

    public static final long GRANT_TTL_MILLIS = 72L * 60 * 60 * 1000;

    public record ModuleSpec(String moduleKey, String name, String scopeText, String includeExamples,
            String excludeExamples) {}

    public record GroupSpec(String groupKey, String ruleType, int threshold, Long requiredUserId,
            boolean fallbackGroup, boolean protectedGroup, List<Long> memberIds) {}

    public record PublishPolicyRequest(String reason, List<ModuleSpec> modules, List<GroupSpec> groups) {}

    public record PolicyView(int version, String reason, Timestamp publishedAt, List<ModuleSpec> modules,
            List<GroupSpec> groups, ChiefReadinessService.Readiness chief) {}

    public record ClassificationCommand(String status, String resultJson, String evidenceJson, String inputDigest,
            String capabilityVersion, Integer sourcePolicyVersion, Long chiefAgentId, Long chiefAgentVersionId) {
        public ClassificationCommand(String status, String resultJson, String evidenceJson, String inputDigest,
                String capabilityVersion) {
            this(status, resultJson, evidenceJson, inputDigest, capabilityVersion, null, null, null);
        }
    }

    public record ClassificationView(long id, int policyVersion, String status, String resultJson,
            String inputDigest, String capabilityVersion, Long chiefAgentId, long createdAt, Long chiefAgentVersionId) {
        public ClassificationView(long id, int policyVersion, String status, String resultJson,
                String inputDigest, String capabilityVersion, Long chiefAgentId, long createdAt) {
            this(id, policyVersion, status, resultJson, inputDigest, capabilityVersion, chiefAgentId, createdAt, null);
        }
    }

    public record SpecView(long id, int specNo, String contentDigest, String payloadJson, long createdAt) {}

    public record VoteCommand(String groupKey, String decision, String reason) {}

    public record DispatchDecision(boolean allowed, String reason) {
        static DispatchDecision permit() {
            return new DispatchDecision(true, null);
        }

        static DispatchDecision deny(String reason) {
            return new DispatchDecision(false, reason);
        }
    }

    private final ApprovalDao dao;
    private final DiscussionService discussions;
    private final ChiefReadinessService chiefReadiness;
    private final ObjectMapper objectMapper;
    private record ArtifactReadPermit(long tenantId, long workitemId, Set<Long> artifactIds,
                                      Set<Long> commentIds) {}
    // Approval permission must stay isolated between service/application instances.
    // Each approved read restores or removes this instance's scope in finally.
    private final ThreadLocal<ArtifactReadPermit> approvedArtifactReads = new ThreadLocal<>();

    public boolean canReadApprovedDiscussionArtifact(long tenantId, long workitemId, long artifactId) {
        ArtifactReadPermit permit = approvedArtifactReads.get();
        return permit != null && permit.tenantId() == tenantId && permit.workitemId() == workitemId
                && permit.artifactIds().contains(artifactId);
    }

    /** Only dispatch-scoped reads project comments from the original approved snapshot. */
    public Optional<Set<Long>> approvedCommentIdsForRead(long tenantId, long workitemId) {
        ArtifactReadPermit permit = approvedArtifactReads.get();
        return permit != null && permit.tenantId() == tenantId && permit.workitemId() == workitemId
                ? Optional.ofNullable(permit.commentIds()) : Optional.empty();
    }

    public ApprovalService(ApprovalDao dao, DiscussionService discussions, ChiefReadinessService chiefReadiness,
            ObjectMapper objectMapper) {
        this.dao = dao;
        this.discussions = discussions;
        this.chiefReadiness = chiefReadiness;
        this.objectMapper = objectMapper;
    }

    public Optional<PolicyView> currentPolicy(long tenantId) {
        ApprovalDao.PolicyRow policy = dao.findPublished(tenantId);
        if (policy == null) {
            return Optional.empty();
        }
        return Optional.of(policyView(policy));
    }

    public PolicyView policyView(ApprovalDao.PolicyRow policy) {
        List<ApprovalDao.ModuleRow> modules = dao.listModules(policy.id());
        List<ApprovalDao.GroupRow> groups = dao.listGroups(policy.id());
        List<ModuleSpec> moduleSpecs = new ArrayList<>();
        for (ApprovalDao.ModuleRow module : modules) {
            moduleSpecs.add(new ModuleSpec(module.moduleKey(), module.name(), module.scopeText(),
                    module.includeExamples(), module.excludeExamples()));
        }
        List<GroupSpec> groupSpecs = new ArrayList<>();
        for (ApprovalDao.GroupRow group : groups) {
            groupSpecs.add(new GroupSpec(group.groupKey(), group.ruleType(), group.threshold(),
                    group.requiredUserId(), group.fallbackGroup(), group.protectedGroup(), dao.memberIds(group.id())));
        }
        return new PolicyView(policy.versionNo(), policy.reason(), policy.publishedAt(), moduleSpecs, groupSpecs,
                chiefReadiness.inspect(policy.tenantId()));
    }

    @Transactional
    public PolicyView publish(long tenantId, long userId, PublishPolicyRequest request) {
        dao.lockPublished(tenantId);
        chiefReadiness.requireReady(tenantId);
        PolicyValidation validation = validatePolicyDraft(tenantId, request);
        if (!validation.valid()) {
            throw problem("approval.error.policy_invalid", "policy contains invalid modules, groups or inactive members");
        }
        int nextVersion = Optional.ofNullable(dao.maxVersion(tenantId)).orElse(0) + 1;
        long policyId = dao.insertPolicy(tenantId, nextVersion, "PUBLISHED",
                request.reason() == null || request.reason().isBlank() ? "policy-published" : request.reason().trim(),
                userId);
        for (ModuleSpec module : request.modules()) {
            dao.insertModule(policyId, module.moduleKey().trim(), module.name().trim(), module.scopeText(),
                    module.includeExamples(), module.excludeExamples());
        }
        for (GroupSpec group : request.groups()) {
            long groupId = dao.insertGroup(policyId, group.groupKey().trim(), group.ruleType().trim().toUpperCase(Locale.ROOT),
                    group.threshold(), group.requiredUserId(), group.fallbackGroup(), group.protectedGroup());
            List<Long> memberIds = group.memberIds() == null ? List.of() : group.memberIds();
            for (Long memberId : new LinkedHashSet<>(memberIds)) {
                if (memberId != null) {
                    dao.insertGroupMember(groupId, memberId);
                }
            }
        }
        // A published policy change invalidates unshipped approvals and unfinished rounds.
        dao.invalidateAllActiveGrants(tenantId, "POLICY_CHANGED");
        dao.cancelAllPendingRounds(tenantId);
        return policyView(dao.findPolicy(policyId));
    }

    public record PolicyValidation(boolean valid, List<String> errors, List<String> uncoveredModules,
            List<String> orphanGroups, List<Long> invalidMemberIds) {}

    /** Dry-run rule preview: no policy version is written and no approval is produced. */
    public PolicyValidation validatePolicyDraft(long tenantId, PublishPolicyRequest request) {
        List<String> errors = new ArrayList<>();
        List<String> uncovered = new ArrayList<>();
        List<String> orphans = new ArrayList<>();
        List<Long> invalidMembers = new ArrayList<>();
        try {
            validatePolicy(request);
        } catch (BizException invalid) {
            errors.add(invalid.getLocalizedMessage());
        }
        if (request != null && request.modules() != null && request.groups() != null) {
            Set<String> moduleKeys = new LinkedHashSet<>();
            for (ModuleSpec module : request.modules()) {
                if (module.moduleKey() != null) {
                    moduleKeys.add(module.moduleKey().trim());
                }
            }
            Set<String> moduleGroups = new LinkedHashSet<>();
            Set<Long> members = new LinkedHashSet<>();
            for (GroupSpec group : request.groups()) {
                if (group.groupKey() != null && group.groupKey().startsWith(ApprovalRules.MODULE_GROUP_PREFIX)) {
                    moduleGroups.add(group.groupKey().substring(ApprovalRules.MODULE_GROUP_PREFIX.length()));
                }
                if (group.memberIds() != null) {
                    for (Long member : group.memberIds()) {
                        if (member != null) {
                            members.add(member);
                        }
                    }
                }
            }
            for (String moduleKey : moduleKeys) {
                if (!moduleGroups.contains(moduleKey)) {
                    uncovered.add(moduleKey);
                }
            }
            for (String groupModule : moduleGroups) {
                if (!moduleKeys.contains(groupModule)) {
                    orphans.add(groupModule);
                }
            }
            if (!members.isEmpty()) {
                Set<Long> valid = dao.eligibleReviewerIds(tenantId, members);
                for (Long member : members) {
                    if (!valid.contains(member)) {
                        invalidMembers.add(member);
                    }
                }
            }
        }
        boolean valid = errors.isEmpty() && uncovered.isEmpty() && orphans.isEmpty() && invalidMembers.isEmpty();
        return new PolicyValidation(valid, errors, uncovered, orphans, invalidMembers);
    }

    public void validatePolicy(PublishPolicyRequest request) {
        if (request == null || request.modules() == null || request.modules().isEmpty()) {
            throw problem("approval.error.policy_invalid", "at least one module is required");
        }
        if (request.groups() == null || request.groups().isEmpty()) {
            throw problem("approval.error.policy_invalid", "at least one approval group is required");
        }
        Set<String> moduleKeys = new LinkedHashSet<>();
        for (ModuleSpec module : request.modules()) {
            if (module.moduleKey() == null || module.moduleKey().isBlank() || module.name() == null
                    || module.name().isBlank() || module.scopeText() == null || module.scopeText().isBlank()) {
                throw problem("approval.error.policy_invalid", "module key, name and scope are required");
            }
            if (!moduleKeys.add(module.moduleKey().trim())) {
                throw problem("approval.error.policy_invalid", "duplicate module " + module.moduleKey());
            }
        }
        Set<String> groupKeys = new LinkedHashSet<>();
        boolean fallbackPresent = false;
        for (GroupSpec group : request.groups()) {
            if (group.groupKey() == null || group.groupKey().isBlank()) {
                throw problem("approval.error.policy_invalid", "group key is required");
            }
            String groupKey = group.groupKey().trim();
            if (!groupKeys.add(groupKey)) {
                throw problem("approval.error.policy_invalid", "duplicate group " + groupKey);
            }
            ApprovalRules.RuleType ruleType;
            try {
                ruleType = ApprovalRules.parseRuleType(group.ruleType());
            } catch (IllegalArgumentException invalid) {
                throw problem("approval.error.policy_invalid", invalid.getMessage());
            }
            Set<Long> members = new LinkedHashSet<>();
            if (group.memberIds() != null) {
                for (Long member : group.memberIds()) {
                    if (member != null) {
                        members.add(member);
                    }
                }
            }
            if (members.isEmpty()) {
                throw problem("approval.error.policy_invalid", "group " + groupKey + " has no member");
            }
            int required = ApprovalRules.requiredApprovals(ruleType, group.threshold(), members.size());
            if (required <= 0 || (ruleType == ApprovalRules.RuleType.N_OF_M && group.threshold() > members.size())) {
                throw problem("approval.error.policy_invalid", "group " + groupKey + " threshold is unreachable");
            }
            if (ruleType == ApprovalRules.RuleType.N_OF_M && group.threshold() < 1) {
                throw problem("approval.error.policy_invalid", "approval threshold must be positive");
            }
            if (group.requiredUserId() != null && !members.contains(group.requiredUserId())) {
                throw problem("approval.error.policy_invalid", "required participant is not a member of " + groupKey);
            }
            if (group.fallbackGroup()) {
                if (fallbackPresent) {
                    throw problem("approval.error.policy_invalid", "exactly one fallback group is required");
                }
                fallbackPresent = true;
            }
        }
        if (!fallbackPresent) {
            throw problem("approval.error.policy_invalid", "a fallback group is required");
        }
    }

    @Transactional
    public ClassificationView recordClassification(long tenantId, long workitemId, long userId,
            ClassificationCommand command) {
        dao.lockWorkitem(tenantId, workitemId);
        ApprovalDao.PolicyRow policy = requireLockedPolicy(tenantId);
        String status = command.status() == null ? "" : command.status().trim().toUpperCase(Locale.ROOT);
        if (!Set.of("SUCCESS", "UNKNOWN", "FAILED").contains(status)) {
            throw problem("approval.error.classification_blocked", "unsupported classification status " + status);
        }
        ChiefReadinessService.Readiness readiness = null;
        if (!"FAILED".equals(status) || isIncompleteJudgement(command.resultJson())) {
            readiness = chiefReadiness.requireReady(tenantId);
            if (!Objects.equals(command.sourcePolicyVersion(), policy.versionNo())
                    || command.chiefAgentId() == null || command.chiefAgentVersionId() == null
                    || !Objects.equals(command.chiefAgentId(), readiness.agentId())
                    || !Objects.equals(command.chiefAgentVersionId(), readiness.chiefAgentVersionId())
                    || !ChiefClassificationService.CAPABILITY_VERSION.equals(command.capabilityVersion())) {
                throw problem("approval.error.classification_blocked", "Chief or policy changed while classifying");
            }
            boolean unknown = classificationUnknown(command.resultJson());
            if (!"FAILED".equals(status) && !status.equals(unknown ? "UNKNOWN" : "SUCCESS")) {
                throw problem("approval.error.classification_blocked", "classification status does not match unknown scope");
            }
            Set<String> moduleKeys = new HashSet<>();
            for (ApprovalDao.ModuleRow module : dao.listModules(policy.id())) {
                moduleKeys.add(module.moduleKey());
            }
            for (String hit : parseModules(command.resultJson())) {
                if (!moduleKeys.contains(hit)) {
                    throw problem("approval.error.classification_blocked",
                            "classification returned unpublished module " + hit);
                }
            }
        }
        String currentInputDigest = buildExecutionInput(tenantId, workitemId, policy.versionNo()).inputDigest();
        String digest = command.inputDigest();
        if (digest == null || digest.isBlank()) {
            digest = currentInputDigest;
        } else if (!digest.equals(currentInputDigest)) {
            throw problem("approval.error.classification_blocked",
                    "classification input digest does not match the current workitem input");
        }
        // A successful result with no module hit is legitimate: §4.2 routes it to the fallback group.
        long agentId = command.chiefAgentId() == null ? 0L : command.chiefAgentId();
        String capabilityVersion = command.capabilityVersion() == null || command.capabilityVersion().isBlank()
                ? "chief-v1" : command.capabilityVersion().trim();
        // Competing model requests run outside a lock. Only persistence is serialized: the
        // first valid result for this exact input/policy/source is authoritative for every caller.
        ClassificationView existing = findReusableClassification(tenantId, workitemId, policy.versionNo(),
                digest, capabilityVersion);
        if (existing != null) return existing;
        long id = dao.insertClassification(tenantId, workitemId, policy.versionNo(), digest, agentId,
                capabilityVersion, status, command.resultJson(), command.evidenceJson(), userId,
                command.chiefAgentVersionId());
        return new ClassificationView(id, policy.versionNo(), status, command.resultJson(), digest,
                capabilityVersion, agentId, System.currentTimeMillis(), command.chiefAgentVersionId());
    }

    /** §4.4: the same input, rule and capability version must reuse the recorded judgement. */
    public ClassificationView findReusableClassification(long tenantId, long workitemId, int policyVersion,
            String inputDigest, String capabilityVersion) {
        ChiefReadinessService.Readiness ready = chiefReadiness.inspect(tenantId);
        if (ready == null || !ready.ready() || ready.agentId() == null || ready.chiefAgentVersionId() == null) return null;
        ApprovalDao.ClassificationRow row = dao.findReusableClassification(tenantId, workitemId, policyVersion,
                inputDigest, capabilityVersion, ready.agentId(), ready.chiefAgentVersionId());
        boolean incomplete = row != null && "FAILED".equals(row.status()) && isIncompleteJudgement(row.resultJson());
        if (row == null || !(classificationMatchesChief(row, ready)
                || (incomplete && classificationSourceMatchesChief(row, ready)))) {
            return null;
        }
        return new ClassificationView(row.id(), row.policyVersion(), row.status(), row.resultJson(),
                row.inputDigest(), row.capabilityVersion(), row.chiefAgentId(),
                row.createdAt() == null ? 0L : row.createdAt().getTime(), row.chiefAgentVersionId());
    }

    private boolean isIncompleteJudgement(String resultJson) {
        try {
            JsonNode complete = objectMapper.readTree(resultJson).path("inputComplete");
            return complete.isBoolean() && !complete.booleanValue();
        } catch (Exception technicalFailure) {
            return false;
        }
    }

    public ClassificationView latestClassification(long tenantId, long workitemId) {
        ApprovalDao.PolicyRow policy = requirePolicy(tenantId);
        ApprovalDao.ClassificationRow row = dao.findSuccessfulClassification(tenantId, workitemId, policy.versionNo());
        if (row == null) {
            return null;
        }
        return new ClassificationView(row.id(), row.policyVersion(), row.status(), row.resultJson(),
                row.inputDigest(), row.capabilityVersion(), row.chiefAgentId(),
                row.createdAt() == null ? 0L : row.createdAt().getTime(), row.chiefAgentVersionId());
    }

    @Transactional
    public SpecView freezeExecutionSpec(long tenantId, long workitemId, long userId) {
        dao.lockWorkitem(tenantId, workitemId);
        ApprovalDao.PolicyRow policy = requireLockedPolicy(tenantId);
        discussions.requireParticipantIfDiscussionExists(tenantId, userId, workitemId);
        ChiefReadinessService.Readiness ready = chiefReadiness.requireReady(tenantId);
        DiscussionDao.WorkitemState workitem = discussions.workitemStateForUpdate(tenantId, workitemId);
        if (workitem == null) {
            throw new BizException(ErrorCode.WORKITEM_NOT_FOUND);
        }
        ExecutionInput input = buildExecutionInput(tenantId, workitemId, policy.versionNo());
        ApprovalDao.ClassificationRow classification = currentEffectiveClassification(tenantId, workitemId,
                policy.versionNo(), input.inputDigest(), ready);
        ExecutionConfig executionConfig = buildExecutionConfig(tenantId, workitemId);
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("workitemId", workitemId);
        payload.put("title", workitem.title());
        payload.put("contentMd", workitem.contentMd());
        payload.put("statusCode", workitem.statusCode());
        payload.put("sdlcId", workitem.sdlcId());
        payload.put("assigneeRef", workitem.assigneeRef());
        payload.put("assignOperatorId", workitem.assignOperatorId());
        payload.put("clarificationMd", input.clarificationMd());
        payload.put("commentsJson", input.commentsJson());
        payload.put("commentsMd", input.commentsMd());
        payload.put("requirementDocumentsJson", input.requirementDocumentsJson());
        payload.put("attachmentsJson", input.attachmentsJson());
        payload.put("policyVersion", policy.versionNo());
        payload.put("classificationId", classification.id());
        payload.put("classificationStatus", classification.status());
        payload.put("classificationDigest", classification.inputDigest());
        payload.put("chiefAgentId", classification.chiefAgentId());
        payload.put("chiefAgentVersionId", classification.chiefAgentVersionId());
        payload.put("classificationCapabilityVersion", classification.capabilityVersion());
        payload.put("inputDigest", input.inputDigest());
        payload.put("inputAuthorIds", dao.materialAuthorIds(tenantId, workitemId).stream().sorted().toList());
        payload.put("executionConfig", executionConfig.configJson());
        payload.put("executionConfigDigest", executionConfig.digest());
        payload.put("executionAssigneeType", executionConfig.assigneeType());
        payload.put("executionAssigneeRef", executionConfig.assigneeRef());
        // Digest excludes volatile display fields so the same frozen input keeps one immutable spec.
        String digest = digestOf(writeJson(payload));
        payload.put("frozenAt", System.currentTimeMillis());
        String payloadJson = writeJson(payload);
        ApprovalDao.SpecRow latest = dao.findLatestSpec(tenantId, workitemId);
        if (latest != null && latest.contentDigest().equals(digest)) {
            return toSpecView(latest);
        }
        long id = dao.insertSpec(tenantId, workitemId, dao.nextSpecNo(tenantId, workitemId), digest, payloadJson, userId);
        return toSpecView(dao.findSpec(id));
    }

    /** Full deterministic execution input: every content source approved together is digested. */
    public record ExecutionInput(String title, String contentMd, String clarificationMd, String commentsJson,
            String commentsMd, String requirementDocumentsJson, String attachmentsJson, String canonical,
            String inputDigest) {}

    /** Immutable execution configuration approved together with the workitem content. */
    public record ExecutionConfig(String assigneeType, Long assigneeRef, Long agentId, Long agentVersionId,
            Long squadId, String configJson, String digest) {}

    private record HandoffExecution(ApprovalDao.WorkitemAssignment rootAssignment, long grantId,
            String specDigest, long handoffDispatchId, long sourceDispatchId, ExecutionConfig config, boolean recorded) {}

    /** A live workitem cursor may move along an admitted delivery's formal handoff chain. */
    private Optional<HandoffExecution> handoffExecution(long tenantId, long workitemId,
            ApprovalDao.SpecRow spec, Long dispatchId) {
        String rootJson = spec == null ? null : readSpecField(spec.payloadJson(), "executionConfig");
        if (rootJson == null) return Optional.empty();
        try {
            JsonNode root = objectMapper.readTree(rootJson);
            long rootRef = root.path("assigneeRef").asLong();
            long rootSdlc = root.path("sdlcId").asLong();
            String rootType = root.path("assigneeType").asText();
            if (rootRef <= 0 || rootSdlc <= 0 || !Set.of("AGENT", "SQUAD").contains(rootType)) return Optional.empty();
            ApprovalDao.WorkitemAssignment assignment = dao.workitemAssignment(tenantId, workitemId);
            if (assignment == null) return Optional.empty();
            if (rootType.equals(assignment.assigneeType())
                    && Objects.equals(rootRef, assignment.assigneeRef())
                    && Objects.equals(rootSdlc, assignment.sdlcId())) return Optional.empty();
            ApprovalDao.GrantRow grant = dao.findActiveGrant(tenantId, workitemId);
            if (grant == null || grant.specId() != spec.id() || !grant.specDigest().equals(spec.contentDigest())) {
                return Optional.empty();
            }
            ApprovalDao.ExecutionRoute leaf = dispatchId == null ? dao.findLatestExecutionRoute(tenantId, workitemId)
                    : dao.findExecutionRoute(tenantId, workitemId, dispatchId);
            if (leaf == null || !"AGENT".equals(assignment.assigneeType())
                    || !Objects.equals(assignment.assigneeRef(), leaf.agentId())
                    || !Objects.equals(assignment.sdlcId(), leaf.sdlcId())) return Optional.empty();
            var chain = ApprovalDeliveryRoute.resolve(dao, objectMapper, tenantId, workitemId, leaf,
                    grant.id(), spec.contentDigest(), row -> approvedRouteRoot(root, row),
                    (a, b) -> sameWorkflow(a.workflowJson(), false, b.workflowJson(), false));
            if (chain.isEmpty()) return Optional.empty();
            var handoff = chain.get().handoffs().get(0);
            var target = handoff.target();
            ExecutionConfig current = buildExecutionConfig(tenantId, "AGENT", target.agentId(), target.sdlcId(), null, null);
            if (!Objects.equals(current.agentVersionId(), target.agentVersionId())
                    || !sameWorkflow(current.configJson(), true, target.workflowJson(), false)) return Optional.empty();
            JsonNode targetConfig = objectMapper.readTree(current.configJson());
            if (!handoffCapabilitiesWithin(root, targetConfig)) return Optional.empty();
            boolean recorded = false;
            for (String json : dao.handoffApprovalContexts(tenantId, workitemId)) {
                JsonNode saved = objectMapper.readTree(json);
                if (saved.path("handoffDispatchId").asLong() != target.dispatchId()
                        || saved.path("grantId").asLong() != grant.id()) continue;
                if (!spec.contentDigest().equals(saved.path("specDigest").asText())
                        || saved.path("sourceDispatchId").asLong() != handoff.source().dispatchId()
                        || !current.digest().equals(saved.path("executionConfigDigest").asText())
                        || !current.configJson().equals(saved.path("executionConfig").asText())) return Optional.empty();
                recorded = true;
            }
            var rootAssignment = new ApprovalDao.WorkitemAssignment(workitemId, rootType, rootRef, 0L, rootSdlc, null);
            return Optional.of(new HandoffExecution(rootAssignment, grant.id(), spec.contentDigest(),
                    target.dispatchId(), handoff.source().dispatchId(), current, recorded));
        } catch (com.fasterxml.jackson.core.JsonProcessingException | BizException | IllegalArgumentException invalid) {
            return Optional.empty();
        }
    }

    private boolean approvedRouteRoot(JsonNode root, ApprovalDao.ExecutionRoute row) {
        if (!Objects.equals(root.path("sdlcId").asLong(), row.sdlcId())) return false;
        for (JsonNode agent : root.path("agents")) {
            if (Objects.equals(agent.path("agentId").asLong(), row.agentId())
                    && Objects.equals(agent.path("agentVersionId").asLong(), row.agentVersionId())) {
                return sameWorkflow(root.path("workflow").toString(), true, row.workflowJson(), false);
            }
        }
        return false;
    }

    private boolean sameWorkflow(String first, boolean firstApproved, String second, boolean secondApproved) {
        try {
            JsonNode a = objectMapper.readTree(first), b = objectMapper.readTree(second);
            if (firstApproved && a.has("workflow")) a = a.path("workflow");
            if (secondApproved && b.has("workflow")) b = b.path("workflow");
            return semanticDigest(projectWorkflowSteps(a.path("steps"), firstApproved))
                    .equals(semanticDigest(projectWorkflowSteps(b.path("steps"), secondApproved)));
        } catch (Exception invalid) { return false; }
    }

    /** Delegation cannot acquire new repositories, write scopes, skills or private memory. */
    private boolean handoffCapabilitiesWithin(JsonNode root, JsonNode target) {
        List<JsonNode> approvedRepos = new ArrayList<>();
        Set<String> approvedSkills = new HashSet<>();
        Set<String> approvedMemory = new HashSet<>();
        for (JsonNode agent : root.path("agents")) {
            agent.path("repos").forEach(approvedRepos::add);
            agent.path("skills").forEach(skill -> approvedSkills.add(semanticDigest(skill)));
            agent.path("memory").fields().forEachRemaining(entry -> approvedMemory.add(semanticDigest(
                    Map.of(entry.getKey(), entry.getValue()))));
        }
        for (JsonNode agent : target.path("agents")) {
            for (JsonNode repo : agent.path("repos")) {
                boolean allowed = approvedRepos.stream().anyMatch(before -> {
                    if (before.path("repoId").asLong() != repo.path("repoId").asLong()
                            || !before.path("url").equals(repo.path("url"))) return false;
                    String requested = repo.path("permLevel").asText();
                    if ("READ".equalsIgnoreCase(requested)) return Set.of("READ", "WRITE")
                            .contains(before.path("permLevel").asText().toUpperCase(Locale.ROOT));
                    return "WRITE".equalsIgnoreCase(requested) && "WRITE".equalsIgnoreCase(before.path("permLevel").asText())
                            && com.aliyun.autowonder.agent.BranchPatternPolicy.decode(repo.path("allowedBranchPatterns").asText(null))
                                .equals(com.aliyun.autowonder.agent.BranchPatternPolicy.decode(before.path("allowedBranchPatterns").asText(null)));
                });
                if (!allowed) return false;
            }
            for (JsonNode skill : agent.path("skills")) if (!approvedSkills.contains(semanticDigest(skill))) return false;
            var memory = agent.path("memory").fields();
            while (memory.hasNext()) {
                var entry = memory.next();
                if (!approvedMemory.contains(semanticDigest(Map.of(entry.getKey(), entry.getValue())))) return false;
            }
        }
        return true;
    }

    private ExecutionInput approvedCurrentInput(long tenantId, long workitemId, int policyVersion, ApprovalDao.SpecRow spec) {
        var handoff = handoffExecution(tenantId, workitemId, spec, null);
        return buildExecutionInput(tenantId, workitemId, policyVersion,
                handoff.map(HandoffExecution::rootAssignment).orElse(null));
    }

    private ExecutionConfig approvedCurrentConfig(long tenantId, long workitemId, ApprovalDao.SpecRow spec) {
        var handoff = handoffExecution(tenantId, workitemId, spec, null);
        if (handoff.isEmpty()) return buildExecutionConfig(tenantId, workitemId);
        var root = handoff.get().rootAssignment();
        return buildExecutionConfig(tenantId, root.assigneeType(), root.assigneeRef(), root.sdlcId(), null, null);
    }

    private String approvedConfigForTarget(long tenantId, long workitemId, ApprovalDao.SpecRow spec,
            Long dispatchId, Long agentId, Long agentVersionId, Long sdlcId) throws Exception {
        String rootJson = readSpecField(spec.payloadJson(), "executionConfig");
        JsonNode root = objectMapper.readTree(rootJson);
        if (Objects.equals(root.path("sdlcId").asLong(), sdlcId)) {
            for (JsonNode agent : root.path("agents")) {
                if (Objects.equals(agent.path("agentId").asLong(), agentId)
                        && (agentVersionId == null || Objects.equals(agent.path("agentVersionId").asLong(), agentVersionId))) {
                    return rootJson;
                }
            }
        }
        var handoff = handoffExecution(tenantId, workitemId, spec, dispatchId);
        if (handoff.isEmpty() || !Objects.equals(agentId, handoff.get().config().agentId())
                || !Objects.equals(sdlcId, handoff.get().config().configJson() == null ? null
                    : objectMapper.readTree(handoff.get().config().configJson()).path("sdlcId").longValue())) {
            throw executionConfigMissing("execution is outside the approved delivery handoff chain");
        }
        return handoff.get().config().configJson();
    }

    private void freezeHandoffApproval(long tenantId, long workitemId, long dispatchId, ApprovalDao.SpecRow spec) {
        var scope = handoffExecution(tenantId, workitemId, spec, dispatchId);
        if (scope.isEmpty() || scope.get().recorded()) return;
        HandoffExecution handoff = scope.get();
        Map<String, Object> record = new LinkedHashMap<>();
        record.put("grantId", handoff.grantId()); record.put("specDigest", handoff.specDigest());
        record.put("handoffDispatchId", handoff.handoffDispatchId()); record.put("sourceDispatchId", handoff.sourceDispatchId());
        record.put("executionConfig", handoff.config().configJson()); record.put("executionConfigDigest", handoff.config().digest());
        dao.insertHandoffApprovalContext(tenantId, workitemId, writeJson(record));
    }

    /** §9.3: the approved execution configuration must stay identical up to dispatch admission. */
    public ExecutionConfig buildExecutionConfig(long tenantId, long workitemId) {
        ApprovalDao.WorkitemAssignment assignment = dao.workitemAssignment(tenantId, workitemId);
        if (assignment == null) {
            throw new BizException(ErrorCode.WORKITEM_NOT_FOUND);
        }
        if (assignment.sdlcId() == null) {
            throw executionConfigMissing("assign an SDLC before freezing the execution spec");
        }
        return buildExecutionConfig(tenantId, assignment.assigneeType(), assignment.assigneeRef(),
                assignment.sdlcId(), null, null);
    }

    private ExecutionConfig buildExecutionConfig(long tenantId, String assigneeType, Long assigneeRef, Long sdlcId,
            Long dispatchAgentId, Long dispatchAgentVersionId) {
        List<String> fingerprints = new ArrayList<>();
        List<Map<String, Object>> squadAgents = new ArrayList<>();
        Long agentId = null;
        Long agentVersionId = null;
        Long squadId = null;
        if ("AGENT".equals(assigneeType) && assigneeRef != null) {
            AgentRuntime runtime = agentRuntime(tenantId, dispatchAgentId != null ? dispatchAgentId : assigneeRef,
                    dispatchAgentVersionId);
            if (runtime == null) {
                throw executionConfigMissing("execution agent has no effective version");
            }
            agentId = runtime.agentId();
            agentVersionId = runtime.versionId();
            fingerprints.addAll(runtime.executorFingerprints());
            squadAgents.add(runtimeView(runtime));
        } else if ("SQUAD".equals(assigneeType) && assigneeRef != null) {
            squadId = assigneeRef;
            for (Long memberAgentId : dao.squadMemberAgentIds(tenantId, squadId)) {
                AgentRuntime runtime = agentRuntime(tenantId, memberAgentId, null);
                if (runtime == null) {
                    continue;
                }
                squadAgents.add(runtimeView(runtime));
                fingerprints.addAll(runtime.executorFingerprints());
            }
            if (squadAgents.isEmpty()) {
                throw executionConfigMissing("execution squad has no eligible member agent");
            }
        } else {
            throw executionConfigMissing("assign an execution agent or squad before freezing the execution spec");
        }
        ApprovalDao.SdlcRef sdlc = dao.sdlcRef(tenantId, sdlcId);
        if (sdlc == null) {
            throw executionConfigMissing("assigned SDLC does not exist");
        }
        Map<String, Object> config = new LinkedHashMap<>();
        config.put("assigneeType", assigneeType);
        config.put("assigneeRef", assigneeRef);
        config.put("agentId", agentId);
        config.put("agentVersionId", agentVersionId);
        config.put("squadId", squadId);
        config.put("squadAgents", squadAgents);
        config.put("agents", squadAgents);
        config.put("repos", "AGENT".equals(assigneeType) ? squadAgents.get(0).get("repos") : List.of());
        config.put("executorFingerprints", fingerprints.stream().distinct().sorted().toList());
        config.put("sdlcId", sdlc.sdlcId());
        config.put("sdlcVersion", sdlc.version());
        config.put("workflow", workflowSemantics(tenantId, sdlcId));
        List<Map<String, Object>> budgets = new ArrayList<>();
        for (ApprovalDao.StepBudget step : dao.sdlcStepBudgets(tenantId, sdlcId)) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("stepId", step.stepId());
            item.put("retryBudget", step.retryBudget());
            budgets.add(item);
        }
        config.put("stepBudgets", budgets);
        String configJson = writeJson(config);
        return new ExecutionConfig(assigneeType, assigneeRef, agentId, agentVersionId, squadId, configJson,
                digestOf(configJson));
    }

    private record AgentRuntime(long agentId, long versionId, List<Map<String, Object>> repos,
            List<String> executorFingerprints, Map<String, Object> profile, List<Map<String, Object>> skills,
            Map<String, String> memory) {}

    private Map<String, Object> runtimeView(AgentRuntime runtime) {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("agentId", runtime.agentId());
        view.put("agentVersionId", runtime.versionId());
        view.put("profile", runtime.profile());
        view.put("repos", runtime.repos());
        view.put("skills", runtime.skills());
        view.put("memory", runtime.memory());
        return view;
    }

    private AgentRuntime agentRuntime(long tenantId, long agentId, Long forcedVersionId) {
        ApprovalDao.AgentRef agent = dao.agentRef(tenantId, agentId);
        Long versionId = forcedVersionId != null ? forcedVersionId : (agent == null ? null : agent.onlineVersionId());
        if (agent == null || versionId == null) {
            return null;
        }
        List<Map<String, Object>> repos = new ArrayList<>();
        for (ApprovalDao.RepoPermission permission : dao.agentRepoPermissions(tenantId, versionId)) {
            Map<String, Object> repo = new LinkedHashMap<>();
            repo.put("repoId", permission.repoId());
            repo.put("permLevel", permission.permLevel());
            repo.put("allowedBranchPatterns", permission.allowedBranchPatterns());
            Map<String, Object> details = dao.repoSemantics(tenantId, permission.repoId());
            if (details != null) {
                repo.putAll(details);
                repo.put("url", sanitizedRepositoryUrl(Objects.toString(details.get("url"), null)));
            }
            repos.add(repo);
        }
        List<String> fingerprints = new ArrayList<>();
        for (ApprovalDao.ExecutorRef executor : dao.agentExecutors(tenantId, agentId)) {
            fingerprints.add(executorFingerprint(executor));
        }
        Map<String, Object> profile = dao.agentSemantics(tenantId, versionId);
        profile = profile == null ? new LinkedHashMap<>() : new LinkedHashMap<>(profile);
        // identity.json can override these instruction fields. Keep an opaque change fingerprint
        // for its remaining configuration, and expose only documented instruction fields to Chief/UI.
        Object identityJson = profile.remove("identity_json");
        Map<String, Object> defaultIdentity = new LinkedHashMap<>();
        defaultIdentity.put("name", profile.get("role_name"));
        defaultIdentity.put("roleCode", profile.get("role_code"));
        defaultIdentity.put("businessBackground", profile.get("business_background"));
        defaultIdentity.put("responsibilities", profile.get("responsibilities"));
        Object effectiveIdentity = defaultIdentity;
        if (identityJson != null) {
            profile.put("identityDigest", digestOf(identityJson.toString()));
            try {
                JsonNode identity = objectMapper.readTree(identityJson.toString());
                if (identity.isObject()) effectiveIdentity = identity;
                for (String key : List.of("name", "roleCode", "businessBackground", "responsibilities")) {
                    if (identity.path(key).isTextual()) profile.put(key, identity.path(key).textValue());
                }
            } catch (Exception invalid) {
                // The packager also falls back to the persisted profile on invalid identity JSON.
            }
        }
        profile.put("effectiveIdentityDigest", semanticDigest(effectiveIdentity));
        return new AgentRuntime(agent.agentId(), versionId, repos, fingerprints, profile,
                dao.agentSkillSemantics(tenantId, versionId), dao.agentMemorySnapshot(tenantId, versionId));
    }

    private String executorFingerprint(ApprovalDao.ExecutorRef executor) {
        Map<String, Object> safeConfig = new LinkedHashMap<>();
        if (executor.launchConfig() != null) {
            try {
                JsonNode config = objectMapper.readTree(executor.launchConfig());
                for (String key : List.of("model", "reasoningEffort", "contextWindow", "memoryMode",
                        "runtimeVersion", "runtimeVersionPinned", "maxConcurrentDispatches")) {
                    JsonNode value = config.path(key);
                    if (value.isValueNode()) safeConfig.put(key, value);
                }
            } catch (Exception invalid) {
                safeConfig.put("invalidConfigDigest", digestOf(executor.launchConfig()));
            }
        }
        return executor.executorId() + "|" + executor.managementMode() + "|" + executor.runtimeInstanceId()
                + "|" + executor.clientKind() + "|" + executor.configVersion() + "|" + digestOf(writeJson(safeConfig));
    }

    private static String sanitizedRepositoryUrl(String raw) {
        if (raw == null || raw.isBlank()) return raw;
        try {
            // Also support SCP-style git@host:group/repo. The user part is not needed for classification.
            if (!raw.contains("://") && raw.contains(":")) raw = "ssh://" + raw.replaceFirst(":", "/");
            java.net.URI url = new java.net.URI(raw);
            if (url.getHost() == null || url.getScheme() == null) return "invalid-repository-url";
            return new java.net.URI(url.getScheme(), null, url.getHost(), url.getPort(), url.getPath(), null, null).toString();
        } catch (java.net.URISyntaxException invalid) {
            return "invalid-repository-url";
        }
    }

    private String semanticDigest(Object value) {
        return digestOf(writeJson(sortedJson(objectMapper.valueToTree(value))));
    }

    private Object sortedJson(JsonNode value) {
        if (value.isObject()) {
            Map<String, Object> result = new TreeMap<>();
            value.fields().forEachRemaining(entry -> result.put(entry.getKey(), sortedJson(entry.getValue())));
            return result;
        }
        if (value.isArray()) {
            List<Object> result = new ArrayList<>();
            value.forEach(item -> result.add(sortedJson(item)));
            return result;
        }
        return value;
    }

    private Map<String, Object> workflowSemantics(long tenantId, long sdlcId) {
        Map<String, Object> row = dao.workflowSemantics(tenantId, sdlcId);
        Map<String, Object> workflow = row == null ? new LinkedHashMap<>() : new LinkedHashMap<>(row);
        workflow.put("id", sdlcId);
        workflow.put("workType", workflow.remove("work_type"));
        workflow.put("entryStepId", workflow.remove("entry_step_id"));
        List<Map<String, Object>> steps = new ArrayList<>();
        for (Map<String, Object> source : dao.workflowStepSemantics(tenantId, sdlcId)) {
            Map<String, Object> step = new LinkedHashMap<>();
            String[] columns = {"id", "name", "kind", "instruction_md", "checklist_json", "gate_policy_json",
                    "required", "timeout_seconds", "retry_budget", "step_order", "code", "handler_type",
                    "handler_role_ref", "status_on_enter_code", "on_success", "on_fail"};
            String[] names = {"stepId", "name", "kind", "instructionMd", "checklistJson", "gatePolicyJson",
                    "required", "timeoutSeconds", "retryBudget", "order", "code", "handlerType", "handlerRoleRef",
                    "statusOnEnterCode", "onSuccess", "onFail"};
            for (int i = 0; i < columns.length; i++) step.put(names[i], source.get(columns[i]));
            steps.add(step);
        }
        workflow.put("steps", steps);
        return workflow;
    }

    /** Classification and discussion can precede assignment, while freezing remains strict. */
    private Map<String, Object> classificationExecutionContext(long tenantId, long workitemId) {
        ApprovalDao.WorkitemAssignment assignment = dao.workitemAssignment(tenantId, workitemId);
        return classificationExecutionContext(tenantId, assignment);
    }

    private Map<String, Object> classificationExecutionContext(long tenantId, ApprovalDao.WorkitemAssignment assignment) {
        Map<String, Object> context = new LinkedHashMap<>();
        context.put("assigneeType", assignment == null ? null : assignment.assigneeType());
        context.put("assigneeRef", assignment == null ? null : assignment.assigneeRef());
        context.put("sdlcId", assignment == null ? null : assignment.sdlcId());
        List<Map<String, Object>> agents = new ArrayList<>();
        List<String> executors = new ArrayList<>();
        if (assignment != null && assignment.assigneeRef() != null) {
            List<Long> agentIds = "AGENT".equals(assignment.assigneeType()) ? List.of(assignment.assigneeRef())
                    : "SQUAD".equals(assignment.assigneeType()) ? dao.squadMemberAgentIds(tenantId, assignment.assigneeRef()) : List.of();
            for (Long agentId : agentIds) {
                AgentRuntime runtime = agentRuntime(tenantId, agentId, null);
                if (runtime != null) {
                    agents.add(runtimeView(runtime));
                    executors.addAll(runtime.executorFingerprints());
                }
            }
        }
        context.put("status", assignment != null && assignment.sdlcId() != null && !agents.isEmpty() ? "CONFIGURED" : "UNCONFIGURED");
        context.put("agents", agents);
        context.put("executorFingerprints", executors.stream().distinct().sorted().toList());
        context.put("workflow", assignment == null || assignment.sdlcId() == null ? null
                : workflowSemantics(tenantId, assignment.sdlcId()));
        context.put("configurationDigest", digestOf(writeJson(context)));
        return context;
    }

    private BizException executionConfigMissing(String diagnostic) {
        return problem("approval.error.execution_config_missing", diagnostic);
    }

    private void verifyDispatchExecutionConfig(long tenantId, long workitemId, long dispatchId,
            ApprovalDao.SpecRow spec) {
        String expectedDigest = readSpecField(spec.payloadJson(), "executionConfigDigest");
        String assigneeType = readSpecField(spec.payloadJson(), "executionAssigneeType");
        String assigneeRefText = readSpecField(spec.payloadJson(), "executionAssigneeRef");
        String sdlcIdText = readSpecField(spec.payloadJson(), "sdlcId");
        if (expectedDigest == null || assigneeType == null || assigneeRefText == null || sdlcIdText == null) {
            throw problem("approval.error.spec_missing", "execution configuration is not frozen");
        }
        ApprovalDao.DispatchExecutionConfig dispatch = dao.dispatchExecutionConfig(tenantId, dispatchId);
        if (dispatch == null) {
            throw problem("approval.error.spec_missing", "dispatch is missing");
        }
        ApprovalDao.StepBudget step = dispatch.sdlcStepId() == null ? null
                : dao.stepBudget(tenantId, dispatch.sdlcStepId());
        String rootConfig = readSpecField(spec.payloadJson(), "executionConfig");
        if (rootConfig != null && step != null) {
            try {
                String selected = approvedConfigForTarget(tenantId, workitemId, spec, dispatchId,
                        dispatch.agentId(), dispatch.agentVersionId(), step.sdlcId());
                if (!rootConfig.equals(selected)) {
                    JsonNode target = objectMapper.readTree(selected);
                    expectedDigest = digestOf(selected);
                    assigneeType = target.path("assigneeType").asText();
                    assigneeRefText = target.path("assigneeRef").asText();
                    sdlcIdText = target.path("sdlcId").asText();
                }
            } catch (Exception changed) {
                throw problem("approval.error.spec_missing", "dispatch is outside the approved delivery handoff chain");
            }
        }
        if (step == null || !String.valueOf(step.sdlcId()).equals(sdlcIdText)) {
            throw problem("approval.error.spec_missing", "dispatch SDLC differs from the approved workflow");
        }
        Long assigneeRef = parseLong(assigneeRefText);
        Long sdlcId = parseLong(sdlcIdText);
        if (assigneeRef == null || sdlcId == null) {
            throw problem("approval.error.spec_missing", "execution configuration is malformed");
        }
        if ("SQUAD".equals(assigneeType)
                && (dispatch.agentId() == null
                || !dao.squadMemberAgentIds(tenantId, assigneeRef).contains(dispatch.agentId()))) {
            throw problem("approval.error.spec_missing", "dispatch agent is no longer in the approved squad");
        }
        ExecutionConfig current = buildExecutionConfig(tenantId, assigneeType, assigneeRef, sdlcId,
                dispatch.agentId(), dispatch.agentVersionId());
        if (!expectedDigest.equals(current.digest())) {
            throw problem("approval.error.spec_missing", "execution configuration changed after approval");
        }
        ApprovalDao.ExecutorRef executor = dispatch.executorId() == null ? null
                : dao.executorRef(tenantId, dispatch.executorId());
        if (executor == null || !containsExecutor(current.configJson(), executorFingerprint(executor))) {
            throw problem("approval.error.spec_missing", "dispatch executor is not part of the approved environment");
        }
    }

    private boolean containsExecutor(String configJson, String fingerprint) {
        try {
            for (JsonNode node : objectMapper.readTree(configJson).path("executorFingerprints")) {
                if (fingerprint.equals(node.asText())) {
                    return true;
                }
            }
        } catch (Exception invalid) {
            return false;
        }
        return false;
    }

    private static Long parseLong(String value) {
        try {
            return value == null || value.isBlank() ? null : Long.valueOf(value.trim());
        } catch (NumberFormatException invalid) {
            return null;
        }
    }

    public ExecutionInput buildExecutionInput(long tenantId, long workitemId, int policyVersion) {
        return buildExecutionInput(tenantId, workitemId, policyVersion, null);
    }

    private ExecutionInput buildExecutionInput(long tenantId, long workitemId, int policyVersion,
            ApprovalDao.WorkitemAssignment approvedAssignment) {
        DiscussionDao.WorkitemState state = discussions.workitemStateForUpdate(tenantId, workitemId);
        if (state == null) {
            throw new BizException(ErrorCode.WORKITEM_NOT_FOUND);
        }
        String clarificationMd = dao.findClarificationMd(tenantId, workitemId);
        if (clarificationMd != null && !clarificationMd.isBlank() && dao.lockPublished(tenantId) != null
                && !dao.hasClarificationAuthor(tenantId, workitemId, digestOf(clarificationMd))) {
            throw problem("approval.error.clarification_author_missing", "clarification requires a verified human save or confirmation");
        }
        List<Map<String, Object>> comments = new ArrayList<>();
        StringBuilder commentsMd = new StringBuilder();
        List<ApprovalDao.CommentRow> liveComments = dao.listWorkitemComments(tenantId, workitemId);
        for (ApprovalDao.CommentRow comment : executionComments(tenantId, workitemId, liveComments)) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", comment.id());
            item.put("authorType", comment.authorType());
            item.put("authorRef", comment.authorRef());
            item.put("contentMd", comment.contentMd());
            comments.add(item);
            commentsMd.append("## Comment ").append(comment.id()).append(" · ")
                    .append(comment.authorType()).append(" ").append(comment.authorRef()).append("\n\n")
                    .append(comment.contentMd() == null ? "" : comment.contentMd().trim()).append("\n\n");
        }
        List<Map<String, Object>> documents = new ArrayList<>();
        for (ApprovalDao.DocumentRow document : dao.listRequirementDocuments(tenantId, workitemId)) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", document.id());
            item.put("name", document.name());
            item.put("ossRef", document.ossRef());
            item.put("size", document.size());
            documents.add(item);
        }
        List<String> attachments = new ArrayList<>();
        for (ApprovalDao.AttachmentRow attachment : dao.listDiscussionAttachments(tenantId, workitemId)) {
            attachments.add(attachment.messageId() + ":" + attachment.attachmentRefs());
        }
        String commentsJson = writeJson(comments);
        String documentsJson = writeJson(documents);
        String attachmentsJson = writeJson(attachments);
        // Typed fields retain their boundaries even when user text contains newlines or JSON.
        Map<String, Object> canonical = new LinkedHashMap<>();
        canonical.put("schemaVersion", 3);
        canonical.put("policyVersion", policyVersion);
        canonical.put("title", nullSafe(state.title()));
        canonical.put("contentMd", nullSafe(state.contentMd()));
        canonical.put("clarificationMd", nullSafe(clarificationMd));
        canonical.put("comments", comments);
        canonical.put("requirementDocuments", documents);
        canonical.put("discussionAttachments", attachments);
        canonical.put("executionContext", approvedAssignment == null ? classificationExecutionContext(tenantId, workitemId)
                : classificationExecutionContext(tenantId, approvedAssignment));
        String canonicalText = writeJson(canonical);
        return new ExecutionInput(state.title(), state.contentMd(), clarificationMd, commentsJson,
                commentsMd.length() == 0 ? null : commentsMd.toString(), documentsJson, attachmentsJson,
                canonicalText, digestOf(canonicalText));
    }

    /**
     * Once a grant has actually admitted an execution, agent/system delivery comments appended
     * afterwards are conversation history, not an implicit amendment to its frozen instructions.
     * Existing comments still participate in validation, so deleting or editing an approved input
     * is denied. Human comments appended after admission stay execution input: new instructions or
     * mentions must obtain fresh approval instead of reusing the old grant.
     */
    private List<ApprovalDao.CommentRow> executionComments(long tenantId, long workitemId,
            List<ApprovalDao.CommentRow> liveComments) {
        ApprovalDao.SpecRow spec = dao.findLatestAdmittedSpec(tenantId, workitemId);
        if (spec == null || spec.tenantId() != tenantId || spec.workitemId() != workitemId) return liveComments;
        Optional<Set<Long>> frozenIds = frozenCommentIds(spec);
        if (frozenIds.isEmpty()) return liveComments;
        long lastApprovedId = frozenIds.get().stream().mapToLong(Long::longValue).max().orElse(0L);
        return liveComments.stream()
                .filter(comment -> comment.id() <= lastApprovedId || !deliveryHistoryComment(comment))
                .toList();
    }

    private static boolean deliveryHistoryComment(ApprovalDao.CommentRow comment) {
        return "AGENT".equals(comment.authorType()) || "SYSTEM".equals(comment.authorType());
    }

    private Optional<Set<Long>> frozenCommentIds(ApprovalDao.SpecRow spec) {
        if (spec == null) return Optional.empty();
        try {
            String json = readSpecField(spec.payloadJson(), "commentsJson");
            if (json == null) return Optional.empty();
            JsonNode comments = objectMapper.readTree(json);
            if (!comments.isArray()) return Optional.empty();
            Set<Long> ids = new HashSet<>();
            for (JsonNode comment : comments) {
                JsonNode id = comment.path("id");
                if (!id.isIntegralNumber() || !id.canConvertToLong() || id.longValue() <= 0
                        || !ids.add(id.longValue())) return Optional.empty();
            }
            return Optional.of(Set.copyOf(ids));
        } catch (Exception invalid) {
            return Optional.empty();
        }
    }

    private static String nullSafe(String value) {
        return value == null ? "" : value;
    }

    private void requireSpecBoundToClassification(ApprovalDao.SpecRow spec,
            ApprovalDao.ClassificationRow classification) {
        String boundId = readSpecField(spec.payloadJson(), "classificationId");
        String boundDigest = readSpecField(spec.payloadJson(), "classificationDigest");
        if (!String.valueOf(classification.id()).equals(boundId)
                || !classification.inputDigest().equals(boundDigest)) {
            throw problem("approval.error.classification_blocked",
                    "execution spec is not bound to the current Chief classification");
        }
    }

    @Transactional
    public Map<String, Object> openRound(long tenantId, long workitemId, long userId) {
        dao.lockWorkitem(tenantId, workitemId);
        ApprovalDao.PolicyRow policy = requireLockedPolicy(tenantId);
        discussions.requireParticipantIfDiscussionExists(tenantId, userId, workitemId);
        ChiefReadinessService.Readiness ready = chiefReadiness.requireReady(tenantId);
        String currentInput = buildExecutionInput(tenantId, workitemId, policy.versionNo()).inputDigest();
        ApprovalDao.ClassificationRow classification = currentEffectiveClassification(tenantId, workitemId,
                policy.versionNo(), currentInput, ready);
        ApprovalDao.SpecRow spec = dao.findLatestSpec(tenantId, workitemId);
        if (spec == null) {
            throw problem("approval.error.spec_missing", "freeze an execution spec before applying");
        }
        requireSpecBoundToClassification(spec, classification);
        requireCurrentSpec(tenantId, workitemId, policy, spec, ready);
        if (dao.hasDeniedSpec(tenantId, workitemId, policy.versionNo(), spec.contentDigest(),
                readSpecField(spec.payloadJson(), "inputDigest"))) {
            throw problem("approval.error.denied_spec_unchanged",
                    "this execution material was rejected or requires changes; materially revise it before requesting another round");
        }
        // Serializes competing applications even when there is no round yet.
        discussions.ensure(tenantId, workitemId, userId);
        discussions.lockOpenForWrite(tenantId, workitemId);
        ApprovalDao.RoundRow latest = dao.findLatestRound(tenantId, workitemId);
        if (latest != null && "PENDING".equals(latest.status())) {
            if (roundIsCurrent(tenantId, workitemId, policy, latest, spec, ready)) {
                return roundView(policy, latest);
            }
            dao.updateRoundStatusIfPending(latest.id(), "CANCELED");
        }
        List<ApprovalDao.GroupRow> groups = dao.listGroups(policy.id());
        Map<String, ApprovalDao.GroupRow> byKey = new LinkedHashMap<>();
        List<String> allKeys = new ArrayList<>();
        List<String> protectedKeys = new ArrayList<>();
        String fallbackKey = null;
        for (ApprovalDao.GroupRow group : groups) {
            byKey.put(group.groupKey(), group);
            allKeys.add(group.groupKey());
            if (group.fallbackGroup()) {
                fallbackKey = group.groupKey();
            }
            if (group.protectedGroup()) {
                protectedKeys.add(group.groupKey());
            }
        }
        boolean unknownScope = classificationUnknown(classification.resultJson());
        List<String> selected = ApprovalRules.resolveGroupKeys(parseModules(classification.resultJson()),
                unknownScope, protectedKeys, allKeys, fallbackKey);
        if (selected.isEmpty()) {
            throw problem("approval.error.classification_blocked", "no approval group resolved");
        }
        long roundId = dao.insertRound(tenantId, workitemId, spec.id(), policy.versionNo(),
                dao.nextRoundNo(tenantId, workitemId), "PENDING", userId, writeJson(selected));
        dao.invalidateGrants(tenantId, workitemId, "NEW_APPROVAL_ROUND");
        for (String groupKey : selected) {
            for (Long memberId : dao.memberIds(byKey.get(groupKey).id())) {
                discussions.addApprover(tenantId, workitemId, memberId);
            }
        }
        discussions.appendSystemEvent(tenantId, workitemId, userId, "approval.round.opened");
        return roundView(policy, dao.findRound(roundId));
    }

    @Transactional
    public Map<String, Object> vote(long tenantId, long roundId, long userId, VoteCommand command) {
        ApprovalDao.RoundRow round = dao.findRound(roundId);
        if (round == null || !Objects.equals(round.tenantId(), tenantId)) {
            throw problem("approval.error.round_not_pending", "round not found");
        }
        dao.lockWorkitem(tenantId, round.workitemId());
        ApprovalDao.PolicyRow policy = requireLockedPolicy(tenantId);
        discussions.requireParticipantIfDiscussionExists(tenantId, userId, round.workitemId());
        if (round == null || !"PENDING".equals(round.status()) || policy.versionNo() != round.policyVersion()) {
            throw problem("approval.error.round_not_pending", "round is already closed");
        }
        String decision = command.decision() == null ? "" : command.decision().trim().toUpperCase(Locale.ROOT);
        if (!Set.of(ApprovalRules.DECISION_APPROVE, ApprovalRules.DECISION_REJECT,
                ApprovalRules.DECISION_CHANGES_REQUESTED).contains(decision)) {
            throw problem("approval.error.vote_invalid", "unsupported decision " + decision);
        }
        // Rejecting or requesting changes is always permitted to tighten a pending decision.
        ChiefReadinessService.Readiness ready = ApprovalRules.DECISION_APPROVE.equals(decision)
                ? chiefReadiness.requireReady(tenantId) : null;
        List<ApprovalDao.GroupRow> groups = selectedGroups(policy, round);
        ApprovalDao.GroupRow target = null;
        for (ApprovalDao.GroupRow group : groups) {
            if (group.groupKey().equals(command.groupKey())) {
                target = group;
            }
        }
        if (target == null) {
            throw problem("approval.error.vote_invalid", "unknown approval group " + command.groupKey());
        }
        if (!dao.memberIds(target.id()).contains(userId)
                || !dao.eligibleReviewerIds(tenantId, List.of(userId)).contains(userId)) {
            throw problem("approval.error.vote_not_member", "voter is not a member of the group");
        }
        ApprovalDao.SpecRow spec = dao.findSpec(round.specId());
        if (spec == null) {
            throw problem("approval.error.spec_missing", "execution spec is missing");
        }
        if (ready != null) {
            requireCurrentSpec(tenantId, round.workitemId(), policy, spec, ready);
            ApprovalDao.SpecRow latestSpec = dao.findLatestSpec(tenantId, round.workitemId());
            if (latestSpec == null || latestSpec.id() != spec.id()) {
                throw problem("approval.error.spec_missing", "round is not bound to the current execution spec");
            }
        }
        DiscussionDao.DiscussionRow discussion = discussions.lockOpenForWrite(tenantId, round.workitemId());
        if (discussion == null) {
            discussions.ensure(tenantId, round.workitemId(), userId);
            discussion = discussions.lockOpenForWrite(tenantId, round.workitemId());
        }
        // Lifecycle transitions hold the discussion before cancelling rounds. Use the same order.
        ApprovalDao.RoundRow lockedRound = dao.lockRound(roundId);
        if (lockedRound == null || !"PENDING".equals(lockedRound.status())) {
            throw problem("approval.error.round_not_pending", "round is already closed");
        }
        long lifecycleVersion = discussion == null ? 0L : discussion.lifecycleVersion();
        try {
            dao.insertVote(roundId, target.groupKey(), userId, decision, command.reason(), lifecycleVersion);
        } catch (DuplicateKeyException duplicate) {
            throw problem("approval.error.vote_invalid", "duplicate vote");
        }
        boolean changesRequested = false;
        for (ApprovalDao.VoteRow row : dao.listVotes(roundId)) {
            changesRequested |= ApprovalRules.DECISION_CHANGES_REQUESTED.equals(row.decision());
        }
        ApprovalRules.RoundOutcome outcome = evaluateEligibleRound(tenantId, round, groups);
        if (outcome.rejected()) {
            String closedStatus = changesRequested ? "CHANGES_REQUESTED" : "REJECTED";
            if (dao.updateRoundStatusIfPending(roundId, closedStatus) == 1) {
                discussions.appendSystemEvent(tenantId, round.workitemId(), userId,
                        changesRequested ? "approval.round.changes_requested" : "approval.round.rejected");
            }
        } else if (outcome.passed() && dao.updateRoundStatusIfPending(roundId, "APPROVED") == 1) {
            try {
                dao.insertGrant(tenantId, round.workitemId(), roundId, spec.id(), policy.versionNo(),
                        spec.contentDigest(), new Timestamp(System.currentTimeMillis() + GRANT_TTL_MILLIS));
            } catch (DuplicateKeyException alreadyGranted) {
                // The round-level unique key makes a concurrent second grant a no-op.
            }
            discussions.appendSystemEvent(tenantId, round.workitemId(), userId, "approval.round.approved");
        }
        return roundView(policy, dao.findRound(roundId));
    }

    @Transactional
    public Map<String, Object> revokeGrant(long tenantId, long grantId, long userId, String reason) {
        ApprovalDao.GrantRow grant = dao.findGrant(grantId);
        if (grant == null || !Objects.equals(grant.tenantId(), tenantId) || !"ACTIVE".equals(grant.status())) {
            throw problem("approval.error.grant_invalid", "grant is not active");
        }
        dao.lockWorkitem(tenantId, grant.workitemId());
        dao.lockPublished(tenantId);
        discussions.requireParticipantIfDiscussionExists(tenantId, userId, grant.workitemId());
        dao.revokeGrant(tenantId, grantId, reason);
        discussions.appendSystemEvent(tenantId, grant.workitemId(), userId, "approval.grant.revoked");
        return overview(tenantId, grant.workitemId(), userId);
    }

    /** Final admission decision: binding a dispatch is the durable audit link. */
    @Transactional
    public DispatchDecision authorizeDispatch(long tenantId, Long workitemId, long dispatchId) {
        return authorizeDispatch(tenantId, workitemId, dispatchId, null, false);
    }

    @Transactional
    public DispatchDecision authorizePackagedDispatch(long tenantId, Long workitemId, long dispatchId,
            String packagedSpecDigest) {
        return authorizeDispatch(tenantId, workitemId, dispatchId, packagedSpecDigest, true);
    }

    private DispatchDecision authorizeDispatch(long tenantId, Long workitemId, long dispatchId,
            String packagedSpecDigest, boolean requirePackageBinding) {
        DispatchDecision decision = authorize(tenantId, workitemId);
        if (!decision.allowed()) {
            return decision;
        }
        ApprovalDao.PolicyRow policy = dao.findPublished(tenantId);
        if (policy == null || workitemId == null) {
            return decision;
        }
        ApprovalDao.GrantRow grant = dao.findActiveGrant(tenantId, workitemId);
        ApprovalDao.SpecRow spec = dao.findLatestSpec(tenantId, workitemId);
        if (grant == null || spec == null) {
            return DispatchDecision.deny("APPROVAL_MISSING");
        }
        if (requirePackageBinding && !spec.contentDigest().equals(packagedSpecDigest)) {
            return DispatchDecision.deny("PACKAGED_SPEC_CHANGED");
        }
        Long boundGrantId = dao.findBoundGrantId(dispatchId);
        if (boundGrantId != null && boundGrantId != grant.id()) {
            return DispatchDecision.deny("DISPATCH_APPROVAL_CHANGED");
        }
        try {
            freezeHandoffApproval(tenantId, workitemId, dispatchId, spec);
            verifyDispatchExecutionConfig(tenantId, workitemId, dispatchId, spec);
        } catch (BizException changed) {
            return DispatchDecision.deny("SPEC_CHANGED");
        }
        dao.bindDispatch(tenantId, dispatchId, grant.id(), spec.contentDigest());
        return decision;
    }

    /** Runtime delivery still observes the live approval. */
    @Transactional
    public DispatchDecision authorizeDelivery(long tenantId, Long workitemId) {
        return authorize(tenantId, workitemId);
    }

    public record ExecutionPreflight(boolean enabled, boolean allowed, String reason, String discussionKey) {}

    /** Shared early entry check; packaging and final admission remain authoritative. */
    @Transactional
    public ExecutionPreflight executionPreflight(long tenantId, long workitemId) {
        DispatchDecision decision = authorize(tenantId, workitemId);
        DiscussionDao.DiscussionRow discussion = discussions.findByWorkitemOrNull(tenantId, workitemId);
        return new ExecutionPreflight(dao.lockPublished(tenantId) != null, decision.allowed(), decision.reason(),
                discussion == null ? null : discussion.discussionKey());
    }

    @Transactional
    public ExecutionPreflight executionPreflight(long tenantId, long workitemId, Long targetAgentId, Long targetSdlcId) {
        ExecutionPreflight result = executionPreflight(tenantId, workitemId);
        if (!result.enabled() || !result.allowed()) return result;
        ApprovalDao.WorkitemAssignment assignment = dao.workitemAssignment(tenantId, workitemId);
        if (assignment == null || !"AGENT".equals(assignment.assigneeType())
                || !Objects.equals(assignment.assigneeRef(), targetAgentId)
                || !Objects.equals(assignment.sdlcId(), targetSdlcId)) {
            return new ExecutionPreflight(true, false, "EXECUTION_CONFIG_CHANGED", result.discussionKey());
        }
        return result;
    }

    /** A new grant approves its frozen target, not every older checkpoint or workflow of that workitem. */
    @Transactional
    public ExecutionPreflight recoveryExecutionPreflight(long tenantId, long workitemId, Long targetAgentId,
            Long targetSdlcId, Long targetAgentVersionId, Map<String, Object> historicalWorkflow) {
        ExecutionPreflight result = executionPreflight(tenantId, workitemId, targetAgentId, targetSdlcId);
        if (!result.enabled() || !result.allowed()) return result;
        ApprovalDao.SpecRow spec = dao.findLatestSpec(tenantId, workitemId);
        try {
            JsonNode config = objectMapper.readTree(approvedConfigForTarget(tenantId, workitemId, spec,
                    null, targetAgentId, targetAgentVersionId, targetSdlcId));
            boolean matchingVersion = targetAgentVersionId == null;
            for (JsonNode agent : config.path("agents")) {
                if (Objects.equals(targetAgentId, agent.path("agentId").longValue())
                        && Objects.equals(targetAgentVersionId, agent.path("agentVersionId").longValue())) {
                    matchingVersion = true;
                }
            }
            JsonNode workflow = config.path("workflow");
            if (!matchingVersion || (historicalWorkflow != null
                    && !semanticDigest(projectWorkflowSteps(workflow.path("steps"), true)).equals(
                    semanticDigest(projectWorkflowSteps(objectMapper.valueToTree(historicalWorkflow).path("steps"), false))))) {
                return new ExecutionPreflight(true, false, "EXECUTION_CONFIG_CHANGED", result.discussionKey());
            }
        } catch (Exception unverifiableHistory) {
            return new ExecutionPreflight(true, false, "EXECUTION_CONFIG_CHANGED", result.discussionKey());
        }
        return result;
    }

    @Transactional
    public void executionConfigurationChanged(long tenantId, long workitemId) {
        dao.lockWorkitem(tenantId, workitemId);
        dao.invalidateGrants(tenantId, workitemId, "EXECUTION_CONFIG_CHANGED");
        dao.cancelPendingRounds(tenantId, workitemId, "CANCELED");
    }

    /** Free-form steering is a new execution input and cannot inherit a frozen spec's approval. */
    @Transactional
    public DispatchDecision authorizeGuidance(long tenantId, Long workitemId) {
        if (workitemId != null && workitemId > 0) {
            dao.lockWorkitem(tenantId, workitemId);
        }
        if (workitemId != null && workitemId > 0 && dao.lockPublished(tenantId) != null) {
            return DispatchDecision.deny("GUIDANCE_REAPPROVAL_REQUIRED");
        }
        return DispatchDecision.permit();
    }

    private DispatchDecision authorize(long tenantId, Long workitemId) {
        if (workitemId == null || workitemId <= 0) {
            return DispatchDecision.permit();
        }
        dao.lockWorkitem(tenantId, workitemId);
        ApprovalDao.PolicyRow policy = dao.lockPublished(tenantId);
        if (policy == null) {
            return DispatchDecision.permit();
        }
        ChiefReadinessService.Readiness ready = chiefReadiness.inspect(tenantId);
        if (ready == null || !ready.ready()) {
            return DispatchDecision.deny("CHIEF_NOT_READY");
        }
        DiscussionDao.WorkitemState workitemState = discussions.workitemStateForUpdate(tenantId, workitemId);
        if (workitemState == null) {
            return DispatchDecision.deny("WORKITEM_NOT_FOUND");
        }
        if ("DONE".equals(workitemState.statusCategory()) || "CANCELED".equals(workitemState.statusCategory())) {
            return DispatchDecision.deny("WORKITEM_TERMINAL");
        }
        DiscussionDao.DiscussionRow discussion = discussions.findByWorkitemOrNull(tenantId, workitemId);
        if (discussion == null || !"OPEN".equals(discussions.refreshLifecycle(discussion).lifecycle())) {
            return DispatchDecision.deny("DISCUSSION_READ_ONLY");
        }
        ApprovalDao.GrantRow grant = dao.findActiveGrant(tenantId, workitemId);
        if (grant == null) {
            return DispatchDecision.deny("APPROVAL_MISSING");
        }
        if (grant.policyVersion() != policy.versionNo()) {
            return DispatchDecision.deny("POLICY_CHANGED");
        }
        ApprovalDao.SpecRow spec = dao.findLatestSpec(tenantId, workitemId);
        if (spec == null || !grant.specDigest().equals(spec.contentDigest())) {
            return DispatchDecision.deny("SPEC_CHANGED");
        }
        String frozenInput = readSpecField(spec.payloadJson(), "inputDigest");
        String currentInput;
        try {
            currentInput = approvedCurrentInput(tenantId, workitemId, grant.policyVersion(), spec).inputDigest();
        } catch (BizException unverifiableInput) {
            return DispatchDecision.deny("INPUT_AUTHOR_MISSING");
        }
        if (frozenInput == null || !frozenInput.equals(currentInput)) {
            return DispatchDecision.deny("SPEC_CHANGED");
        }
        try {
            requireCurrentSpec(tenantId, workitemId, policy, spec, ready);
            ApprovalDao.RoundRow round = dao.lockRound(grant.roundId());
            if (round == null || !"APPROVED".equals(round.status()) || round.specId() != spec.id()
                    || !roundIsCurrent(tenantId, workitemId, policy, round, spec, ready)
                    || !evaluateEligibleRound(tenantId, round, selectedGroups(policy, round)).passed()) {
                return DispatchDecision.deny("APPROVER_ELIGIBILITY_CHANGED");
            }
        } catch (BizException stale) {
            return DispatchDecision.deny("APPROVAL_STALE");
        }
        return DispatchDecision.permit();
    }

    @Transactional
    public void requireDiscussionAccess(long tenantId, long workitemId, long userId) {
        dao.lockWorkitem(tenantId, workitemId);
        discussions.requireParticipantIfDiscussionExists(tenantId, userId, workitemId);
    }

    @Transactional
    public Map<String, Object> overview(long tenantId, long workitemId, long userId) {
        requireDiscussionAccess(tenantId, workitemId, userId);
        return overview(tenantId, workitemId);
    }

    // Internal assembly; request boundaries must use the actor-aware overload above.
    Map<String, Object> overview(long tenantId, long workitemId) {
        Map<String, Object> result = new LinkedHashMap<>();
        ApprovalDao.PolicyRow policy = dao.findPublished(tenantId);
        result.put("policy", policy == null ? null : policyView(policy));
        ApprovalDao.RoundRow round = dao.findLatestRound(tenantId, workitemId);
        result.put("round", round == null ? null : roundView(
                dao.findPolicyByVersion(tenantId, round.policyVersion()), round));
        ApprovalDao.ClassificationRow classification = policy == null ? null
                : dao.findLatestClassification(tenantId, workitemId, policy.versionNo());
        result.put("classification", classification == null ? null : new ClassificationView(classification.id(),
                classification.policyVersion(), classification.status(), classification.resultJson(),
                classification.inputDigest(), classification.capabilityVersion(), classification.chiefAgentId(),
                classification.createdAt() == null ? 0L : classification.createdAt().getTime(),
                classification.chiefAgentVersionId()));
        ApprovalDao.SpecRow spec = dao.findLatestSpec(tenantId, workitemId);
        result.put("spec", spec == null ? null : toSpecView(spec));
        ApprovalDao.GrantRow grant = dao.findActiveGrant(tenantId, workitemId);
        result.put("grant", grant == null ? null : grantView(grant));
        ChiefReadinessService.Readiness ready = chiefReadiness.inspect(tenantId);
        result.put("chief", ready);
        DiscussionDao.WorkitemState state = discussions.workitemState(tenantId, workitemId);
        boolean terminal = state == null || "DONE".equals(state.statusCategory()) || "CANCELED".equals(state.statusCategory());
        boolean currentRound = round != null && policy != null
                && roundIsCurrent(tenantId, workitemId, policy, round, spec, ready);
        boolean validGrant = false;
        if (grant != null && round != null && grant.roundId() == round.id() && currentRound
                && "APPROVED".equals(round.status()) && grant.specDigest().equals(spec.contentDigest())) {
            try {
                validGrant = evaluateEligibleRound(tenantId, round, selectedGroups(policy, round)).passed();
            } catch (BizException invalidRound) {
                validGrant = false;
            }
        }
        boolean deniedUnchanged = false;
        if (policy != null && spec != null && dao.hasDeniedSpec(tenantId, workitemId, policy.versionNo(), spec.contentDigest(),
                readSpecField(spec.payloadJson(), "inputDigest"))) {
            try {
                deniedUnchanged = Objects.equals(readSpecField(spec.payloadJson(), "inputDigest"),
                        buildExecutionInput(tenantId, workitemId, policy.versionNo()).inputDigest());
            } catch (BizException inputNeedsRepair) {
                deniedUnchanged = true;
            }
        }
        result.put("needsChanges", deniedUnchanged);
        result.put("canSubmit", policy != null && ready != null && ready.ready() && !terminal && !deniedUnchanged
                && !validGrant
                && (round == null || !"PENDING".equals(round.status())
                    || !currentRound));
        DiscussionDao.DiscussionRow discussion = discussions.findByWorkitemOrNull(tenantId, workitemId);
        result.put("discussionKey", discussion == null ? null : discussion.discussionKey());
        result.put("executionPreflight", executionPreflight(tenantId, workitemId));
        return result;
    }

    public Map<String, Object> roundView(ApprovalDao.PolicyRow policy, ApprovalDao.RoundRow round) {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("id", round.id());
        view.put("roundNo", round.roundNo());
        view.put("status", round.status());
        view.put("policyVersion", round.policyVersion());
        view.put("specId", round.specId());
        ApprovalDao.SpecRow executionSpec = dao.findSpec(round.specId());
        view.put("executionSpec", executionSpec == null || executionSpec.tenantId() != round.tenantId()
                || executionSpec.workitemId() != round.workitemId() ? null : toSpecView(executionSpec));
        List<ApprovalDao.GroupRow> selected;
        try {
            selected = policy == null ? List.of() : selectedGroups(policy, round);
        } catch (BizException legacyRound) {
            selected = List.of();
        }
        view.put("selectedGroupKeys", selected.stream().map(ApprovalDao.GroupRow::groupKey).toList());
        Map<String, List<String>> votes = new LinkedHashMap<>();
        for (ApprovalDao.VoteRow vote : dao.listVotes(round.id())) {
            votes.computeIfAbsent(vote.groupKey(), key -> new ArrayList<>())
                    .add(vote.voterId() + ":" + vote.decision());
        }
        List<Map<String, Object>> groups = new ArrayList<>();
        if (policy != null) {
            for (ApprovalDao.GroupRow group : selected) {
                Map<String, Object> groupView = new LinkedHashMap<>();
                groupView.put("groupKey", group.groupKey());
                groupView.put("ruleType", group.ruleType());
                groupView.put("threshold", group.threshold());
                groupView.put("requiredUserId", group.requiredUserId());
                groupView.put("memberIds", dao.memberIds(group.id()));
                groupView.put("votes", votes.getOrDefault(group.groupKey(), List.of()));
                groups.add(groupView);
            }
        }
        view.put("groups", groups);
        ApprovalDao.GrantRow grant = dao.findActiveGrant(round.tenantId(), round.workitemId());
        view.put("grant", grant == null || grant.roundId() != round.id() ? null : grantView(grant));
        return view;
    }

    private Map<String, Object> grantView(ApprovalDao.GrantRow grant) {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("id", grant.id());
        view.put("status", grant.status());
        view.put("policyVersion", grant.policyVersion());
        view.put("specDigest", grant.specDigest());
        view.put("expiresAt", grant.expiresAt() == null ? null : grant.expiresAt().getTime());
        return view;
    }

    private SpecView toSpecView(ApprovalDao.SpecRow spec) {
        return new SpecView(spec.id(), spec.specNo(), spec.contentDigest(), spec.payloadJson(),
                spec.createdAt() == null ? 0L : spec.createdAt().getTime());
    }

    public record FrozenSnapshot(String title, String contentMd, String clarificationMd, String commentsJson,
            String commentsMd, String requirementDocumentsJson, String attachmentsJson, String inputDigest,
            String contentDigest) {}

    /** Controlled packaging reads every frozen input instead of the latest workitem content. */
    public Optional<FrozenSnapshot> latestFrozenSnapshot(long tenantId, long workitemId) {
        if (dao.findPublished(tenantId) == null) {
            return Optional.empty();
        }
        ApprovalDao.SpecRow spec = dao.findLatestSpec(tenantId, workitemId);
        if (spec == null) {
            return Optional.empty();
        }
        try {
            JsonNode node = objectMapper.readTree(spec.payloadJson());
            return Optional.of(new FrozenSnapshot(node.path("title").asText(null),
                    node.path("contentMd").asText(null), node.path("clarificationMd").asText(null),
                    node.path("commentsJson").asText(null), node.path("commentsMd").asText(null),
                    node.path("requirementDocumentsJson").asText(null),
                    node.path("attachmentsJson").asText(null), node.path("inputDigest").asText(null),
                    spec.contentDigest()));
        } catch (Exception invalid) {
            return Optional.empty();
        }
    }

    /** Packaging and final admission must agree on the same grant's immutable spec. */
    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.REQUIRES_NEW,
            isolation = org.springframework.transaction.annotation.Isolation.REPEATABLE_READ)
    public <T> T withApprovedPackagingInputs(com.aliyun.autowonder.dispatch.DispatchDO dispatch,
            java.util.function.Supplier<T> assemble) {
        long tenantId = dispatch.getTenantId(), workitemId = dispatch.getWorkitemId();
        dao.lockWorkitem(tenantId, workitemId);
        ApprovalDao.PolicyRow policy = dao.lockPublished(tenantId);
        if (policy != null) {
            // Lock every mutable configuration/input range before the assembler establishes
            // a consistent read snapshot. Keep those locks through all actual package projections.
            buildExecutionInput(tenantId, workitemId, policy.versionNo());
            DispatchDecision decision = authorize(tenantId, workitemId);
            if (!decision.allowed()) throw new ApprovalPackagingDeniedException(decision.reason());
            if (dispatch.getId() != null) {
                freezeHandoffApproval(tenantId, workitemId, dispatch.getId(), dao.findLatestSpec(tenantId, workitemId));
            }
        }
        return assemble.get();
    }

    /** Reject an old dispatch workflow or stale loaded identity instead of labelling it with a new grant. */
    public void requireApprovedPackageProjection(com.aliyun.autowonder.taskpackage.PackageContext context) {
        if (context.getApprovalSpecDigest() == null) return;
        ApprovalDao.GrantRow grant = dao.findActiveGrant(context.getTenantId(), context.getWorkitemId());
        ApprovalDao.SpecRow spec = grant == null ? null : dao.findSpec(grant.specId());
        if (spec == null || !context.getApprovalSpecDigest().equals(spec.contentDigest())) {
            throw new ApprovalPackagingDeniedException("PACKAGED_SPEC_CHANGED");
        }
        try {
            Long targetSdlcId = context.getSdlcId() == null && context.getSdlc() != null
                    ? parseLong(Objects.toString(context.getSdlc().get("sdlcId"), null)) : context.getSdlcId();
            JsonNode config = objectMapper.readTree(approvedConfigForTarget(context.getTenantId(), context.getWorkitemId(),
                    spec, context.getDispatchId(), context.getAgentId(), context.getAgentVersionId(), targetSdlcId));
            JsonNode approvedAgent = null;
            for (JsonNode agent : config.path("agents")) {
                if (Objects.equals(context.getAgentId(), agent.path("agentId").longValue())
                        && Objects.equals(context.getAgentVersionId(), agent.path("agentVersionId").longValue())) {
                    approvedAgent = agent;
                }
            }
            if (approvedAgent == null || !semanticDigest(context.getIdentity())
                    .equals(approvedAgent.path("profile").path("effectiveIdentityDigest").asText())) {
                throw new ApprovalPackagingDeniedException("PACKAGED_IDENTITY_CHANGED");
            }
            if (!approvedAgent.path("memory").isObject() || !semanticDigest(approvedAgent.path("memory"))
                    .equals(semanticDigest(context.getMemory() == null ? Map.of() : context.getMemory()))) {
                throw new ApprovalPackagingDeniedException("PACKAGED_MEMORY_CHANGED");
            }
            List<Map<String, Object>> expectedRepos = new ArrayList<>();
            for (JsonNode repo : approvedAgent.path("repos")) {
                Map<String, Object> item = new TreeMap<>();
                item.put("repoId", repo.path("repoId").asLong());
                item.put("name", repo.path("name").asText(null));
                item.put("url", repo.path("url").asText(null));
                item.put("ref", trimNullable(repo.path("default_branch").asText(null)));
                boolean writable = "WRITE".equalsIgnoreCase(repo.path("permLevel").asText());
                item.put("allowCommit", writable);
                item.put("allowPush", writable);
                item.put("allowedBranchPatterns", com.aliyun.autowonder.agent.BranchPatternPolicy.decode(
                        repo.path("allowedBranchPatterns").asText(null)));
                expectedRepos.add(item);
            }
            List<Map<String, Object>> actualRepos = new ArrayList<>();
            for (Map<String, Object> repo : context.getRepos() == null ? List.<Map<String, Object>>of() : context.getRepos()) {
                Map<String, Object> item = new TreeMap<>();
                item.put("repoId", ((Number) repo.get("repoId")).longValue());
                item.put("name", repo.get("name"));
                item.put("url", sanitizedRepositoryUrl(Objects.toString(repo.get("url"), null)));
                item.put("ref", trimNullable(Objects.toString(repo.get("ref"), null)));
                item.put("allowCommit", repo.get("allowCommit"));
                item.put("allowPush", repo.get("allowPush"));
                item.put("allowedBranchPatterns", repo.getOrDefault("allowedBranchPatterns", List.of()));
                actualRepos.add(item);
            }
            java.util.Comparator<Map<String, Object>> order = java.util.Comparator.comparingLong(item -> ((Number) item.get("repoId")).longValue());
            expectedRepos.sort(order);
            actualRepos.sort(order);
            if (!semanticDigest(expectedRepos).equals(semanticDigest(actualRepos))) {
                throw new ApprovalPackagingDeniedException("PACKAGED_REPOSITORIES_CHANGED");
            }
            JsonNode workflow = config.path("workflow");
            JsonNode actualWorkflow = objectMapper.valueToTree(context.getSdlc());
            if (!workflow.path("id").asText().equals(actualWorkflow.path("sdlcId").asText())
                    || !Objects.toString(context.getSdlcStepId(), "").equals(actualWorkflow.path("currentStepId").asText())
                    || !semanticDigest(projectWorkflowSteps(workflow.path("steps"), true))
                        .equals(semanticDigest(projectWorkflowSteps(actualWorkflow.path("steps"), false)))) {
                throw new ApprovalPackagingDeniedException("PACKAGED_WORKFLOW_CHANGED");
            }
        } catch (ApprovalPackagingDeniedException denied) {
            throw denied;
        } catch (Exception invalidSpecOrPackage) {
            throw new ApprovalPackagingDeniedException("PACKAGED_CONFIGURATION_UNVERIFIABLE");
        }
    }

    private static String trimNullable(String text) { return text == null || text.isBlank() ? null : text.trim(); }

    private List<Map<String, Object>> projectWorkflowSteps(JsonNode rows, boolean approved) throws Exception {
        if (!rows.isArray()) throw new IllegalArgumentException("workflow steps are missing");
        List<Map<String, Object>> steps = new ArrayList<>();
        for (JsonNode row : rows) {
            Map<String, Object> step = new LinkedHashMap<>();
            step.put("id", row.path(approved ? "stepId" : "id").asText());
            for (String field : List.of("name", "kind")) step.put(field, row.path(field).asText(null));
            step.put("instruction", row.path(approved ? "instructionMd" : "instruction").asText(null));
            JsonNode required = row.path("required");
            step.put("required", required.isMissingNode() || required.isNull() || required.asBoolean() || (required.isNumber() && required.asInt() != 0));
            for (String field : List.of("timeoutSeconds", "retryBudget")) {
                step.put(field, row.path(field).isNumber() ? row.path(field).asLong() : null);
            }
            if (approved) {
                List<Map<String, Object>> checklist = new ArrayList<>();
                JsonNode rawChecklist = parseWorkflowJson(row.path("checklistJson").asText(null), true);
                for (JsonNode item : rawChecklist) {
                    Map<String, Object> entry = new LinkedHashMap<>();
                    if (item.isTextual()) { entry.put("id", "cl_" + checklist.size()); entry.put("text", item.textValue()); }
                    else if (item.isObject()) item.fields().forEachRemaining(e -> entry.put(e.getKey(), e.getValue()));
                    entry.put("checked", false);
                    entry.remove("status"); entry.remove("reason"); checklist.add(entry);
                }
                step.put("checklist", checklist);
                step.put("gatePolicy", parseWorkflowJson(row.path("gatePolicyJson").asText(null), false));
            } else {
                step.put("checklist", row.path("checklist"));
                step.put("gatePolicy", row.path("gatePolicy"));
            }
            steps.add(step);
        }
        return steps;
    }

    private JsonNode parseWorkflowJson(String value, boolean array) {
        try {
            JsonNode parsed = objectMapper.readTree(value);
            if (array ? parsed.isArray() : parsed.isObject()) return parsed;
        } catch (Exception invalid) { /* Same empty fallback as SdlcSnapshotBuilder. */ }
        return array ? objectMapper.createArrayNode() : objectMapper.createObjectNode();
    }

    @Transactional
    public Optional<FrozenSnapshot> approvedFrozenSnapshot(long tenantId, long workitemId) {
        dao.lockWorkitem(tenantId, workitemId);
        if (dao.lockPublished(tenantId) == null) {
            return Optional.empty();
        }
        DispatchDecision decision = authorize(tenantId, workitemId);
        if (!decision.allowed()) {
            throw new ApprovalPackagingDeniedException(decision.reason());
        }
        ApprovalDao.GrantRow grant = dao.findActiveGrant(tenantId, workitemId);
        ApprovalDao.SpecRow spec = grant == null ? null : dao.findSpec(grant.specId());
        if (spec == null || !grant.specDigest().equals(spec.contentDigest())) {
            throw new ApprovalPackagingDeniedException("APPROVED_SPEC_MISSING");
        }
        try {
            JsonNode node = objectMapper.readTree(spec.payloadJson());
            return Optional.of(new FrozenSnapshot(node.path("title").asText(null), node.path("contentMd").asText(null),
                    node.path("clarificationMd").asText(null), node.path("commentsJson").asText(null),
                    node.path("commentsMd").asText(null), node.path("requirementDocumentsJson").asText(null),
                    node.path("attachmentsJson").asText(null), node.path("inputDigest").asText(null), spec.contentDigest()));
        } catch (Exception invalid) {
            throw new ApprovalPackagingDeniedException("APPROVED_SPEC_INVALID");
        }
    }

    @EventListener
    public void onDiscussionClosed(DiscussionClosedEvent event) {
        dao.invalidateGrants(event.tenantId(), event.workitemId(), "WORKITEM_TERMINAL");
        dao.cancelPendingRounds(event.tenantId(), event.workitemId(), "CANCELED");
    }

    public ApprovalDao.PolicyRow requirePolicy(long tenantId) {
        ApprovalDao.PolicyRow policy = dao.findPublished(tenantId);
        if (policy == null) {
            throw problem("approval.error.policy_invalid", "execution approval policy is not published");
        }
        return policy;
    }

    private ApprovalDao.PolicyRow requireLockedPolicy(long tenantId) {
        ApprovalDao.PolicyRow policy = dao.lockPublished(tenantId);
        if (policy == null) {
            throw problem("approval.error.policy_invalid", "execution approval policy is not published");
        }
        return policy;
    }

    /** Admission already owns a transaction; acquire this before the execution-control row. */
    public void lockWorkitemForAdmission(long tenantId, long workitemId) {
        dao.lockWorkitem(tenantId, workitemId);
    }

    /**
     * A fresh RR transaction seals every input range before any ordinary MCP/role read can
     * establish a snapshot. The original dispatch binding, never a newer grant, authorizes it.
     */
    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.REQUIRES_NEW,
            isolation = org.springframework.transaction.annotation.Isolation.REPEATABLE_READ)
    public <T> T withApprovedExecutionInputRead(com.aliyun.autowonder.dispatch.DispatchDO dispatch,
            Collection<Long> requestedWorkitems, boolean liveOnlyOrDelegatedToken, java.util.function.Supplier<T> read) {
        if (dispatch == null || dispatch.getTenantId() == null || dispatch.getWorkitemId() == null
                || dispatch.getId() == null) {
            throw problem("approval.error.execution_input_read_blocked", "execution source is incomplete");
        }
        long tenantId = dispatch.getTenantId(), workitemId = dispatch.getWorkitemId();
        dao.lockWorkitem(tenantId, workitemId);
        ApprovalDao.PolicyRow policy = dao.lockPublished(tenantId);
        ApprovalDao.DispatchBinding binding = dao.findDispatchBinding(tenantId, dispatch.getId());
        if (binding == null) {
            if (policy == null) return read.get();
            Timestamp firstPolicy = dao.firstPolicyPublishedAt(tenantId);
            if (firstPolicy != null && dispatch.getGmtCreate() != null
                    && dispatch.getGmtCreate().before(firstPolicy)) return read.get();
            throw problem("approval.error.execution_input_read_blocked", "dispatch has no execution approval binding");
        }
        if (policy == null || requestedWorkitems == null || requestedWorkitems.isEmpty()
                || requestedWorkitems.stream().anyMatch(id -> !Long.valueOf(workitemId).equals(id))) {
            throw problem("approval.error.execution_input_read_blocked", "read is outside the approved execution input");
        }
        if (liveOnlyOrDelegatedToken) {
            throw problem("approval.error.frozen_input_required", "this live input or delegated credential is not part of the frozen execution input");
        }
        ApprovalDao.GrantRow boundGrant = dao.lockGrant(binding.grantId());
        if (boundGrant == null || boundGrant.tenantId() != tenantId || boundGrant.workitemId() != workitemId
                || !binding.specDigest().equals(boundGrant.specDigest())) {
            throw problem("approval.error.execution_input_read_blocked", "execution input binding is invalid");
        }
        // Current locking reads of clarification/comments/documents/attachments precede the first
        // ordinary read in authorize or in a legacy MCP getter. Keep the range locks until return.
        buildExecutionInput(tenantId, workitemId, boundGrant.policyVersion());
        DispatchDecision decision = authorize(tenantId, workitemId);
        ApprovalDao.GrantRow currentGrant = dao.findActiveGrant(tenantId, workitemId);
        if (!decision.allowed() || currentGrant == null || currentGrant.id() != binding.grantId()
                || !binding.specDigest().equals(currentGrant.specDigest())) {
            throw problem("approval.error.execution_input_read_blocked", "original dispatch approval is no longer valid");
        }
        ApprovalDao.SpecRow boundSpec = dao.findSpec(boundGrant.specId());
        Set<Long> artifactIds = frozenDiscussionArtifactIds(boundSpec);
        ArtifactReadPermit previous = approvedArtifactReads.get();
        approvedArtifactReads.set(new ArtifactReadPermit(tenantId, workitemId, artifactIds,
                // Older snapshots without a verifiable list must not expose extra live comments.
                frozenCommentIds(boundSpec).orElse(Set.of())));
        try {
            return read.get();
        } finally {
            if (previous == null) approvedArtifactReads.remove();
            else approvedArtifactReads.set(previous);
        }
    }

    private Set<Long> frozenDiscussionArtifactIds(ApprovalDao.SpecRow spec) {
        Set<Long> ids = new HashSet<>();
        if (spec == null) return ids;
        try {
            JsonNode attachments = objectMapper.readTree(readSpecField(spec.payloadJson(), "attachmentsJson"));
            if (!attachments.isArray()) return ids;
            for (JsonNode attachment : attachments) {
                String value = attachment.asText();
                int boundary = value.indexOf(':');
                if (boundary < 0) continue;
                JsonNode refs = objectMapper.readTree(value.substring(boundary + 1));
                if (refs.isArray()) for (JsonNode ref : refs) {
                    Long id = null;
                    if (ref.isIntegralNumber() && ref.canConvertToLong()) {
                        id = ref.longValue();
                    } else if (ref.isObject() && ref.path("id").isIntegralNumber()
                            && ref.path("id").canConvertToLong()) {
                        id = ref.path("id").longValue();
                    }
                    if (id != null && id > 0) ids.add(id);
                }
            }
        } catch (Exception invalidLegacySpec) {
            return Set.of();
        }
        return Set.copyOf(ids);
    }

    private boolean classificationMatchesChief(ApprovalDao.ClassificationRow classification,
            ChiefReadinessService.Readiness ready) {
        return classificationSourceMatchesChief(classification, ready)
                && Set.of("SUCCESS", "UNKNOWN").contains(classification.status());
    }

    private ApprovalDao.ClassificationRow currentEffectiveClassification(long tenantId, long workitemId,
            int policyVersion, String inputDigest, ChiefReadinessService.Readiness ready) {
        ApprovalDao.ClassificationRow classification = ready == null || ready.agentId() == null
                || ready.chiefAgentVersionId() == null ? null
                : dao.findReusableClassification(tenantId, workitemId, policyVersion, inputDigest,
                    ChiefClassificationService.CAPABILITY_VERSION, ready.agentId(), ready.chiefAgentVersionId());
        if (!classificationMatchesChief(classification, ready)) {
            throw problem("approval.error.classification_blocked", "current input has no effective successful Chief judgement");
        }
        return classification;
    }

    private boolean classificationSourceMatchesChief(ApprovalDao.ClassificationRow classification,
            ChiefReadinessService.Readiness ready) {
        return classification != null && ready != null && ready.ready()
                && classification.chiefAgentId() != null && classification.chiefAgentVersionId() != null
                && Objects.equals(classification.chiefAgentId(), ready.agentId())
                && Objects.equals(classification.chiefAgentVersionId(), ready.chiefAgentVersionId())
                && ChiefClassificationService.CAPABILITY_VERSION.equals(classification.capabilityVersion());
    }

    private void requireCurrentSpec(long tenantId, long workitemId, ApprovalDao.PolicyRow policy,
            ApprovalDao.SpecRow spec, ChiefReadinessService.Readiness ready) {
        if (spec == null || spec.tenantId() != tenantId || spec.workitemId() != workitemId) {
            throw problem("approval.error.spec_missing", "execution spec is missing");
        }
        ApprovalDao.ClassificationRow classification;
        try {
            classification = dao.findClassification(Long.parseLong(readSpecField(spec.payloadJson(), "classificationId")));
        } catch (RuntimeException missingSource) {
            throw problem("approval.error.classification_blocked", "execution spec has no trusted Chief source");
        }
        if (!classificationMatchesChief(classification, ready) || classification.tenantId() != tenantId
                || classification.workitemId() != workitemId || classification.policyVersion() != policy.versionNo()
                || !String.valueOf(classification.chiefAgentId()).equals(readSpecField(spec.payloadJson(), "chiefAgentId"))
                || !String.valueOf(classification.chiefAgentVersionId()).equals(readSpecField(spec.payloadJson(), "chiefAgentVersionId"))
                || !classification.capabilityVersion().equals(readSpecField(spec.payloadJson(), "classificationCapabilityVersion"))) {
            throw problem("approval.error.classification_blocked", "execution spec Chief source is stale");
        }
        classificationUnknown(classification.resultJson());
        requireSpecBoundToClassification(spec, classification);
        String currentInput = approvedCurrentInput(tenantId, workitemId, policy.versionNo(), spec).inputDigest();
        ApprovalDao.ClassificationRow effective = currentEffectiveClassification(tenantId, workitemId,
                policy.versionNo(), currentInput, ready);
        if (effective.id() != classification.id()) {
            throw problem("approval.error.classification_blocked", "execution spec does not use the first effective Chief judgement");
        }
        if (!currentInput.equals(classification.inputDigest())
                || !currentInput.equals(readSpecField(spec.payloadJson(), "inputDigest"))
                || !approvedCurrentConfig(tenantId, workitemId, spec).digest()
                    .equals(readSpecField(spec.payloadJson(), "executionConfigDigest"))) {
            throw problem("approval.error.spec_missing", "execution inputs or execution configuration changed");
        }
    }

    private boolean roundIsCurrent(long tenantId, long workitemId, ApprovalDao.PolicyRow policy,
            ApprovalDao.RoundRow round, ApprovalDao.SpecRow spec, ChiefReadinessService.Readiness ready) {
        if (policy == null || round == null || spec == null || round.policyVersion() != policy.versionNo()
                || round.specId() != spec.id()) {
            return false;
        }
        try {
            selectedGroups(policy, round);
            requireCurrentSpec(tenantId, workitemId, policy, spec, ready);
            return true;
        } catch (BizException stale) {
            return false;
        }
    }

    private List<ApprovalDao.GroupRow> selectedGroups(ApprovalDao.PolicyRow policy, ApprovalDao.RoundRow round) {
        if (policy.versionNo() != round.policyVersion() || round.selectedGroupKeysJson() == null) {
            throw problem("approval.error.round_not_pending", "round has no trustworthy group snapshot");
        }
        try {
            JsonNode node = objectMapper.readTree(round.selectedGroupKeysJson());
            if (node == null || !node.isArray() || node.isEmpty()) {
                throw new IllegalArgumentException("empty group snapshot");
            }
            Map<String, ApprovalDao.GroupRow> available = new LinkedHashMap<>();
            for (ApprovalDao.GroupRow group : dao.listGroups(policy.id())) {
                available.put(group.groupKey(), group);
            }
            List<ApprovalDao.GroupRow> result = new ArrayList<>();
            Set<String> seen = new HashSet<>();
            for (JsonNode key : node) {
                if (!key.isTextual() || !available.containsKey(key.asText()) || !seen.add(key.asText())) {
                    throw new IllegalArgumentException("invalid group snapshot");
                }
                result.add(available.get(key.asText()));
            }
            return List.copyOf(result);
        } catch (Exception invalid) {
            throw problem("approval.error.round_not_pending", "round group snapshot is invalid");
        }
    }

    private ApprovalRules.RoundOutcome evaluateEligibleRound(long tenantId, ApprovalDao.RoundRow round,
            List<ApprovalDao.GroupRow> groups) {
        List<ApprovalRules.GroupRule> rules = new ArrayList<>();
        Map<String, List<Long>> members = new LinkedHashMap<>();
        Set<Long> configured = new LinkedHashSet<>();
        for (ApprovalDao.GroupRow group : groups) {
            rules.add(new ApprovalRules.GroupRule(group.groupKey(), ApprovalRules.parseRuleType(group.ruleType()),
                    group.threshold(), group.requiredUserId()));
            List<Long> originalMembers = dao.memberIds(group.id());
            members.put(group.groupKey(), originalMembers);
            configured.addAll(originalMembers);
        }
        Set<Long> eligible = new HashSet<>(dao.eligibleReviewerIds(tenantId, configured));
        List<ApprovalRules.GroupVote> votes = new ArrayList<>();
        for (ApprovalDao.VoteRow vote : dao.listVotes(round.id())) {
            if (eligible.contains(vote.voterId())) {
                votes.add(new ApprovalRules.GroupVote(vote.groupKey(), vote.voterId(), vote.decision()));
            }
        }
        // Preserve the original ALL/N_OF_M denominator even when a member loses eligibility.
        return ApprovalRules.evaluateRound(rules, members, votes);
    }

    private JsonNode classificationResult(String resultJson) {
        try {
            JsonNode root = objectMapper.readTree(resultJson);
            if (root == null || !root.isObject() || !root.path("modules").isArray()
                    || !root.path("unknown").isBoolean()) {
                throw new IllegalArgumentException("modules array and unknown boolean are required");
            }
            Set<String> unique = new HashSet<>();
            for (JsonNode module : root.path("modules")) {
                JsonNode key = module.isTextual() ? module : module.path("moduleKey");
                if (!key.isTextual() || key.asText().isBlank() || !unique.add(key.asText().trim())) {
                    throw new IllegalArgumentException("module keys must be nonempty and unique");
                }
            }
            return root;
        } catch (Exception invalid) {
            throw problem("approval.error.classification_blocked", "classification result has an invalid structure");
        }
    }

    private boolean classificationUnknown(String resultJson) {
        return classificationResult(resultJson).path("unknown").asBoolean();
    }

    public List<String> parseModules(String resultJson) {
        {
            JsonNode root = classificationResult(resultJson);
            JsonNode modules = root.path("modules");
            List<String> keys = new ArrayList<>();
            if (modules.isArray()) {
                for (JsonNode module : modules) {
                    String key = module.isTextual() ? module.asText() : module.path("moduleKey").asText(null);
                    if (key != null && !key.isBlank()) {
                        keys.add(key.trim());
                    }
                }
            }
            return keys;
        }
    }

    private String writeJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (Exception invalid) {
            throw new IllegalStateException("cannot serialize approval payload", invalid);
        }
    }

    public static String digestOf(String value) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] bytes = digest.digest(value.getBytes(StandardCharsets.UTF_8));
            StringBuilder builder = new StringBuilder(bytes.length * 2);
            for (byte b : bytes) {
                builder.append(Character.forDigit((b >> 4) & 0xF, 16)).append(Character.forDigit(b & 0xF, 16));
            }
            return builder.toString();
        } catch (NoSuchAlgorithmException missing) {
            throw new IllegalStateException("SHA-256 is unavailable", missing);
        }
    }

    @Override
    public void onTerminal(long tenantId, long workitemId, String category) {
        dao.invalidateGrants(tenantId, workitemId, "WORKITEM_" + category);
        dao.cancelPendingRounds(tenantId, workitemId, "CANCELED");
    }

    @Override
    public void onReopened(long tenantId, long workitemId) {
        // History survives reopening, but an old approval never becomes valid again.
        dao.invalidateGrants(tenantId, workitemId, "WORKITEM_REOPENED");
    }

    private String readSpecField(String payloadJson, String field) {
        if (payloadJson == null) {
            return null;
        }
        try {
            JsonNode node = objectMapper.readTree(payloadJson).path(field);
            return node.isMissingNode() || node.isNull() ? null : node.asText();
        } catch (Exception invalid) {
            return null;
        }
    }

    private BizException problem(String key, String diagnostic) {
        return BizException.keyed(ErrorCode.CONFLICT, key, new Object[0], diagnostic);
    }
}
