package com.aliyun.autowonder.artifact;

import com.aliyun.autowonder.json.JSON;
import com.aliyun.autowonder.artifact.dto.ArtifactVO;
import com.aliyun.autowonder.audit.AuditLogRecord;
import com.aliyun.autowonder.audit.AuditLogService;
import com.aliyun.autowonder.common.error.BizException;
import com.aliyun.autowonder.common.error.ErrorCode;
import com.aliyun.autowonder.dispatch.ExecutionSourceType;
import com.aliyun.autowonder.scheduledtask.ScheduledTaskDO;
import com.aliyun.autowonder.scheduledtask.ScheduledTaskDao;
import com.aliyun.autowonder.scheduledtask.ScheduledTaskStatus;
import com.aliyun.autowonder.storage.ObjectStorage;
import com.aliyun.autowonder.storage.OssProperties;
import com.aliyun.autowonder.storage.StoredObject;
import com.aliyun.autowonder.workitem.WorkitemDO;
import com.aliyun.autowonder.workitem.WorkitemDao;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

@Service
public class RequirementDocumentService {

    public static final String TYPE = "REQUIREMENT_DOC";
    public static final String PREFIX = "requirements/";
    public static final String CLARIFICATION_FILENAME = "clarification.md";

    /** Archive guards for .zip and .docx; entry cap matches SkillPackageService.MAX_ENTRIES. */
    static final int MAX_ZIP_ENTRIES = 500;
    static final long MAX_ZIP_INFLATED_BYTES = 50L * 1024L * 1024L;
    static final int MAX_ZIP_PATH_DEPTH = 20;
    private static final String DOCX_REQUIRED_ENTRY = "word/document.xml";
    private static final Pattern DRIVE_LETTER_ENTRY = Pattern.compile("^[A-Za-z]:");

    private enum ContextKind { MARKDOWN, TEXT, CODE, VISUAL, PDF, WORD, ARCHIVE, BINARY }

    private record ContextFileType(String contentType, ContextKind contextKind) { }

    private static final ContextFileType MARKDOWN_TYPE =
            new ContextFileType("text/markdown", ContextKind.MARKDOWN);
    private static final ContextFileType PLAIN_TEXT_TYPE =
            new ContextFileType("text/plain", ContextKind.TEXT);
    private static final ContextFileType HTML_TYPE =
            new ContextFileType("text/html", ContextKind.TEXT);
    private static final ContextFileType PDF_TYPE =
            new ContextFileType("application/pdf", ContextKind.PDF);
    private static final ContextFileType PNG_TYPE =
            new ContextFileType("image/png", ContextKind.VISUAL);
    private static final ContextFileType JPEG_TYPE =
            new ContextFileType("image/jpeg", ContextKind.VISUAL);
    private static final ContextFileType WEBP_TYPE =
            new ContextFileType("image/webp", ContextKind.VISUAL);
    static final String DOCX_CONTENT_TYPE =
            "application/vnd.openxmlformats-officedocument.wordprocessingml.document";
    private static final ContextFileType DOCX_TYPE =
            new ContextFileType(DOCX_CONTENT_TYPE, ContextKind.WORD);
    private static final ContextFileType DOC_TYPE =
            new ContextFileType("application/msword", ContextKind.WORD);
    private static final ContextFileType JAVA_TYPE =
            new ContextFileType("text/x-java-source", ContextKind.CODE);
    private static final ContextFileType PYTHON_TYPE =
            new ContextFileType("text/x-python", ContextKind.CODE);
    private static final ContextFileType ZIP_TYPE =
            new ContextFileType("application/zip", ContextKind.ARCHIVE);
    private static final ContextFileType BINARY_TYPE =
            new ContextFileType("application/octet-stream", ContextKind.BINARY);

    /**
     * Known formats retain their content validation and metadata. Other files are stored as
     * opaque attachments; format recognition does not restrict which extensions can be uploaded.
     */
    private static final Map<String, ContextFileType> TYPES_BY_EXTENSION = buildTypesByExtension();

    /** Wildcard advertised by MCP/CLI metadata: any filename extension (including none). */
    public static final List<String> SUPPORTED_EXTENSIONS = List.of("*");

    private static Map<String, ContextFileType> buildTypesByExtension() {
        Map<String, ContextFileType> types = new LinkedHashMap<>();
        types.put("md", MARKDOWN_TYPE);
        types.put("markdown", MARKDOWN_TYPE);
        types.put("txt", PLAIN_TEXT_TYPE);
        types.put("html", HTML_TYPE);
        types.put("pdf", PDF_TYPE);
        types.put("png", PNG_TYPE);
        types.put("jpg", JPEG_TYPE);
        types.put("jpeg", JPEG_TYPE);
        types.put("webp", WEBP_TYPE);
        types.put("docx", DOCX_TYPE);
        types.put("doc", DOC_TYPE);
        types.put("java", JAVA_TYPE);
        types.put("py", PYTHON_TYPE);
        types.put("zip", ZIP_TYPE);
        return Collections.unmodifiableMap(types);
    }

