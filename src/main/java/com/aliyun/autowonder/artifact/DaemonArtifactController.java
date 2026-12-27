package com.aliyun.autowonder.artifact;

import com.aliyun.autowonder.json.JSON;
import com.aliyun.autowonder.json.JSONArray;
import com.aliyun.autowonder.json.JSONObject;
import com.aliyun.autowonder.audit.AuditLogRecord;
import com.aliyun.autowonder.audit.AuditLogService;
import com.aliyun.autowonder.debuglog.DebugLogService;
import com.aliyun.autowonder.dispatch.ExecutionSourceType;
import com.aliyun.autowonder.scheduledtask.ScheduledTaskRunDao;
import com.aliyun.autowonder.scheduledtask.ScheduledTaskNotificationService;
import com.aliyun.autowonder.aiusage.DispatchAiUsageService;
import com.aliyun.autowonder.artifact.dto.ReportArtifactRequest;
import com.aliyun.autowonder.evolution.EvolutionDeltaIngestionLiteService;
import com.aliyun.autowonder.evolution.EvolutionMode;
import com.aliyun.autowonder.evolution.EvolutionModeResolverLiteService;
import com.aliyun.autowonder.memory.MemorySedimentationService;
import com.aliyun.autowonder.storage.ObjectStorage;
import com.aliyun.autowonder.storage.OssProperties;
import com.aliyun.autowonder.storage.StoredObject;
import com.aliyun.autowonder.scheduledtask.compat.ScheduledTaskCapabilityGuard;
import org.springframework.beans.factory.annotation.Autowired;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.HexFormat;
import java.security.MessageDigest;

@RestController
@RequestMapping("/api/daemon")
public class DaemonArtifactController {

    private static final Logger log = LoggerFactory.getLogger(DaemonArtifactController.class);
    private static final int MAX_FILES_PER_UPLOAD = 200;
    private static final long MAX_SINGLE_FILE_BYTES = 50 * 1024 * 1024; // 50 MB

    private final DaemonUploadAuthenticator authenticator;
    private final ObjectStorage storage;
    private final ArtifactService artifactService;
    private final MemorySedimentationService memorySedimentation;
    private final EvolutionDeltaIngestionLiteService evolutionDeltaIngestion;
    private final EvolutionModeResolverLiteService evolutionModeResolver;
    private final AuditLogService auditLogService;
    private final DispatchAiUsageService usageService;
    private final String artifactBucket;
    private ScheduledTaskCapabilityGuard capabilityGuard;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private ScheduledTaskRunDao scheduledTaskRunDao;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private ScheduledTaskNotificationService scheduledTaskNotificationService;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private DebugLogService debugLogService;
    @Autowired
    private com.aliyun.autowonder.dispatch.DispatchResultStore resultStore;

    @Autowired private com.aliyun.autowonder.dispatch.ExecutionFenceVerifier executionFences;

    @Autowired
    public DaemonArtifactController(DaemonUploadAuthenticator authenticator,
                                    ObjectStorage storage,
                                    ArtifactService artifactService,
                                    MemorySedimentationService memorySedimentation,
                                    EvolutionDeltaIngestionLiteService evolutionDeltaIngestion,
                                    EvolutionModeResolverLiteService evolutionModeResolver,
                                    AuditLogService auditLogService,
                                    DispatchAiUsageService usageService,
                                    OssProperties ossProperties,
                                    ScheduledTaskCapabilityGuard capabilityGuard) {
        this(authenticator, storage, artifactService, memorySedimentation, evolutionDeltaIngestion,
                evolutionModeResolver, auditLogService, usageService, ossProperties);
        this.capabilityGuard = capabilityGuard;
    }

    DaemonArtifactController(DaemonUploadAuthenticator authenticator,
                                    ObjectStorage storage,
                                    ArtifactService artifactService,
                                    MemorySedimentationService memorySedimentation,
                                    EvolutionDeltaIngestionLiteService evolutionDeltaIngestion,
                                    EvolutionModeResolverLiteService evolutionModeResolver,
                                    AuditLogService auditLogService,
                                    DispatchAiUsageService usageService,
                                    OssProperties ossProperties) {
        this.authenticator = authenticator;
        this.storage = storage;
        this.artifactService = artifactService;
        this.memorySedimentation = memorySedimentation;
        this.evolutionDeltaIngestion = evolutionDeltaIngestion;
        this.evolutionModeResolver = evolutionModeResolver;
        this.auditLogService = auditLogService;
        this.usageService = usageService;
        this.artifactBucket = ossProperties.resolveArtifactBucket();
    }

