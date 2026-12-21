package com.aliyun.autowonder.aiusage;

import com.aliyun.autowonder.json.JSON;
import com.aliyun.autowonder.json.JSONArray;
import com.aliyun.autowonder.json.JSONObject;
import com.aliyun.autowonder.aiusage.dto.DispatchAiUsageBackfillResult;
import com.aliyun.autowonder.aiusage.dto.TaskUsageReportRequest;
import com.aliyun.autowonder.artifact.ArtifactDO;
import com.aliyun.autowonder.artifact.ArtifactDao;
import com.aliyun.autowonder.dispatch.DispatchDO;
import com.aliyun.autowonder.dispatch.DispatchDao;
import com.aliyun.autowonder.storage.ObjectStorage;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.Date;
import java.util.List;

@Service
public class DispatchAiUsageService {

    private static final Logger log = LoggerFactory.getLogger(DispatchAiUsageService.class);
    private static final String USAGE_ARTIFACT_LOGICAL_PATH = "observability/usage.json";
    private static final int BACKFILL_BATCH_SIZE = 200;

    @org.springframework.beans.factory.annotation.Autowired private com.aliyun.autowonder.dispatch.ManagedWriteGuard managedWrites;
    @org.springframework.beans.factory.annotation.Autowired private com.aliyun.autowonder.dispatch.ExecutionFenceVerifier executionFences;
    public int recordManagedNativeTaskUsage(com.aliyun.autowonder.dispatch.ExecutionWorkerAuthFilter.WorkerPrincipal worker,
            long dispatch, String capsule, List<com.aliyun.autowonder.runtimeinstance.RuntimeWorkerLifecycleService.PendingNativeUsage> scopes,
            List<TaskUsageReportRequest.TaskUsageEntry> entries) {
        if (entries == null || entries.isEmpty() || entries.size() > DaemonTaskUsageController.MAX_USAGE_ENTRIES)
            throw new SecurityException("native usage entries required");
        var groups = new java.util.HashSet<List<String>>();
        for (var entry : entries) {
            if (entry == null || !("qoder".equals(entry.getProvider()) || "qodercn".equals(entry.getProvider()))
                    || entry.getModel() == null || entry.getModel().isBlank() || entry.getModel().length() > 128
                    || entry.getStepId() != null && entry.getStepId().length() > 64
                    || entry.getCredits() == null || !Double.isFinite(entry.getCredits()) || entry.getCredits() < 0
                    || nonzero(entry.getInputTokens()) || nonzero(entry.getOutputTokens()) || nonzero(entry.getCacheReadTokens())
                    || nonzero(entry.getCacheWriteTokens()) || nonzero(entry.getReasoningTokens()))
                throw new SecurityException("invalid native usage entry");
            if (!groups.add(List.of(entry.getProvider(), normalize(entry.getModel()), entry.getStepId() == null ? "" : entry.getStepId())))
                throw new SecurityException("duplicate native usage group");
        }
        int[] recorded = {0};
        executionFences.executeNativeUsageReceipt(worker, capsule, dispatch, scopes, () -> {
            var current = dispatchDao.findByIdForUpdate(worker.tenantId(), dispatch);
            if (current == null || !java.util.Objects.equals(current.getTenantId(), worker.tenantId())
                    || !java.util.Objects.equals(current.getExecutorId(), worker.executorId()))
                throw new SecurityException("native usage dispatch unavailable");
            recorded[0] = persistEntriesCommitted(current, null, entries, new Date());
        });
        return recorded[0];
    }
    private static boolean nonzero(Long value) { return value != null && value != 0; }
    public int recordManagedTaskUsage(com.aliyun.autowonder.dispatch.ExecutionWorkerAuthFilter.WorkerPrincipal worker,long dispatch,String capsule,List<TaskUsageReportRequest.TaskUsageEntry> entries) {
        int[] recorded = {0};
        executionFences.executeLifecycleReceipt(worker,capsule,dispatch,()->{
            DispatchDO current=dispatchDao.findByIdForUpdate(worker.tenantId(),dispatch);
            if(entries!=null && !entries.isEmpty()) recorded[0] = persistEntriesCommitted(current,null,entries,new Date());
        });
        return recorded[0];
    }
    private final DispatchAiUsageDao usageDao;
    private final DispatchDao dispatchDao;
    private final ArtifactDao artifactDao;
    private final ObjectStorage storage;

    public DispatchAiUsageService(DispatchAiUsageDao usageDao, DispatchDao dispatchDao,
                                  ArtifactDao artifactDao, ObjectStorage storage) {
        this.usageDao = usageDao;
        this.dispatchDao = dispatchDao;
        this.artifactDao = artifactDao;
        this.storage = storage;
    }