    /** Shared monitor for every requirement-document write entry point in this JVM. */
    private static final Object WRITE_LOCK = new Object();

    @Autowired private com.aliyun.autowonder.dispatch.ManagedWriteGuard managedWrites;
    @Autowired private ManagedRequirementStaging managedStaging;

    private final ArtifactDao artifactDao;
    private final WorkitemDao workitemDao;
    private final ScheduledTaskDao scheduledTaskDao;
    private final ObjectStorage storage;
    private final AuditLogService auditLogService;
    private final String artifactBucket;

    @Autowired
    public RequirementDocumentService(ArtifactDao artifactDao, WorkitemDao workitemDao,
                                      ScheduledTaskDao scheduledTaskDao,
                                      ObjectStorage storage, AuditLogService auditLogService,
                                      OssProperties ossProperties) {
        this.artifactDao = artifactDao;
        this.workitemDao = workitemDao;
        this.scheduledTaskDao = scheduledTaskDao;
        this.storage = storage;
        this.auditLogService = auditLogService;
        this.artifactBucket = ossProperties.resolveArtifactBucket();
    }

    RequirementDocumentService(ArtifactDao artifactDao, WorkitemDao workitemDao,
                               ObjectStorage storage, AuditLogService auditLogService,
                               OssProperties ossProperties) {
        this(artifactDao, workitemDao, null, storage, auditLogService, ossProperties);
    }

    @Transactional
    public List<ArtifactVO> uploadWeb(long workitemId, MultipartFile[] files,
                                      long workspaceId, long userId) throws IOException {
        synchronized (WRITE_LOCK) {
            return uploadMultipart(workitemOwner(workitemId), files, workspaceId, userId, "WEB");
        }
    }

    @Transactional
    public List<ArtifactVO> uploadWeb(ArtifactOwnerRef owner, MultipartFile[] files,
                                      long workspaceId, long userId) throws IOException {
        synchronized (WRITE_LOCK) {
            return uploadMultipart(owner, files, workspaceId, userId, "WEB");
        }
    }

    @Transactional(propagation=org.springframework.transaction.annotation.Propagation.NOT_SUPPORTED)
    public List<ArtifactVO> uploadCli(long workitemId, MultipartFile[] files,
                                                   long workspaceId, long userId) throws IOException {
        return uploadCli(workitemOwner(workitemId),files,workspaceId,userId);
    }

    @Transactional(propagation=org.springframework.transaction.annotation.Propagation.NOT_SUPPORTED)
    public List<ArtifactVO> uploadCli(ArtifactOwnerRef owner, MultipartFile[] files,
                                                   long workspaceId, long userId) throws IOException {
        if(managedWrites!=null && managedWrites.hasContext()) return uploadMultipart(owner,files,workspaceId,userId,"CLI");
        synchronized(WRITE_LOCK) {
            if(managedWrites==null) return uploadMultipart(owner,files,workspaceId,userId,"CLI");
            try { return managedWrites.commit(workspaceId,()->{try {return uploadMultipart(owner,files,workspaceId,userId,"CLI");} catch(IOException failure) {throw new java.io.UncheckedIOException(failure);}}); }
            catch(java.io.UncheckedIOException failure) {throw failure.getCause();}
        }
    }

    private List<ArtifactVO> uploadMultipart(ArtifactOwnerRef owner, MultipartFile[] files,
                                             long workspaceId, long userId, String source) throws IOException {
        if (files == null || files.length == 0) {
            throw new BizException(ErrorCode.PARAM_INVALID);
        }
        List<Candidate> candidates = new ArrayList<>();
        try {
            for (MultipartFile file : files) {
                String filename = sanitizeFilename(file.getOriginalFilename());
                ContextFileType type = fileTypeFor(filename);
                Path temp = Files.createTempFile("aw-reqdoc-", ".tmp");
                long size;
                try {
                    file.transferTo(temp.toFile());
                    size = Files.size(temp);
                    validateFile(temp, type);
                } catch (IOException | RuntimeException e) {
                    deleteQuietly(temp);
                    throw e;
                }
                candidates.add(new Candidate(filename, temp, size, null, type));
            }
            if (managedWrites != null && managedWrites.hasContext()) {
                return uploadManaged(owner, candidates, workspaceId, userId, source);
            }
            return uploadCandidates(owner, candidates, workspaceId, userId, source);
        } finally {
            for (Candidate candidate : candidates) {
                deleteQuietly(candidate.tempFile());
            }
        }
    }

    public ArtifactVO uploadMcp(long workitemId, String filename, byte[] bytes,
                                             long workspaceId, long userId, String sourcePath) {
        return uploadMcp(workitemOwner(workitemId), filename, bytes, workspaceId, userId, sourcePath);
    }