    @RequestMapping(value = "/dispatches/{dispatchId}/artifacts", method = RequestMethod.OPTIONS)
    public ResponseEntity<?> logArchiveCapability(@PathVariable long dispatchId, @RequestParam("token") String token) {
        if (!authenticator.authenticate(dispatchId, token).isSuccess() || authenticator.isMutationFenced(dispatchId)) {
            return ResponseEntity.status(401).build();
        }
        return ResponseEntity.ok().header("X-AutoWonder-Log-Archive", "1")
                .header("X-AutoWonder-Log-Archive-Max-Decoded-Bytes", Long.toString(LogArchiveUpload.maxDecodedBytes(storage)))
                .build();
    }

    @PostMapping("/dispatches/{dispatchId}/artifacts")
    public ResponseEntity<?> upload(
            @PathVariable long dispatchId,
            @RequestParam("token") String token,
            @RequestParam(value = "idempotencyKey", required = false) String idempotencyKey,
            @RequestParam(value = "filesMetadata", required = false) String filesMetadata,
            @RequestParam("files") MultipartFile[] files) throws Exception {

        try {return uploadInternal(dispatchId, token, idempotencyKey, filesMetadata, files, false);}
        catch(SecurityException denied) {return ResponseEntity.status(403).build();}
    }

    /** Diagnostics remain readable after failure/cancellation; this endpoint cannot publish business outputs. */
    @PostMapping("/dispatches/{dispatchId}/diagnostics")
    public ResponseEntity<?> uploadDiagnostics(@PathVariable long dispatchId, @RequestParam("token") String token,
            @RequestParam(value = "idempotencyKey", required = false) String idempotencyKey,
            @RequestParam(value = "filesMetadata", required = false) String filesMetadata,
            @RequestParam("files") MultipartFile[] files) throws Exception {
        return uploadInternal(dispatchId, token, idempotencyKey, filesMetadata, files, true);
    }

    private ResponseEntity<?> uploadInternal(long dispatchId, String token, String idempotencyKey,
            String filesMetadata, MultipartFile[] files, boolean diagnosticsOnly) throws Exception {
        log.info("artifact upload request dispatchId={} fileCount={}", dispatchId, files.length);
        DaemonUploadAuthenticator.AuthResult auth = authenticator.authenticate(dispatchId, token);
        if (!auth.isSuccess() || (!diagnosticsOnly && authenticator.isMutationFenced(dispatchId))) {
            log.info("artifact upload auth failed dispatchId={}", dispatchId);
            return ResponseEntity.status(401).build();
        }
        if (auth.getSourceType() == ExecutionSourceType.SCHEDULED_TASK_RUN) {
            capabilityGuard.requireAvailable("daemon");
        }
        EvolutionMode evolutionMode = diagnosticsOnly ? EvolutionMode.MANUAL
                : evolutionModeResolver.resolve(auth.getTenantId(), auth.getAgentId());

        javax.servlet.http.HttpServletRequest request=org.springframework.web.context.request.RequestContextHolder.getRequestAttributes() instanceof org.springframework.web.context.request.ServletRequestAttributes attributes ? attributes.getRequest() : null;
        String purpose=request==null?null:request.getParameter("purpose");
        boolean completion="COMPLETION".equals(purpose);
        String capsule=request==null?null:request.getParameter("resultOriginCapsule");
        String resultId=request==null?null:request.getParameter("resultId");
        String transition=request==null?null:request.getHeader("X-Autowonder-Worker-Transition");
        boolean ordinaryCompletedUpload = !diagnosticsOnly && !completion && auth.completedManagedDispatch();
        if ((purpose != null && !completion && !ordinaryCompletedUpload)
                || (ordinaryCompletedUpload && (capsule != null || resultId != null || transition != null))
                || (completion && (diagnosticsOnly || auth.getManagedPrincipal() == null || executionFences == null
                    || !com.aliyun.autowonder.dispatch.DispatchResultCoordinator.validResultId(resultId))))
            throw new SecurityException("invalid completion publication");

        if (ordinaryCompletedUpload) {
            try (var owner = authenticator.completedArtifactScope(dispatchId, auth)) {
                return uploadFiles(dispatchId, token, idempotencyKey, filesMetadata, files, false, auth,
                        evolutionMode, false, null, null, null);
            }
        }
        return uploadFiles(dispatchId, token, idempotencyKey, filesMetadata, files, diagnosticsOnly, auth,
                evolutionMode, completion, capsule, resultId, transition);
    }