    public int recordUsage(long tenantId, long dispatchId, List<TaskUsageReportRequest.TaskUsageEntry> entries) {
        if (entries == null || entries.isEmpty()) {
            return 0;
        }
        DispatchDO dispatch = dispatchDao.findById(dispatchId);
        if (dispatch == null || dispatch.getTenantId() == null || dispatch.getTenantId() != tenantId) {
            log.warn("usage report skipped dispatchId={} tenantId={} reason=dispatch_not_found", dispatchId, tenantId);
            return 0;
        }
        return persistEntries(dispatch, null, entries, new Date());
    }

    public void ingestArtifact(long tenantId, long workitemId, long dispatchId, Long artifactId,
                               String artifactName, String ossRef, byte[] content) {
        ingestArtifact(tenantId,workitemId,dispatchId,artifactId,artifactName,ossRef,content,false);
    }
    public void ingestCompletionArtifact(long tenant,long owner,long dispatch,Long artifact,String name,String ref,byte[] bytes,long agent,
            com.aliyun.autowonder.dispatch.ExecutionFenceVerifier.PublicationPermit permit) {
        if(!isUsageArtifact(name))return;
        permit.requireFile(com.aliyun.autowonder.dispatch.ExecutionFenceVerifier.PublicationEffect.USAGE,tenant,dispatch,agent,name,bytes);
        ingestArtifact(tenant,owner,dispatch,artifact,name,ref,bytes,true);
    }
    private void ingestArtifact(long tenantId,long workitemId,long dispatchId,Long artifactId,String artifactName,String ossRef,byte[] content,boolean completionReceipt) {
        if (!isUsageArtifact(artifactName)) {
            return;
        }
        try {
            byte[] bytes = content != null ? content : storage.get(ossRef);
            if (bytes == null) {
                log.warn("usage artifact ingest skipped artifactId={} ossRef={} workitemId={} dispatchId={} reason=empty_content",
                        artifactId, ossRef, workitemId, dispatchId);
                return;
            }
            List<TaskUsageReportRequest.TaskUsageEntry> entries = parseUsageEntries(bytes);
            if (entries.isEmpty()) {
                log.warn("usage artifact ingest skipped artifactId={} ossRef={} workitemId={} dispatchId={} reason=no_entries",
                        artifactId, ossRef, workitemId, dispatchId);
                return;
            }
            DispatchDO dispatch = dispatchDao.findById(dispatchId);
            if (dispatch == null || dispatch.getTenantId() == null || dispatch.getTenantId() != tenantId) {
                log.warn("usage artifact ingest skipped artifactId={} ossRef={} workitemId={} dispatchId={} reason=dispatch_not_found",
                        artifactId, ossRef, workitemId, dispatchId);
                return;
            }
            if(completionReceipt)persistEntriesCommitted(dispatch,artifactId,entries,new Date());
            else persistEntries(dispatch, artifactId, entries, new Date());
        } catch (RuntimeException ex) {
            log.warn("usage artifact ingest failed artifactId={} ossRef={} workitemId={} dispatchId={}",
                    artifactId, ossRef, workitemId, dispatchId, ex);
        }
    }

    public DispatchAiUsageBackfillResult backfillUsageArtifacts(long tenantId) {
        DispatchAiUsageBackfillResult result = new DispatchAiUsageBackfillResult();
        int offset = 0;
        while (true) {
            List<ArtifactDO> artifacts = artifactDao.listUsageArtifacts(tenantId, USAGE_ARTIFACT_LOGICAL_PATH, offset, BACKFILL_BATCH_SIZE);
            if (artifacts == null || artifacts.isEmpty()) {
                break;
            }
            for (ArtifactDO artifact : artifacts) {
                result.scanned();
                if (artifact.getSize() != null && artifact.getSize() > (50L << 20)) {
                    result.skipped();
                    continue;
                }
                try {
                    byte[] bytes = storage.get(artifact.getOssRef());
                    if (bytes == null || artifact.getDispatchId() == null || artifact.getWorkitemId() == null) {
                        result.skipped();
                        continue;
                    }
                    List<TaskUsageReportRequest.TaskUsageEntry> entries = parseUsageEntries(bytes);
                    if (entries.isEmpty()) {
                        result.skipped();
                        continue;
                    }
                    DispatchDO dispatch = dispatchDao.findById(artifact.getDispatchId());
                    if (dispatch == null || dispatch.getTenantId() == null || dispatch.getTenantId() != tenantId) {
                        result.skipped();
                        continue;
                    }
                    persistEntries(dispatch, artifact.getId(), entries, artifact.getGmtCreate() != null ? artifact.getGmtCreate() : new Date());
                    result.succeeded();
                } catch (RuntimeException ex) {
                    result.failed();
                    log.warn("usage artifact backfill failed artifactId={} ossRef={} workitemId={} dispatchId={}",
                            artifact.getId(), artifact.getOssRef(), artifact.getWorkitemId(), artifact.getDispatchId(), ex);
                }
            }
            if (artifacts.size() < BACKFILL_BATCH_SIZE) {
                break;
            }
            offset += BACKFILL_BATCH_SIZE;
        }
        log.info("usage artifact backfill finished tenantId={} scanned={} succeeded={} skipped={} failed={}",
                tenantId, result.getScanned(), result.getSucceeded(), result.getSkipped(), result.getFailed());
        return result;
    }