    @Transactional(propagation=org.springframework.transaction.annotation.Propagation.NOT_SUPPORTED)
    public ArtifactVO uploadMcp(ArtifactOwnerRef owner, String filename, byte[] bytes,
                                             long workspaceId, long userId, String sourcePath) {
        return withValidatedCandidate(filename, bytes, sourcePath, candidate -> {
            var candidates = List.of(candidate);
            if (managedWrites != null && managedWrites.hasContext()) {
                return uploadManaged(owner, candidates, workspaceId, userId, "MCP").getFirst();
            }
            synchronized (WRITE_LOCK) {
                if (managedWrites != null) {
                    return managedWrites.commit(workspaceId,
                            () -> uploadCandidates(owner, candidates, workspaceId, userId, "MCP").getFirst());
                }
                return uploadCandidates(owner, candidates, workspaceId, userId, "MCP").getFirst();
            }
        });
    }

    private ArtifactVO withValidatedCandidate(String filename, byte[] bytes, String sourcePath,
                                              Function<Candidate, ArtifactVO> store) {
        String safeFilename = sanitizeFilename(filename);
        ContextFileType type = fileTypeFor(safeFilename);
        if (bytes == null) {
            throw new BizException(ErrorCode.PARAM_INVALID);
        }
        Path temp = null;
        try {
            temp = Files.createTempFile("aw-reqdoc-", ".tmp");
            Files.write(temp, bytes);
            validateFile(temp, type);
            return store.apply(new Candidate(safeFilename, temp, bytes.length, sourcePath, type));
        } catch (IOException failure) {
            throw new BizException(ErrorCode.STORAGE_ERROR);
        } finally {
            deleteQuietly(temp);
        }
    }

    /**
     * Keeps exactly one generated clarification attachment. A later confirmed rewrite replaces
     * the previous generated document instead of consuming another requirement-document slot.
     */
    public ArtifactVO replaceClarificationDocument(long workitemId, String contentMd,
                                                    long workspaceId, long userId) {
        synchronized (WRITE_LOCK) {
            ArtifactOwnerRef owner = workitemOwner(workitemId);
            ensureOwner(owner, workspaceId, true);
            List<ArtifactDO> existing = listDocuments(owner, workspaceId);
            for (ArtifactDO artifact : existing) {
                if (isClarificationDocument(artifact)) {
                    storage.delete(artifact.getOssRef());
                    deleteArtifact(owner, workspaceId, artifact.getId());
                    recordAudit(workspaceId, userId, owner, artifact.getId(), artifact.getName(),
                            artifact.getSize(), "DELETE_REQUIREMENT_DOC", "CLARIFICATION");
                }
            }
            byte[] bytes = contentMd == null ? new byte[0] : contentMd.getBytes(StandardCharsets.UTF_8);
            Path temp = null;
            try {
                temp = Files.createTempFile("aw-reqdoc-", ".tmp");
                Files.write(temp, bytes);
                return uploadCandidates(owner,
                        List.of(new Candidate(CLARIFICATION_FILENAME, temp, bytes.length, "autowonder:clarification", MARKDOWN_TYPE)),
                        workspaceId, userId, "CLARIFICATION").get(0);
            } catch (IOException failure) {
                throw new BizException(ErrorCode.STORAGE_ERROR);
            } finally {
                deleteQuietly(temp);
            }
        }
    }

    /** Publish an independent copy. Never overwrite the object behind a live document or a discussion message. */
    @Transactional
    public ArtifactVO syncDiscussionFile(long workitemId, long workspaceId, long userId, long fileId,
                                         String filename, byte[] bytes, Long expectedDocumentId) {
        var owner = workitemOwner(workitemId);
        if (workitemDao.findByIdForUpdate(workitemId, workspaceId) == null) {
            throw new BizException(ErrorCode.WORKITEM_NOT_FOUND);
        }
        return withValidatedCandidate(filename, bytes, "discussion:" + fileId, candidate -> {
            var existing = artifactDao.listDocumentsForUpdate(workspaceId, owner.sourceType().name(), workitemId, TYPE);
            String name = PREFIX + candidate.filename();
            var previous = existing.stream().filter(a -> name.equals(a.getName())).findFirst().orElse(null);
            if (!java.util.Objects.equals(expectedDocumentId, previous == null ? null : previous.getId())) {
                throw new BizException(ErrorCode.CONFLICT);
            }
            validateConflicts(existing.stream().filter(a -> a != previous).toList(), List.of(candidate));
            if (previous != null) {
                if (artifactDao.deleteById(workspaceId, previous.getId()) != 1) throw new BizException(ErrorCode.CONFLICT);
                recordAudit(workspaceId, userId, owner, previous.getId(), previous.getName(), previous.getSize(),
                        "DELETE_REQUIREMENT_DOC", "DISCUSSION");
            }
            return storeCandidate(owner, candidate, workspaceId, userId, "DISCUSSION",
                    java.util.UUID.randomUUID() + "/" + candidate.filename(), previous);
        });
    }