    private ResponseEntity<?> uploadFiles(long dispatchId, String token, String idempotencyKey, String filesMetadata,
            MultipartFile[] files, boolean diagnosticsOnly, DaemonUploadAuthenticator.AuthResult auth,
            EvolutionMode evolutionMode, boolean completion, String capsule, String resultId, String transition) throws Exception {
        JSONArray metadata = null;
        if (filesMetadata != null && !filesMetadata.isBlank()) {
            try {
                metadata = JSON.parseArray(filesMetadata);
            } catch (Exception e) {
                log.warn("invalid filesMetadata JSON for dispatchId={}", dispatchId);
            }
        }

        if (files.length > MAX_FILES_PER_UPLOAD) {
            return ResponseEntity.badRequest().body(Map.of("error", "too many files"));
        }

        var publications=new ArrayList<com.aliyun.autowonder.runtimeinstance.RuntimeWorkerLifecycleService.PendingCompletionPublication>();
        if(completion) {
            if(metadata==null || metadata.size()!=files.length)throw new SecurityException("completion metadata required");
            // Validate the entire actual batch before any object, sidecar, or relay side effect.
            for(int index=0;index<files.length;index++) {
                String path=sanitizePath(resolveFilePath(metadata,index,files[index].getOriginalFilename()));
                if(path==null || files[index].getSize()>MAX_SINGLE_FILE_BYTES || isDebugLog(logicalPath(path)))throw new SecurityException("unsupported completion file");
                var publication=completionPublication(capsule,resultId,path,idempotencyKey,metadataEntry(metadata,index),files[index].getBytes());
                executionFences.preflightPublicationReceipt(auth.getManagedPrincipal(),capsule,dispatchId,transition,publication);
                publications.add(publication);
            }
        }

        String ownerSegment = auth.getSourceType() == ExecutionSourceType.SCHEDULED_TASK_RUN
                ? "scheduled-task-run" : "workitem";
        String prefix = "t/" + auth.getTenantId() + "/" + ownerSegment + "/" + auth.getWorkitemId()
                + "/dispatch/" + dispatchId + "/";
        List<Map<String, Object>> fileReceipts = new ArrayList<>(files.length);

        for (int i = 0; i < files.length; i++) {
            String requestedPath = resolveFilePath(metadata, i, files[i].getOriginalFilename());
            String path = sanitizePath(requestedPath);
            if (path == null) {
                log.warn("rejected unsafe file path in dispatch={} index={}", dispatchId, i);
                fileReceipts.add(rejectedFile(i, requestedPath, files[i].getSize(), "INVALID_PATH", null));
                continue;
            }
            if (files[i].getSize() > MAX_SINGLE_FILE_BYTES) {
                log.warn("rejected oversized file dispatch={} path={} size={}", dispatchId, path, files[i].getSize());
                fileReceipts.add(rejectedFile(i, path, files[i].getSize(), "FILE_TOO_LARGE", MAX_SINGLE_FILE_BYTES));
                continue;
            }
            String diagnosticPath = logicalPath(path);
            if (diagnosticsOnly && (!diagnosticPath.matches(
                    "observability/runtime/hooks/receipts/[a-f0-9]{64}\\.json") || files[i].getSize() > 32L * 1024 * 1024)) {
                fileReceipts.add(rejectedFile(i, path, files[i].getSize(), "INVALID_DIAGNOSTIC", null));
                continue;
            }
            byte[] bytes = files[i].getBytes();
            if(completion && !publications.get(i).equals(completionPublication(capsule,resultId,path,idempotencyKey,metadataEntry(metadata,i),bytes)))throw new SecurityException("completion file changed");
            if (diagnosticsOnly) {
                String digest = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
                if (!diagnosticPath.endsWith("/" + digest + ".json")) {
                    fileReceipts.add(rejectedFile(i, path, files[i].getSize(), "DIAGNOSTIC_DIGEST_MISMATCH", null));
                    continue;
                }
            }

            // Daemon uploads under the artifact root (e.g. artifacts/output/<typed-dir>/...);
            // typed-dir classification and memory ingest match on the logical path.
            String logical = logicalPath(path);
            JSONObject fileMetadata = metadataEntry(metadata, i);
            boolean logArchive = fileMetadata != null && Boolean.TRUE.equals(fileMetadata.getBoolean("logArchive"));
            // Archive v1 identities and part references always use canonical paths.
            if (logArchive && (diagnosticsOnly || !path.equals(logical) || !path.startsWith("observability/"))) {
                fileReceipts.add(rejectedFile(i, path, files[i].getSize(), "LOG_ARCHIVE_INVALID", null));
                continue;
            }
            boolean traceArchive = "observability/trace.json".equals(logical) || logical.endsWith("/observability/trace.json");
            boolean debugLogFile = isDebugLog(logical);
            // Publication names remain canonical, while receipts identify bytes
            // that later uploads to the same name must never overwrite.
            String storageKey = prefix + "objects/sha256/"
                    + HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)) + "/" + path;
            DebugLogService.RelayTarget relayTarget = null;
            if (debugLogFile) {
                try {
                    relayTarget = debugLogService == null ? null
                            : debugLogService.relayTarget(auth.getTenantId(), dispatchId);
                } catch (RuntimeException relayLookupFailure) {
                    // best-effort：前置判定异常视同不接受，只 REJECT 该文件，不拖垮同批其他产物
                    log.warn("debug log relay lookup failed dispatchId={} path={}", dispatchId, path,
                            relayLookupFailure);
                    relayTarget = null;
                }
                if (relayTarget == null) {
                    log.warn("rejected debug log relay dispatch={} path={}", dispatchId, path);
                    fileReceipts.add(rejectedFile(i, path, files[i].getSize(),
                            "DEBUG_LOG_DISABLED", null));
                    continue;
                }
                // key 重排：中转产物与直传签发落在完全相同的 canonical objectKey（设计文档 §4.6）
                storageKey = relayTarget.objectKey();
            }
            StoredObject so;
            LogArchiveUpload.VerifiedArchive verifiedArchive = null;
            try {
                if(debugLogFile && debugLogService.managedUpload()) {
                    String ref=debugLogService.prepareManagedRelay(auth.getTenantId(),bytes);
                    so=new StoredObject(ref,HexFormat.of().formatHex(MessageDigest.getInstance("MD5").digest(bytes)),bytes.length);
                } else if (completion && logArchive) {
                    verifiedArchive = LogArchiveUpload.storeCompletion(storage, artifactBucket, auth.getTenantId(), dispatchId,
                            new ArtifactOwnerRef(auth.getSourceType(), auth.getWorkitemId()), path, bytes);
                    so = verifiedArchive.object();
                } else so = logArchive ? LogArchiveUpload.store(storage, artifactBucket, prefix, path, bytes)
                        : storage.put(artifactBucket, storageKey, bytes);
            } catch (LogArchiveUpload.SizeLimitException oversizedArchive) {
                fileReceipts.add(rejectedFile(i, path, files[i].getSize(), "LOG_ARCHIVE_TOO_LARGE", oversizedArchive.maximum));
                continue;
            } catch (LogArchiveUpload.MissingPartException missingPart) {
                fileReceipts.add(rejectedFile(i, path, files[i].getSize(), "LOG_ARCHIVE_PART_MISSING", null));
                continue;
            } catch (IllegalArgumentException invalidArchive) {
                if (!logArchive) throw invalidArchive;
                fileReceipts.add(rejectedFile(i, path, files[i].getSize(), "LOG_ARCHIVE_INVALID", null));
                continue;
            } catch (java.io.IOException missingArchivePart) {
                log.warn("log archive assembly deferred dispatchId={} path={}", dispatchId, path, missingArchivePart);
                return ResponseEntity.status(503).body(Map.of("error", com.aliyun.autowonder.common.i18n.SystemMessages.render(
                        "artifact.log_archive.unavailable", new Object[0], "log archive is temporarily unavailable")));
            } catch (RuntimeException uploadFailure) {
                log.error("artifact upload unavailable dispatchId={}", dispatchId, uploadFailure);
                return ResponseEntity.status(503).body(Map.of("error", "artifact upload temporarily unavailable"));
            }
            String artifactType = isTelemetry(logical) ? "TELEMETRY" : classify(logical);
            log.info("artifact uploaded dispatchId={} path={} type={} size={}", dispatchId, path, artifactType, files[i].getSize());
            ReportArtifactRequest req = new ReportArtifactRequest();
            req.setWorkitemId(auth.getWorkitemId());
            req.setDispatchId(dispatchId);
            req.setName(path);
            req.setType(artifactType);
            req.setOssRef(so.getOssRef());
            req.setSize(so.getSize());
            if (traceArchive && !completion) {
                req.setMetaJson(new JSONObject().fluentPut("runtimeArchiveIdentity", auth.getRuntimeArchiveIdentity()).toJSONString());
            }
            if(completion) {
                final String acceptedPath=path;
                final LogArchiveUpload.VerifiedArchive decoded = verifiedArchive;
                executionFences.executePublicationReceipt(auth.getManagedPrincipal(),capsule,dispatchId,transition,publications.get(i),so.getOssRef(),artifactType,wirePermit->{
                    var permit = decoded == null ? wirePermit : wirePermit.decodedArchive(decoded);
                    var owner = new ArtifactOwnerRef(auth.getSourceType(),auth.getWorkitemId());
                    Long artifactId;
                    if (traceArchive) {
                        // executePublicationReceipt already holds this exact dispatch's lock through commit.
                        var current = authenticator.authenticate(dispatchId, token);
                        if (!current.isSuccess() || authenticator.isMutationFenced(dispatchId)
                                || !java.util.Objects.equals(auth.getRuntimeArchiveIdentity(), current.getRuntimeArchiveIdentity()))
                            throw new SecurityException("stale completion trace executor");
                        artifactId = artifactService.recordCompletionTraceReceipt(req,auth.getTenantId(),owner,permit,current);
                    } else artifactId = artifactService.recordCompletionReceipt(req,auth.getTenantId(),owner,permit);
                    if(auth.getSourceType()==ExecutionSourceType.SCHEDULED_TASK_RUN && scheduledTaskNotificationService!=null)scheduledTaskNotificationService.artifact(auth.getTenantId(),auth.getWorkitemId());
                    byte[] usageBytes = decoded == null ? bytes : decoded.usageBytes();
                    usageService.ingestCompletionArtifact(auth.getTenantId(),auth.getWorkitemId(),dispatchId,artifactId,acceptedPath,so.getOssRef(),usageBytes,auth.getAgentId(),permit);
                    if(!isTelemetry(logical))recordArtifactAudit(auth,dispatchId,acceptedPath,classify(logical),so.getSize());
                    if(evolutionMode.acceptsRuntimeDelta() && "learning_delta/memory_delta.json".equals(logical))memorySedimentation.ingestCompletionReceipt(auth.getTenantId(),auth.getAgentId(),dispatchId,acceptedPath,bytes,permit);
                });
                if(evolutionMode.acceptsRuntimeDelta() && "learning_delta/evolution_delta.json".equals(logical)) {
                    // Preserve original per-leaf commits and best-effort candidate iteration, without
                    // allowing an optional parser/domain failure to roll back the published artifact.
                    try(var receipt=executionFences.evolutionReceipt(auth.getManagedPrincipal(),capsule,dispatchId,transition,publications.get(i),so.getOssRef(),artifactType)) {
                        try {evolutionDeltaIngestion.ingestCompletionReceipt(auth.getTenantId(),auth.getAgentId(),dispatchId,bytes,evolutionMode,acceptedPath,receipt);}
                        catch(SecurityException denied) {throw denied;}
                        catch(RuntimeException ingestFailure) {
                            log.warn("artifact evolution_delta ingestion skipped dispatchId={} agentId={}",dispatchId,auth.getAgentId(),ingestFailure);
                        }
                    }
                }
            } else {
                Long artifactId;
                if (traceArchive) {
                    artifactId = resultStore.transaction(() -> {
                        if (auth.getManagedPrincipal() != null) {
                            // Acquire the canonical Managed prefix before dispatch and the trace identity recheck.
                            authenticator.lockManagedArtifactOwner(auth);
                        }
                        resultStore.lockDispatch(auth.getTenantId(), dispatchId);
                        var current = authenticator.authenticate(dispatchId, token);
                        if (!current.isSuccess() || authenticator.isMutationFenced(dispatchId)
                                || !java.util.Objects.equals(auth.getRuntimeArchiveIdentity(), current.getRuntimeArchiveIdentity())) {
                            return null;
                        }
                        return artifactService.record(req, auth.getTenantId(),
                                new ArtifactOwnerRef(auth.getSourceType(), auth.getWorkitemId()));
                    });
                    if (artifactId == null) {
                        fileReceipts.add(rejectedFile(i, path, files[i].getSize(), "STALE_EXECUTOR", null));
                        continue;
                    }

                } else {
                    artifactId = auth.getSourceType() == ExecutionSourceType.WORKITEM
                            ? artifactService.record(req, auth.getTenantId())
                            : artifactService.record(req, auth.getTenantId(),
                            new ArtifactOwnerRef(auth.getSourceType(), auth.getWorkitemId()));
                }
                if (!diagnosticsOnly && auth.getSourceType() == ExecutionSourceType.SCHEDULED_TASK_RUN && scheduledTaskNotificationService != null) {
                    scheduledTaskNotificationService.artifact(auth.getTenantId(), auth.getWorkitemId());
                }
                if (!diagnosticsOnly) usageService.ingestArtifact(auth.getTenantId(), auth.getWorkitemId(), dispatchId, artifactId, path, so.getOssRef(), logArchive ? null : bytes);
                if (!isTelemetry(logical) && !debugLogFile) {
                    recordArtifactAudit(auth, dispatchId, path, classify(logical), so.getSize());
                }
            }
            Map<String, Object> accepted = new LinkedHashMap<>();
            accepted.put("index", i);
            accepted.put("path", path);
            accepted.put("status", "ACCEPTED");
            accepted.put("sizeBytes", files[i].getSize());
            accepted.put("ossRef", so.getOssRef());
            accepted.put("remoteRef", so.getOssRef());
            fileReceipts.add(accepted);
            if (debugLogFile) {
                try {
                    if(debugLogService.managedUpload()) debugLogService.recordManagedRelayUpload(auth.getTenantId(),dispatchId,relayTarget.objectKey(),relayTarget.runNo(),so.getSize(),metadataEntry(metadata,i),so.getOssRef());
                    else debugLogService.recordRelayUpload(auth.getTenantId(), dispatchId,
                            relayTarget.objectKey(), relayTarget.runNo(), so.getSize(),
                            metadataEntry(metadata, i));
                } catch (RuntimeException relayRecordFailure) {
                    // best-effort：登记失败不影响 ACCEPTED 回执，行由对账任务/TASK_RESULT 收尾
                    log.warn("debug log relay record failed dispatchId={} key={}",
                            dispatchId, storageKey, relayRecordFailure);
                }
            }

