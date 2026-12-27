package com.aliyun.autowonder.dispatch;

import com.aliyun.autowonder.runtimeinstance.*;
import com.aliyun.autowonder.runtimeinstance.ManagedProtocol.*;
import com.fasterxml.jackson.databind.*;
import org.springframework.stereotype.Component;
import java.util.*;
import java.nio.charset.StandardCharsets;

/** Exact compressed pending receipts across accepted same-binding generations. Never R8 or action authority. */
@Component
public final class ManagedGenerationReceiptVerifier {
    public static final String HEADER="X-Autowonder-Worker-Transition";
    public record Transition(WorkerSnapshot source,WorkerSnapshot candidate,JsonNode receipt) {}
    private static final ObjectMapper JSON=new ObjectMapper().setSerializationInclusion(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL);
    private final RuntimeInstanceOperationDao operations;
    public ManagedGenerationReceiptVerifier(RuntimeInstanceOperationDao operations) {this.operations=operations;}
    public boolean verify(ExecutionWorkerAuthFilter.WorkerPrincipal worker,ManagedResultOrigin origin,String reference,String capsule) {
        return retained(worker,origin,reference,capsule)!=null;
    }
    public boolean verifyResult(ExecutionWorkerAuthFilter.WorkerPrincipal worker,ManagedResultOrigin origin,String reference,
            ManagedResultAuthorizationService.ResultIdentity result,String transportPayloadDigest) {
        var transition=retained(worker,origin,reference,result.resultOriginCapsule());if(transition==null)return false;
        for(var item:transition.receipt().path("retainedResults"))
            if(item.path("fence").equals(JSON.valueToTree(origin.fence())) && item.path("resultOriginSha256").asText().equals(sha(result.resultOriginCapsule()))
                    && item.path("resultId").asText().equals(result.resultId()) && item.path("transportPayloadDigest").asText().equals(transportPayloadDigest))return true;
        return false;
    }
    public boolean verifyConversation(ExecutionWorkerAuthFilter.WorkerPrincipal worker,ManagedResultOrigin origin,String reference,String capsule,Map<String,?> frame) {
        var transition=retained(worker,origin,reference,capsule);if(transition==null)return false;
        String digest=WorkerPendingPayloadDigest.conversationDigest(frame);
        for(var item:transition.receipt().path("retainedConversationReceipts"))
            if(item.path("resultOriginSha256").asText().equals(sha(capsule)) && item.path("transportPayloadDigest").asText().equals(digest))return true;
        return false;
    }
    public static final int MAX_NATIVE_USAGE_SCOPES = 256;

    public static Set<RuntimeWorkerLifecycleService.PendingNativeUsage> nativeUsageScopes(String capsule, Object raw) {
        if (!(raw instanceof Collection<?> values) || values.isEmpty() || values.size() > MAX_NATIVE_USAGE_SCOPES)
            throw new SecurityException("native usage scope unavailable");
        var result = new LinkedHashSet<RuntimeWorkerLifecycleService.PendingNativeUsage>();
        String originHash = sha(capsule);
        for (Object value : values) {
            RuntimeWorkerLifecycleService.PendingNativeUsage scope;
            try { scope = JSON.convertValue(value, RuntimeWorkerLifecycleService.PendingNativeUsage.class); }
            catch (IllegalArgumentException invalid) { throw new SecurityException("invalid native usage scope"); }
            validateNativeUsageScope(scope);
            if (!originHash.equals(scope.resultOriginSha256()) || !result.add(scope))
                throw new SecurityException("native usage origin or duplicate scope");
        }
        if (result.stream().map(scope -> scope.sourceKey()+":"+scope.callId()).distinct().count() != result.size())
            throw new SecurityException("conflicting native usage call scope");
        return Set.copyOf(result);
    }

    public static void validateNativeUsageScope(RuntimeWorkerLifecycleService.PendingNativeUsage scope) {
        if (scope == null || !sha256(scope.resultOriginSha256()) || !sha256(scope.sourceKey())
                || !sha256(scope.sourceScopeSha256()) || !boundedIdentity(scope.callId(), 256)
                || !boundedIdentity(scope.sessionId(), 512)) throw new SecurityException("invalid native usage scope");
    }
    private static boolean sha256(String value) { return value != null && value.matches("[a-f0-9]{64}"); }
    private static boolean boundedIdentity(String value, int max) {
        return value != null && !value.isBlank() && value.length() <= max
                && value.chars().noneMatch(Character::isISOControl);
    }

