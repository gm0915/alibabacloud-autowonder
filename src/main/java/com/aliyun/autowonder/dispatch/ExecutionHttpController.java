package com.aliyun.autowonder.dispatch;

import com.aliyun.autowonder.runtimeinstance.ManagedProtocol.*;
import com.aliyun.autowonder.runtimeinstance.RuntimeCredentialService.*;
import com.aliyun.autowonder.runtimeinstance.RuntimeMachineAuthFilter;
import org.springframework.web.bind.annotation.*;
import org.springframework.http.ResponseEntity;
import javax.servlet.http.HttpServletRequest;
import java.time.Instant;
import java.util.Map;

@RestController
public class ExecutionHttpController {
    private final ExecutionOwnershipService ownership;
    private final DispatchRecoveryService recovery;
    public ExecutionHttpController(ExecutionOwnershipService ownership, DispatchRecoveryService recovery) {
        this.ownership=ownership;
        this.recovery=recovery;
    }
    public record GrantRequest(ExecutionGrant grant) { @Override public String toString() { return "GrantRequest[REDACTED]"; } }
    public record ClaimRequest(String requestId, ExecutionFence fence) {}
    public record TransferRequest(String requestId, ExecutionFence fence, String stopReceiptId) {}
    public record ContinuationRequest(String resultOriginCapsule,String afterSnapshotId,ExecutionFence fence,String resultOriginSha256) {
        public ContinuationRequest(String resultOriginCapsule,String afterSnapshotId){this(resultOriginCapsule,afterSnapshotId,null,null);}
        @Override public String toString(){return "ContinuationRequest[REDACTED]";}
    }
    @PostMapping("/api/runtime-execution/v1/continuations")
    public ResponseEntity<?> continuations(HttpServletRequest request,@RequestBody ContinuationRequest body) {
        var page=ownership.continuations(worker(request),body.resultOriginCapsule(),body.afterSnapshotId(),body.fence(),body.resultOriginSha256());
        String encoded=com.aliyun.autowonder.json.JSON.toJSONString(page);
        if(encoded.getBytes(java.nio.charset.StandardCharsets.UTF_8).length>32768)throw new IllegalStateException("continuation page exceeds bound");
        return ResponseEntity.ok().cacheControl(org.springframework.http.CacheControl.noStore()).body(page);
    }
    public record RecoveryRequest(com.aliyun.autowonder.runtimeinstance.ManagedProtocol.Decimal dispatchId,
            com.aliyun.autowonder.runtimeinstance.ManagedProtocol.Decimal attempt) {}
    @PostMapping("/api/runtime-execution/v1/recovery/prepare")
    public ResponseEntity<?> recoveryPrepare(HttpServletRequest request,@RequestBody RecoveryRequest body) {
        if(body.dispatchId()==null || body.attempt()==null || body.attempt().value()>Integer.MAX_VALUE)
            throw new IllegalArgumentException("complete recovery target required");
        try {
            var result=ownership.prepareRecovery(worker(request),body.dispatchId().value(),(int)body.attempt().value());
            var mapper=new com.fasterxml.jackson.databind.ObjectMapper().setSerializationInclusion(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL);
            return ResponseEntity.ok().cacheControl(org.springframework.http.CacheControl.noStore()).body(mapper.valueToTree(result));
        } catch(ExecutionOwnershipService.RecoveryClaimRejected rejected) {
            return ResponseEntity.status(409).cacheControl(org.springframework.http.CacheControl.noStore()).body(Map.of("reasonCode","RECOVERY_CLAIM_REJECTED"));
        }
    }
    @PostMapping("/api/runtime-execution/v1/verify")
    public ResponseEntity<?> verify(HttpServletRequest request,@RequestBody GrantRequest body) {
        return response(ownership.verify(worker(request),body.grant()));
    }
    @PostMapping("/api/runtime-execution/v1/renew")
    public ResponseEntity<?> renew(HttpServletRequest request,@RequestBody GrantRequest body) {
        return response(ownership.renew(worker(request),body.grant()));
    }
    @PostMapping("/api/runtime-execution/v1/claim")
    public ResponseEntity<?> claim(HttpServletRequest request,@RequestBody ClaimRequest body) {
        com.aliyun.autowonder.runtimeinstance.ManagedProtocol.managed("executionFence/v1",body.fence());
        return response(ownership.claim(worker(request),body.requestId(),body.fence()));
    }
    @PostMapping("/api/runtime-execution/v1/transfer")
    public ResponseEntity<?> transfer(HttpServletRequest request,@RequestBody TransferRequest body) {
        com.aliyun.autowonder.runtimeinstance.ManagedProtocol.managed("executionFence/v1",body.fence());
        return response(ownership.transfer(worker(request),body.requestId(),body.fence(),body.stopReceiptId()));
    }
    @PostMapping("/api/runtime-control/v1/admissions/prepared")
    public ResponseEntity<?> prepared(HttpServletRequest request,@RequestBody ExecutionOwnershipService.PreparedAttestation body) {
        ownership.attestPrepared(manager(request),body); return ResponseEntity.noContent().build();
    }
    @PostMapping("/api/runtime-control/v1/executions/stop-receipts")
    public ResponseEntity<?> stopped(HttpServletRequest request,@RequestBody ExecutionOwnershipService.StopAttestation body) {
        var principal=manager(request);
        ownership.attestStopped(principal,body);
        var fence=body.receipt().fence();
        if (fence.dispatchId()!=null)
            recovery.onStopped(principal.tenantId(),fence.executorId().value(),fence.dispatchId().value());
        return ResponseEntity.noContent().build();
    }
    @org.springframework.beans.factory.annotation.Autowired private DispatchCheckpointService checkpoints;