            if (!completion && evolutionMode.acceptsRuntimeDelta() && "learning_delta/memory_delta.json".equals(logical)) {
                log.info("artifact memory_delta ingested dispatchId={} agentId={}", dispatchId, auth.getAgentId());
                memorySedimentation.ingest(auth.getTenantId(), auth.getAgentId(), dispatchId, bytes);
            }
            if (!completion && evolutionMode.acceptsRuntimeDelta() && "learning_delta/evolution_delta.json".equals(logical)) {
                try {
                    evolutionDeltaIngestion.ingest(auth.getTenantId(), auth.getAgentId(), dispatchId, bytes, evolutionMode);
                    log.info("artifact evolution_delta ingested dispatchId={} agentId={}", dispatchId, auth.getAgentId());
                } catch (RuntimeException ex) {
                    log.warn("artifact evolution_delta ingestion skipped dispatchId={} agentId={}",
                            dispatchId, auth.getAgentId(), ex);
                }
            }
        }

        long acceptedCount = fileReceipts.stream().filter(f -> "ACCEPTED".equals(f.get("status"))).count();
        log.info("artifact upload receipt prepared dispatchId={} receiptCount={} acceptedCount={} rejectedCount={} bodyType=Map",
                dispatchId, fileReceipts.size(), acceptedCount, fileReceipts.size() - acceptedCount);
        return ResponseEntity.ok(Map.of("remoteRef", prefix, "files", fileReceipts));
    }

    private com.aliyun.autowonder.runtimeinstance.RuntimeWorkerLifecycleService.PendingCompletionPublication completionPublication(String capsule,String resultId,String path,String key,JSONObject metadata,byte[] bytes) throws Exception {
        String sha=HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        if(metadata==null || !path.equals(metadata.getString("path")) || !(sha.equals(metadata.getString("sha256")) || ("sha256:"+sha).equals(metadata.getString("sha256")))
                || metadata.getLong("sizeBytes")==null || metadata.getLong("sizeBytes")!=bytes.length)throw new SecurityException("completion file metadata mismatch");
        return new com.aliyun.autowonder.runtimeinstance.RuntimeWorkerLifecycleService.PendingCompletionPublication(
                capsule==null?null:com.aliyun.autowonder.dispatch.ManagedGenerationReceiptVerifier.sha(capsule),resultId,path,sha,
                com.aliyun.autowonder.runtimeinstance.ManagedProtocol.Decimal.of(bytes.length),key,
                com.aliyun.autowonder.dispatch.WorkerPendingPayloadDigest.publicationMetadataDigest(metadata));
    }

    private Map<String, Object> rejectedFile(int index, String path, long size, String code, Long maxBytes) {
        Map<String, Object> rejected = new LinkedHashMap<>();
        rejected.put("index", index);
        rejected.put("path", path == null ? "" : path);
        rejected.put("status", "REJECTED");
        rejected.put("code", code);
        rejected.put("sizeBytes", size);
        if (maxBytes != null) {
            rejected.put("maxBytes", maxBytes);
        }
        return rejected;
    }

    private void recordArtifactAudit(DaemonUploadAuthenticator.AuthResult auth, long dispatchId,
            String path, String type, long size) {
        AuditLogRecord record = new AuditLogRecord();
        record.setTenantId(auth.getTenantId());
        record.setActorId(auth.getAgentId());
        record.setActorType("AGENT");
        record.setModule("ARTIFACT");
        record.setAction("UPLOAD_ARTIFACT");
        record.setTargetType("dispatch");
        record.setTargetId(dispatchId);
        record.setTriggerType("EVENT");
        record.setTriggerSource("DAEMON_CALLBACK");
        record.setEventType("daemon.artifact");
        record.detail("workitemId", auth.getWorkitemId())
                .detail("sourceType", auth.getSourceType().name())
                .detail("path", path)
                .detail("type", type)
                .detail("size", size);
        if (auth.getSourceType() == ExecutionSourceType.SCHEDULED_TASK_RUN) {
            record.detail("runId", auth.getWorkitemId());
            var run = scheduledTaskRunDao == null ? null : scheduledTaskRunDao.findById(auth.getTenantId(), auth.getWorkitemId());
            if (run != null) record.detail("taskId", run.getScheduledTaskId());
        }
        auditLogService.record(record);
    }

    private String resolveFilePath(JSONArray metadata, int index, String fallback) {
        if (metadata != null && index < metadata.size()) {
            JSONObject entry = metadata.getJSONObject(index);
            if (entry != null) {
                String path = entry.getString("path");
                if (path != null && !path.isBlank()) {
                    return path;
                }
            }
        }
        return fallback != null ? fallback : "file_" + index;
    }

    static String sanitizePath(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        if (raw.contains("\0")) {
            return null;
        }
        String normalized = raw.replace('\\', '/');
        if (normalized.startsWith("/") || normalized.matches("^[A-Za-z]:/.*")
                || normalized.startsWith("..")) {
            return null;
        }
        if (normalized.contains("/../") || normalized.endsWith("/..")) {
            return null;
        }
        return normalized;
    }

    /**
     * Strips the daemon's artifact-root prefix so typed-dir classification and
     * memory ingest match on the logical path (e.g. learning_delta/memory_delta.json).
     * The daemon uploads every artifact under artifacts/output/; older/bare paths pass through.
     */
    static String logicalPath(String path) {
        if (path == null) {
            return null;
        }
        if (path.startsWith("artifacts/output/")) {
            return path.substring("artifacts/output/".length());
        }
        if (path.startsWith("output/")) {
            return path.substring("output/".length());
        }
        return path;
    }

    static String classify(String path) {
        return ArtifactClassification.classify(path);
    }

    static boolean isTelemetry(String logicalPath) {
        return logicalPath != null && (logicalPath.startsWith("observability/")
                || logicalPath.contains("/observability/"));
    }

    /** 中转 debug 文件固定为 debug/{roleCode}-{dispatchId}.log.gz（协议契约），只认 logical 前缀。 */
    static boolean isDebugLog(String logicalPath) {
        return logicalPath != null && logicalPath.startsWith("debug/");
    }

    private static JSONObject metadataEntry(JSONArray metadata, int index) {
        if (metadata == null || index >= metadata.size()) {
            return null;
        }
        return metadata.getJSONObject(index);
    }

}