    public List<ArtifactVO> list(long workitemId, long workspaceId) {
        return list(workitemOwner(workitemId), workspaceId);
    }

    public List<ArtifactVO> list(ArtifactOwnerRef owner, long workspaceId) {
        ensureOwner(owner, workspaceId, false);
        List<ArtifactVO> result = new ArrayList<>();
        for (ArtifactDO artifact : listDocuments(owner, workspaceId)) {
            result.add(toVO(artifact));
        }
        return result;
    }

    /**
     * Reads the stored bytes of a single requirement document for the CLI download endpoint.
     * Applies the same live visibility checks as {@link #list(long, long)}; returns the original
     * filename (without the {@code requirements/} prefix) and a best-effort content type.
     */
    public DocumentContent readDocument(long workitemId, long artifactId, long workspaceId) {
        ArtifactOwnerRef owner = workitemOwner(workitemId);
        ensureOwner(owner, workspaceId, false);
        ArtifactDO artifact = findArtifact(owner, workspaceId, artifactId);
        if (!isRequirementDocument(artifact, workspaceId, owner)) {
            throw new BizException(ErrorCode.ARTIFACT_NOT_FOUND);
        }
        byte[] bytes = storage.get(artifact.getOssRef());
        if (bytes == null) {
            throw new BizException(ErrorCode.ARTIFACT_NOT_FOUND);
        }
        String filename = stripPrefix(artifact.getName());
        return new DocumentContent(filename, bytes, fileTypeFor(filename).contentType());
    }

    private static String stripPrefix(String name) {
        return name != null && name.startsWith(PREFIX) ? name.substring(PREFIX.length()) : name;
    }

    public record DocumentContent(String filename, byte[] bytes, String contentType) { }

    public void delete(long workitemId, long artifactId, long workspaceId, long userId) {
        delete(workitemOwner(workitemId), artifactId, workspaceId, userId);
    }

    @Transactional(propagation=org.springframework.transaction.annotation.Propagation.NOT_SUPPORTED)
    public void delete(ArtifactOwnerRef owner, long artifactId, long workspaceId, long userId) {
        if(managedWrites!=null && managedWrites.hasContext()) {
            String detached=managedWrites.commit(workspaceId,()->{
                ensureOwner(owner,workspaceId,true);
                var artifact=findArtifact(owner,workspaceId,artifactId);
                if(!isRequirementDocument(artifact,workspaceId,owner)) throw new BizException(ErrorCode.ARTIFACT_NOT_FOUND);
                deleteArtifact(owner,workspaceId,artifactId);
                recordAudit(workspaceId,userId,owner,artifactId,artifact.getName(),artifact.getSize(),auditAction(owner,"DELETE_REQUIREMENT_DOC"),null);
                return artifact.getOssRef();
            },managedStaging.target(owner));
            // Only private, non-reusable keys are owned by this detach. Historical shared bytes remain intact.
            managedStaging.deleteAfterDetach(detached);
            return;
        }
        synchronized(WRITE_LOCK) {
            if(managedWrites!=null) managedWrites.commit(workspaceId,()->{deleteLegacy(owner,artifactId,workspaceId,userId);return null;});
            else deleteLegacy(owner,artifactId,workspaceId,userId);
        }
    }

    private void deleteLegacy(ArtifactOwnerRef owner,long artifactId,long workspaceId,long userId) {
        ensureOwner(owner, workspaceId, true);
        ArtifactDO artifact = findArtifact(owner, workspaceId, artifactId);
        if (!isRequirementDocument(artifact, workspaceId, owner)) {
            throw new BizException(ErrorCode.ARTIFACT_NOT_FOUND);
        }
        storage.delete(artifact.getOssRef());
        deleteArtifact(owner, workspaceId, artifactId);
        recordAudit(workspaceId, userId, owner, artifactId, artifact.getName(), artifact.getSize(),
                auditAction(owner, "DELETE_REQUIREMENT_DOC"), null);
    }

    private List<ArtifactVO> uploadCandidates(ArtifactOwnerRef owner, List<Candidate> candidates,
                                              long workspaceId, long userId, String source) {
        ensureOwner(owner, workspaceId, true);
        List<ArtifactDO> existing = listDocuments(owner, workspaceId);
        validateConflicts(existing, candidates);
        List<ArtifactVO> result = new ArrayList<>();
        for (Candidate candidate : candidates) {
            result.add(storeCandidate(owner, candidate, workspaceId, userId, source));
        }
        return result;
    }