    @PostMapping("/api/runtime-control/v1/executions/paused-checkpoint-url")
    public ResponseEntity<?> pausedCheckpoint(HttpServletRequest request,
            @RequestBody ExecutionOwnershipService.PausedCheckpointRequest body) {
        var link = ownership.confirmedPauseLink(manager(request), body, checkpoints);
        return ResponseEntity.ok().cacheControl(org.springframework.http.CacheControl.noStore()).body(link);
    }

    private static ExecutionWorkerAuthFilter.WorkerPrincipal worker(HttpServletRequest request) {
        if (!(request.getAttribute(ExecutionWorkerAuthFilter.PRINCIPAL) instanceof ExecutionWorkerAuthFilter.WorkerPrincipal p)) throw new SecurityException("Worker principal required");
        return p;
    }
    private static InstanceAuth manager(HttpServletRequest request) {
        if (!(request.getAttribute(RuntimeMachineAuthFilter.PRINCIPAL) instanceof InstanceAuth p) || p.scope()!=Scope.MANAGER) throw new SecurityException("Manager principal required");
        return p;
    }
    private static ResponseEntity<?> response(ManagedExecutionGrant.Verified value) {
        // Match R1's canonical omission of the inapplicable dispatch/turn target even when
        // the application's general-purpose MVC mapper includes null properties.
        var mapper=new com.fasterxml.jackson.databind.ObjectMapper().setSerializationInclusion(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL);
        return ResponseEntity.ok().cacheControl(org.springframework.http.CacheControl.noStore()).body(mapper.valueToTree(new ProofResponse(value.instanceRef(),value.grant(),value.reservationId(),Instant.now().truncatedTo(java.time.temporal.ChronoUnit.MILLIS).toString(),value.resultOriginCapsule())));
    }
    public record ProofResponse(InstanceRef instanceRef,ExecutionGrant grant,String reservationId,String serverTime,String resultOriginCapsule) {
        @Override public String toString() { return "ExecutionProofResponse[REDACTED]"; }
    }
}