    private int persistEntries(DispatchDO dispatch, Long artifactId,
                                List<TaskUsageReportRequest.TaskUsageEntry> entries, Date usageAt) {
        if(managedWrites!=null && managedWrites.hasContext()) {
            return managedWrites.commit(dispatch.getTenantId(),()->persistEntriesCommitted(dispatch,artifactId,entries,usageAt));
        }
        return persistEntriesCommitted(dispatch,artifactId,entries,usageAt);
    }
    private int persistEntriesCommitted(DispatchDO dispatch,Long artifactId,List<TaskUsageReportRequest.TaskUsageEntry> entries,Date usageAt) {
        for (TaskUsageReportRequest.TaskUsageEntry entry : entries) {
            String provider = normalize(entry.getProvider());
            String model = normalize(entry.getModel());
            long inputTokens = nonNegative(entry.getInputTokens());
            long outputTokens = nonNegative(entry.getOutputTokens());
            long cacheReadTokens = nonNegative(entry.getCacheReadTokens());
            long cacheWriteTokens = nonNegative(entry.getCacheWriteTokens());
            long reasoningTokens = nonNegative(entry.getReasoningTokens());
            long totalTokens = inputTokens + outputTokens + cacheReadTokens + cacheWriteTokens + reasoningTokens;
            java.math.BigDecimal credits = entry.getCredits() != null
                    ? java.math.BigDecimal.valueOf(entry.getCredits()) : null;

            DispatchAiUsageDO usage = new DispatchAiUsageDO();
            usage.setTenantId(dispatch.getTenantId());
            usage.setWorkitemId(dispatch.getWorkitemId());
            usage.setDispatchId(dispatch.getId());
            usage.setAgentId(dispatch.getAgentId());
            usage.setExecutorId(dispatch.getExecutorId());
            usage.setArtifactId(artifactId);
            usage.setProvider(provider);
            usage.setModel(model);
            usage.setStepId(entry.getStepId() != null ? entry.getStepId() : "");
            usage.setInputTokens(inputTokens);
            usage.setOutputTokens(outputTokens);
            usage.setCacheReadTokens(cacheReadTokens);
            usage.setCacheWriteTokens(cacheWriteTokens);
            usage.setReasoningTokens(reasoningTokens);
            usage.setCredits(credits);
            usage.setTotalTokens(totalTokens);
            usage.setRawJson(JSON.toJSONString(entry));
            usage.setUsageAt(usageAt);
            usageDao.upsert(usage);
            log.info("dispatch usage recorded tenantId={} workitemId={} dispatchId={} provider={} model={} totalTokens={}",
                    dispatch.getTenantId(), dispatch.getWorkitemId(), dispatch.getId(), provider, model, totalTokens);
        }
        return entries.size();
    }

    private List<TaskUsageReportRequest.TaskUsageEntry> parseUsageEntries(byte[] bytes) {
        String text = new String(bytes, StandardCharsets.UTF_8);
        Object parsed = JSON.parse(text);
        JSONArray usageArray;
        if (parsed instanceof JSONArray) {
            usageArray = (JSONArray) parsed;
        } else if (parsed instanceof JSONObject) {
            usageArray = ((JSONObject) parsed).getJSONArray("usage");
        } else {
            return Collections.emptyList();
        }
        if (usageArray == null || usageArray.isEmpty()) {
            return Collections.emptyList();
        }
        return usageArray.toJavaList(TaskUsageReportRequest.TaskUsageEntry.class);
    }

    public static boolean isUsageArtifact(String name) {
        if (name == null) {
            return false;
        }
        String normalized = name.replace('\\', '/');
        return normalized.equals(USAGE_ARTIFACT_LOGICAL_PATH)
                || normalized.endsWith("/" + USAGE_ARTIFACT_LOGICAL_PATH);
    }

    private String normalize(String value) {
        return value == null || value.isBlank() ? "unknown" : value.trim();
    }

    private long nonNegative(Long value) {
        return value == null || value < 0 ? 0 : value;
    }
}