    private List<ArtifactVO> uploadManaged(ArtifactOwnerRef owner,List<Candidate> candidates,long tenant,long actor,String source) {
        ensureOwner(owner,tenant,false);
        validateConflicts(listDocuments(owner,tenant),candidates);
        List<ManagedRequirementStaging.Prepared> prepared=new ArrayList<>();
        for(var candidate:candidates) prepared.add(managedStaging.prepare(tenant,owner,candidate.tempFile(),candidate.size()));
        return managedWrites.commit(tenant,()->{
            // Current reads after the exact target lock serialize duplicate-name decisions.
            ensureOwner(owner,tenant,true);
            validateConflicts(artifactDao.listDocumentsForUpdate(tenant,owner.sourceType().name(),owner.sourceId(),TYPE),candidates);
            List<ArtifactVO> result=new ArrayList<>();
            for(int i=0;i<candidates.size();i++) {
                var stage=prepared.get(i);managedStaging.verifyAttach(stage,tenant,owner);
                var candidate=candidates.get(i);var stored=stage.object();
                ArtifactDO artifact=new ArtifactDO();artifact.setTenantId(tenant);artifact.setSourceType(owner.sourceType().name());
                artifact.setWorkitemId(owner.sourceId());artifact.setName(PREFIX+candidate.filename);artifact.setType(TYPE);
                artifact.setOssRef(stored.getOssRef());artifact.setSize(stored.getSize());
                artifact.setMetaJson(metaJson(source,actor,candidate.sourcePath,candidate.type));artifactDao.insert(artifact);
                recordAudit(tenant,actor,owner,artifact.getId(),artifact.getName(),stored.getSize(),auditAction(owner,"UPLOAD_REQUIREMENT_DOC"),source);
                result.add(toVO(artifact));
            }
            return result;
        },managedStaging.target(owner));
        // An ambiguous commit is deliberately left for the expiry collector, never deleted on exception.
    }

    private ArtifactVO storeCandidate(ArtifactOwnerRef owner, Candidate candidate,
                                      long workspaceId, long userId, String source) {
        return storeCandidate(owner, candidate, workspaceId, userId, source, candidate.filename, null);
    }