    /** Only fees for the complete frozen original turn; never an authorization for a new terminal result. */
    public boolean verifyNativeUsage(ExecutionWorkerAuthFilter.WorkerPrincipal worker, ManagedResultOrigin origin,
            String reference, String capsule, Object scopes) {
        try {
            var supplied = nativeUsageScopes(capsule, scopes);
            var transition = retained(worker, origin, reference, capsule);
            if (transition == null || !transition.receipt().path("retainedNativeUsages").isArray()) return false;
            var expected = new ArrayList<RuntimeWorkerLifecycleService.PendingNativeUsage>();
            for (var item : transition.receipt().path("retainedNativeUsages")) {
                if (sha(capsule).equals(item.path("resultOriginSha256").asText()))
                    expected.add(JSON.convertValue(item, RuntimeWorkerLifecycleService.PendingNativeUsage.class));
            }
            return supplied.equals(nativeUsageScopes(capsule, expected));
        } catch (RuntimeException invalid) { return false; }
    }
    public boolean verifyCheckpoint(ExecutionWorkerAuthFilter.WorkerPrincipal worker,ManagedResultOrigin origin,String reference,String capsule,RuntimeWorkerLifecycleService.PendingCompletionCheckpoint body) {
        var transition=retained(worker,origin,reference,capsule);if(transition==null || !sha(capsule).equals(body.resultOriginSha256()))return false;
        var expected=JSON.valueToTree(body);
        for(var item:transition.receipt().path("retainedCompletionCheckpoints"))if(item.equals(expected))return true;
        return false;
    }
    public boolean verifyTaskReceipt(ExecutionWorkerAuthFilter.WorkerPrincipal worker,ManagedResultOrigin origin,String reference,String capsule,Map<String,?> frame) {
        var transition=retained(worker,origin,reference,capsule);if(transition==null)return false;
        String digest=WorkerPendingPayloadDigest.taskReceiptDigest(frame);
        for(var item:transition.receipt().path("retainedTaskReceipts"))
            if(item.path("resultOriginSha256").asText().equals(sha(capsule)) && item.path("transportPayloadDigest").asText().equals(digest))return true;
        return false;
    }
    public boolean verifyPublication(ExecutionWorkerAuthFilter.WorkerPrincipal worker,ManagedResultOrigin origin,String reference,String capsule,RuntimeWorkerLifecycleService.PendingCompletionPublication body) {
        var transition=retained(worker,origin,reference,capsule);if(transition==null || !sha(capsule).equals(body.resultOriginSha256()))return false;
        var expected=JSON.valueToTree(body);
        for(var item:transition.receipt().path("retainedCompletionPublications"))if(item.equals(expected))return true;
        return false;
    }
    private Transition retained(ExecutionWorkerAuthFilter.WorkerPrincipal worker,ManagedResultOrigin origin,String reference,String capsule) {
        try {
            if(reference==null || !reference.startsWith("worker:") || reference.length()>256
                    || origin.instanceRef().tenantId().value()!=worker.tenantId() || origin.instanceRef().runtimeInstanceId().value()!=worker.instanceId()
                    || origin.fence().executorId().value()!=worker.executorId() || origin.fence().workerGeneration().value()>=worker.generation())return null;
            String request=reference.substring(7);if(!request.matches("[A-Za-z0-9_-]{1,128}"))return null;
            var op=operations.findByRequest(worker.tenantId(),worker.instanceId(),request);
            if(op==null || !Objects.equals(op.getTenantId(),worker.tenantId()) || !Objects.equals(op.getRuntimeInstanceId(),worker.instanceId()))return null;
            var transition=transition(op,worker.executorId());
            if(transition==null || transition.candidate().generation().value()!=worker.generation()
                    || !origin.instanceRef().installationId().equals(transition.candidate().proxyScope()))return null;
            for(var item:transition.receipt().path("retainedOrigins"))
                if(item.path("fence").equals(JSON.valueToTree(origin.fence())) && item.path("resultOriginSha256").asText().equals(sha(capsule))
                        && item.path("scopeSha256").asText().equals(hash(origin.executionScope()))
                        && item.path("stopReceiptSha256").asText().matches("[a-f0-9]{64}") && !item.path("stopReceiptId").asText().isBlank())return transition;
        } catch(RuntimeException invalid) {return null;}
        return null;
    }
    public static Transition transition(RuntimeInstanceOperationDO op,long executor) {
        try {
            if(op==null || !"COMMITTED".equals(op.getPhase()) || !RuntimeWorkerLifecycleService.isWorkerOperation(op.getOperationType())
                    || op.getReceipt()==null || op.getReceipt().getBytes(StandardCharsets.UTF_8).length>4*1024*1024)return null;
            var frozen=JSON.readTree(op.getFrozenInventory());var scope=frozen.path("workerTransition");var stored=JSON.readTree(op.getReceipt());
            if(!Long.toString(executor).equals(scope.path("targetExecutorId").asText()) || stored.path("workerPreparation").size()!=1
                    || stored.path("completion").path("workers").size()!=1 || !stored.path("retainedOrigins").isArray()
                    || !stored.path("retainedResults").isArray())return null;
            var closed=stored.path("workerPreparation").get(0);
            var source=JSON.treeToValue(closed.path("source"),WorkerSnapshot.class);
            var candidate=JSON.treeToValue(stored.path("completion").path("workers").get(0),WorkerSnapshot.class);
            ManagedProtocol.managed("workerSnapshot/v1",source);ManagedProtocol.managed("workerSnapshot/v1",candidate);
            if(source.executorId().value()!=executor || !source.executorId().equals(candidate.executorId())
                    || source.generation().value()!=Long.parseLong(scope.path("expectedGeneration").asText())
                    || candidate.generation().value()!=Math.addExact(source.generation().value(),1)
                    || source.processBirthId().equals(candidate.processBirthId()) || !matchesWorkspace(op.getOperationType(),frozen,stored,source,candidate)
                    || !source.storageRevision().equals(candidate.storageRevision()) || !closed.path("unitInactive").asBoolean()
                    || !closed.path("nativeProducersClosed").asBoolean() || !closed.path("usageTransferred").asBoolean()
                    || !Long.toString(candidate.generation().value()).equals(stored.path("ack").path("workerGeneration").asText())
                    || !stored.path("sourceBootRecord").equals(stored.path("completion").path("actualBootRecord")))return null;
            return new Transition(source,candidate,stored);
        } catch(Exception invalid) {return null;}
    }
    private static boolean matchesWorkspace(String operation, JsonNode frozen, JsonNode stored,
            WorkerSnapshot source, WorkerSnapshot candidate) {
        boolean unchanged = source.canonicalDataRoot().equals(candidate.canonicalDataRoot());
        if (!"RESTART".equals(operation) || !frozen.has("deployments")) return unchanged;
        var scope = frozen.path("workerTransition");
        var deployments = frozen.path("deployments");
        var target = deployments.path(0);
        if (!deployments.isArray() || deployments.size() != 1
                || !Long.toString(source.executorId().value()).equals(target.path("executorId").asText())
                || !Long.toString(source.generation().value()).equals(target.path("workerGeneration").asText())
                || !scope.path("expectedConfigVersion").isTextual()
                || !scope.path("expectedConfigVersion").equals(target.path("configVersion"))) return false;
        String configured = com.aliyun.autowonder.executor.ExecutorLaunchConfigService
                .parse(target.path("launchConfig").asText(null)).workspaceRoot;
        if (configured == null || configured.isBlank()) return unchanged;
        // Completion accepted the source closure and target configuration together.
        // Reuse that closure to authenticate the original root when the target changes.
        var confirmedSource = stored.path("completion").path("closedWorkers");
        return candidate.canonicalDataRoot().equals(configured) && (confirmedSource.isMissingNode()
                ? unchanged : confirmedSource.equals(stored.path("workerPreparation")));
    }
    public static String hash(Object value) {try{return sha(JSON.writeValueAsString(value));}catch(Exception invalid){throw new IllegalArgumentException("invalid receipt identity");}}
    public static String sha(String value) {try{return HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));}catch(java.security.NoSuchAlgorithmException impossible){throw new IllegalStateException(impossible);}}
    static String requestReference() {
        if(!(org.springframework.web.context.request.RequestContextHolder.getRequestAttributes() instanceof org.springframework.web.context.request.ServletRequestAttributes attrs))return null;
        var headers=attrs.getRequest().getHeaders(HEADER);if(headers==null || !headers.hasMoreElements())return null;
        String value=headers.nextElement();if(headers.hasMoreElements()||value.length()>256)throw new SecurityException("invalid Worker transition reference");return value;
    }
}