    private ArtifactVO storeCandidate(ArtifactOwnerRef owner, Candidate candidate, long workspaceId,
                                      long userId, String source, String objectName, ArtifactDO previous) {
        String name = PREFIX + candidate.filename;
        String key = ownerPath(workspaceId, owner) + objectName;
        StoredObject stored;
        try {
            stored = storage.putFile(artifactBucket, key, candidate.tempFile());
        } catch (RuntimeException e) {
            throw new BizException(ErrorCode.STORAGE_ERROR);
        }

        ArtifactDO artifact = new ArtifactDO();
        artifact.setTenantId(workspaceId);
        artifact.setSourceType(owner.sourceType().name());
        artifact.setWorkitemId(owner.sourceId());
        artifact.setDispatchId(null);
        artifact.setName(name);
        artifact.setType(TYPE);
        artifact.setOssRef(stored.getOssRef());
        artifact.setSize(stored.getSize());
        artifact.setMetaJson(metaJson(source, userId, candidate.sourcePath, candidate.type));
        try {
            artifactDao.insert(artifact);
        } catch (RuntimeException e) {
            storage.delete(stored.getOssRef());
            throw e;
        }
        if ("DISCUSSION".equals(source)) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override public void afterCompletion(int status) {
                    if (status == STATUS_ROLLED_BACK) storage.delete(stored.getOssRef());
                    if (status == STATUS_COMMITTED && previous != null) storage.delete(previous.getOssRef());
                }
            });
        }
        recordAudit(workspaceId, userId, owner, artifact.getId(), name, stored.getSize(),
                auditAction(owner, "UPLOAD_REQUIREMENT_DOC"), source);
        return toVO(artifact);
    }

    private void validateConflicts(List<ArtifactDO> existing, List<Candidate> candidates) {
        Set<String> names = new LinkedHashSet<>();
        for (ArtifactDO artifact : existing) {
            names.add(artifact.getName());
        }
        for (Candidate candidate : candidates) {
            String name = PREFIX + candidate.filename();
            if (!names.add(name)) {
                throw new BizException(ErrorCode.CONFLICT);
            }
        }
    }

    private void ensureOwner(ArtifactOwnerRef owner, long workspaceId, boolean mutation) {
        if (owner.sourceType() == ExecutionSourceType.WORKITEM) {
            WorkitemDO workitem = workitemDao.findById(owner.sourceId());
            if (workitem == null || workitem.getTenantId() == null || workitem.getTenantId() != workspaceId) {
                throw new BizException(ErrorCode.WORKITEM_NOT_FOUND);
            }
            return;
        }
        if (owner.sourceType() == ExecutionSourceType.SCHEDULED_TASK) {
            ScheduledTaskDO task = mutation
                    ? scheduledTaskDao.findByIdForUpdate(workspaceId, owner.sourceId())
                    : scheduledTaskDao.findById(workspaceId, owner.sourceId());
            if (task == null) {
                throw new BizException(ErrorCode.SCHEDULED_TASK_NOT_FOUND);
            }
            if (mutation && ScheduledTaskStatus.ARCHIVED.name().equals(task.getStatus())) {
                throw new BizException(ErrorCode.SCHEDULED_TASK_INVALID_STATE);
            }
            return;
        }
        throw new BizException(ErrorCode.PARAM_INVALID);
    }

    private boolean isRequirementDocument(ArtifactDO artifact, long workspaceId, ArtifactOwnerRef owner) {
        return artifact != null
                && artifact.getTenantId() != null && artifact.getTenantId() == workspaceId
                && owner.sourceType() == ExecutionSourceType.valueOrWorkitem(artifact.getSourceType())
                && artifact.getWorkitemId() != null && artifact.getWorkitemId() == owner.sourceId()
                && TYPE.equals(artifact.getType());
    }

    private List<ArtifactDO> listDocuments(ArtifactOwnerRef owner, long workspaceId) {
        return owner.sourceType() == ExecutionSourceType.WORKITEM
                ? artifactDao.listByWorkitemAndType(workspaceId, owner.sourceId(), TYPE)
                : artifactDao.listBySource(workspaceId, owner.sourceType().name(), owner.sourceId(), TYPE);
    }

    private ArtifactDO findArtifact(ArtifactOwnerRef owner, long workspaceId, long artifactId) {
        return owner.sourceType() == ExecutionSourceType.WORKITEM
                ? artifactDao.findWorkitemByTenantAndId(workspaceId, artifactId)
                : artifactDao.findBySourceAndId(workspaceId, owner.sourceType().name(), owner.sourceId(), artifactId);
    }

    private void deleteArtifact(ArtifactOwnerRef owner, long workspaceId, long artifactId) {
        if (owner.sourceType() == ExecutionSourceType.WORKITEM) {
            artifactDao.deleteById(workspaceId, artifactId);
        } else {
            artifactDao.deleteBySourceAndId(workspaceId, owner.sourceType().name(), owner.sourceId(), artifactId);
        }
    }

    private ArtifactOwnerRef workitemOwner(long workitemId) {
        return new ArtifactOwnerRef(ExecutionSourceType.WORKITEM, workitemId);
    }

    private String ownerPath(long workspaceId, ArtifactOwnerRef owner) {
        String ownerSegment = owner.sourceType() == ExecutionSourceType.WORKITEM
                ? "workitem" : "scheduled-task";
        return "t/" + workspaceId + "/" + ownerSegment + "/" + owner.sourceId() + "/requirements/";
    }

    private String auditAction(ArtifactOwnerRef owner, String workitemAction) {
        return owner.sourceType() == ExecutionSourceType.SCHEDULED_TASK
                ? workitemAction.replace("REQUIREMENT_DOC", "SCHEDULED_TASK_REQUIREMENT_DOC")
                : workitemAction;
    }

    private boolean isClarificationDocument(ArtifactDO artifact) {
        return artifact != null && (PREFIX + CLARIFICATION_FILENAME).equals(artifact.getName());
    }

    private String sanitizeFilename(String raw) {
        if (raw == null) {
            throw new BizException(ErrorCode.PARAM_INVALID);
        }
        String filename = raw.trim();
        if (filename.isEmpty() || filename.contains("/") || filename.contains("\\")
                || filename.equals(".") || filename.equals("..") || filename.contains("..")) {
            throw new BizException(ErrorCode.PARAM_INVALID);
        }
        for (int i = 0; i < filename.length(); i++) {
            if (Character.isISOControl(filename.charAt(i))) {
                throw new BizException(ErrorCode.PARAM_INVALID);
            }
        }
        return filename;
    }

    private ContextFileType fileTypeFor(String filename) {
        return TYPES_BY_EXTENSION.getOrDefault(extensionOf(filename), BINARY_TYPE);
    }

    private static String extensionOf(String filename) {
        String lower = filename.toLowerCase(Locale.ROOT);
        int dot = lower.lastIndexOf('.');
        return dot < 0 || dot == lower.length() - 1 ? "" : lower.substring(dot + 1);
    }

    private void validateFile(Path file, ContextFileType type) {
        byte[] header = readHeader(file, 16);
        switch (type.contextKind()) {
            case MARKDOWN, TEXT, CODE -> validateTextFile(file);
            case PDF -> requireSignature(hasPdfSignature(header), "artifact.document.signature_pdf", "文件内容与 PDF 格式不符");
            case VISUAL -> requireSignature(hasImageSignature(type.contentType(), header),
                    "artifact.document.signature_image", "文件内容与图片格式不符");
            case WORD -> validateWordFile(file, header, type.contentType());
            case ARCHIVE -> validateZipFile(file, header, null);
            case BINARY -> {
                // OOXML (including Excel), JAR and renamed ZIP files keep archive protections.
                if (hasZipSignature(header)) {
                    validateZipFile(file, header, null);
                }
            }
            // Exhaustive today; an explicit default keeps a future ContextKind from failing open.
            default -> throw new BizException(ErrorCode.PARAM_INVALID);
        }
    }

    private static byte[] readHeader(Path file, int maxBytes) {
        try (InputStream input = Files.newInputStream(file)) {
            return input.readNBytes(maxBytes);
        } catch (IOException failure) {
            throw new BizException(ErrorCode.STORAGE_ERROR);
        }
    }

    private static void deleteQuietly(Path file) {
        if (file == null) {
            return;
        }
        try {
            Files.deleteIfExists(file);
        } catch (IOException ignored) {
            // Best-effort temp cleanup; the OS temp sweeper handles stragglers.
        }
    }

    /**
     * .docx is an OOXML ZIP container, so it gets the same archive guards and must carry
     * word/document.xml; a renamed plain ZIP is rejected as format forgery. .doc is legacy OLE2.
     * Neither path ever parses or runs document macros.
     */
    private void validateWordFile(Path file, byte[] header, String contentType) {
        if (DOCX_CONTENT_TYPE.equals(contentType)) {
            validateZipFile(file, header, DOCX_REQUIRED_ENTRY);
            return;
        }
        requireSignature(hasOle2Signature(header), "artifact.document.signature_doc", "文件内容与 .doc 格式不符");
    }

    private static void requireSignature(boolean valid, String key, String message) {
        if (!valid) {
            throw BizException.keyed(ErrorCode.PARAM_INVALID, key, null, message);
        }
    }

    private void validateZipFile(Path file, byte[] header, String requiredEntry) {
        requireSignature(hasZipSignature(header), "artifact.document.signature_zip", "文件内容与 ZIP 格式不符");
        int entries = 0;
        long inflated = 0;
        boolean foundRequired = requiredEntry == null;
        byte[] buffer = new byte[8192];
        try (ZipInputStream zis = new ZipInputStream(Files.newInputStream(file))) {
            ZipEntry entry;
            while ((entry = zis.getNextEntry()) != null) {
                if (++entries > MAX_ZIP_ENTRIES) {
                    throw BizException.keyed(ErrorCode.PARAM_INVALID,
                            "artifact.document.zip_entries_limit", new Object[]{MAX_ZIP_ENTRIES},
                            "压缩包条目数超过上限 " + MAX_ZIP_ENTRIES);
                }
                validateZipEntryName(entry.getName());
                if (requiredEntry != null && requiredEntry.equals(entry.getName())) {
                    foundRequired = true;
                }
                if (entry.isDirectory()) {
                    continue;
                }
                int read;
                while ((read = zis.read(buffer)) >= 0) {
                    inflated += read;
                    if (inflated > MAX_ZIP_INFLATED_BYTES) {
                        throw BizException.keyed(ErrorCode.PARAM_INVALID,
                                "artifact.document.zip_inflated_limit", new Object[]{MAX_ZIP_INFLATED_BYTES / 1024L / 1024L},
                                "压缩包解压后大小超过上限 " + (MAX_ZIP_INFLATED_BYTES / 1024L / 1024L) + "MB");
                    }
                }
            }
        } catch (IOException | IllegalArgumentException e) {
            throw BizException.keyed(ErrorCode.PARAM_INVALID,
                    "artifact.document.zip_unparseable", null,
                    "压缩包无法解析");
        }
        if (!foundRequired) {
            throw BizException.keyed(ErrorCode.PARAM_INVALID,
                    "artifact.document.docx_content_invalid", null,
                    "文件内容与 .docx 格式不符");
        }
    }

    /** Same entry-name rules as SkillPackageService, plus a directory depth cap. */
    private static void validateZipEntryName(String name) {
        if (name == null || name.isBlank() || name.startsWith("/") || name.startsWith("\\")
                || name.contains("..") || name.contains("\\")
                || DRIVE_LETTER_ENTRY.matcher(name).find()) {
            throw BizException.keyed(ErrorCode.PARAM_INVALID,
                    "artifact.document.zip_path_invalid", null,
                    "压缩包条目名非法，疑似路径穿越");
        }
        int depth = 0;
        for (String segment : name.split("/")) {
            if (!segment.isEmpty()) {
                depth++;
            }
        }
        if (depth > MAX_ZIP_PATH_DEPTH) {
            throw BizException.keyed(ErrorCode.PARAM_INVALID,
                    "artifact.document.zip_depth_limit", new Object[]{MAX_ZIP_PATH_DEPTH},
                    "压缩包目录层级超过上限 " + MAX_ZIP_PATH_DEPTH);
        }
    }

    private void validateTextFile(Path file) {
        try (java.io.Reader reader = new java.io.InputStreamReader(
                Files.newInputStream(file),
                StandardCharsets.UTF_8.newDecoder()
                        .onMalformedInput(CodingErrorAction.REPORT)
                        .onUnmappableCharacter(CodingErrorAction.REPORT))) {
            char[] buffer = new char[8192];
            while (reader.read(buffer) >= 0) {
                // Stream-decode without buffering the whole file.
            }
        } catch (Exception e) {
            throw new BizException(ErrorCode.PARAM_INVALID);
        }
    }

    private boolean hasPdfSignature(byte[] bytes) {
        return bytes.length >= 5
                && bytes[0] == '%' && bytes[1] == 'P' && bytes[2] == 'D' && bytes[3] == 'F'
                && bytes[4] == '-';
    }

    /** Accepts both a local file header and a bare end-of-central-directory (empty archive). */
    private boolean hasZipSignature(byte[] bytes) {
        return bytes.length >= 4
                && bytes[0] == 'P' && bytes[1] == 'K'
                && ((bytes[2] == 3 && bytes[3] == 4) || (bytes[2] == 5 && bytes[3] == 6));
    }

    private boolean hasOle2Signature(byte[] bytes) {
        return bytes.length >= 8
                && bytes[0] == (byte) 0xD0 && bytes[1] == (byte) 0xCF
                && bytes[2] == (byte) 0x11 && bytes[3] == (byte) 0xE0
                && bytes[4] == (byte) 0xA1 && bytes[5] == (byte) 0xB1
                && bytes[6] == (byte) 0x1A && bytes[7] == (byte) 0xE1;
    }

    private boolean hasImageSignature(String contentType, byte[] bytes) {
        switch (contentType) {
            case "image/png":
                return bytes.length >= 8
                        && bytes[0] == (byte) 0x89 && bytes[1] == (byte) 0x50
                        && bytes[2] == (byte) 0x4E && bytes[3] == (byte) 0x47
                        && bytes[4] == (byte) 0x0D && bytes[5] == (byte) 0x0A
                        && bytes[6] == (byte) 0x1A && bytes[7] == (byte) 0x0A;
            case "image/jpeg":
                return bytes.length >= 3
                        && bytes[0] == (byte) 0xFF && bytes[1] == (byte) 0xD8 && bytes[2] == (byte) 0xFF;
            case "image/webp":
                return bytes.length >= 12
                        && bytes[0] == 'R' && bytes[1] == 'I' && bytes[2] == 'F' && bytes[3] == 'F'
                        && bytes[8] == 'W' && bytes[9] == 'E' && bytes[10] == 'B' && bytes[11] == 'P';
            default:
                return false;
        }
    }

    private String metaJson(String source, long userId, String sourcePath, ContextFileType type) {
        Map<String, Object> meta = new LinkedHashMap<>();
        meta.put("source", source);
        meta.put("uploaderId", userId);
        meta.put("contentType", type.contentType());
        meta.put("contextKind", type.contextKind().name());
        if (sourcePath != null && !sourcePath.isBlank()) {
            meta.put("sourcePath", sourcePath);
        }
        return JSON.toJSONString(meta);
    }

    private void recordAudit(long workspaceId, long userId, ArtifactOwnerRef owner, Long artifactId,
                             String name, Long size, String action, String source) {
        AuditLogRecord record = new AuditLogRecord();
        record.setTenantId(workspaceId);
        record.setActorId(userId);
        boolean scheduledTask = owner.sourceType() == ExecutionSourceType.SCHEDULED_TASK;
        record.setActorType(scheduledTask ? "HUMAN" : "USER");
        record.setModule("ARTIFACT");
        record.setAction(action);
        record.setTargetType(scheduledTask ? "SCHEDULED_TASK" : "workitem");
        record.setTargetId(owner.sourceId());
        record.setTriggerType("EVENT");
        record.setTriggerSource(source == null ? "WEB" : source);
        record.setEventType("requirement_document");
        record.detail("artifactId", artifactId)
                .detail("name", name)
                .detail("size", size)
                .detail("sourceType", owner.sourceType().name())
                .detail("sourceId", owner.sourceId())
                .detail("source", source);
        auditLogService.record(record);
    }

    private ArtifactVO toVO(ArtifactDO artifact) {
        ArtifactVO vo = new ArtifactVO();
        vo.setId(artifact.getId());
        vo.setWorkitemId(artifact.getWorkitemId());
        vo.setDispatchId(artifact.getDispatchId());
        vo.setName(artifact.getName());
        vo.setType(artifact.getType());
        vo.setSize(artifact.getSize());
        vo.setGmtCreate(artifact.getGmtCreate());
        return vo;
    }

    private record Candidate(String filename, Path tempFile, long size, String sourcePath, ContextFileType type) { }
}
