package com.aliyun.autowonder.dispatch;

import com.aliyun.autowonder.json.JSONObject;
import org.springframework.stereotype.Service;
import java.util.Objects;
import java.util.function.Supplier;

/** Result-only authorization. No API here can issue an action grant, invoke a tool or restart execution. */
@Service
public final class ManagedResultAuthorizationService {
    public record AuthenticatedBinding(ExecutionWorkerAuthFilter.WorkerPrincipal worker) { }
    public record ResultIdentity(long dispatchId,String resultId,String digest,Long checkpointSeq,
                                 String checkpointSha256,String resultOriginCapsule) { }
    public record StorageHandoffReceipt(String receiptRef) { public StorageHandoffReceipt { if(receiptRef==null || receiptRef.isBlank() || receiptRef.length()>1024) throw new IllegalArgumentException("invalid storage handoff reference"); } }
    public record ResultAuthorization(ManagedResultOrigin origin,ResultIdentity result,boolean inherited) { }
    public interface StorageHandoffVerifier {
        boolean verify(AuthenticatedBinding binding,ManagedResultOrigin origin,ResultIdentity result,StorageHandoffReceipt receipt);
    }
    private static final class Context {
        final AuthenticatedBinding binding; final String capsule; final StorageHandoffReceipt handoff;
        ResultAuthorization authorization;
        Context(AuthenticatedBinding binding,String capsule,StorageHandoffReceipt handoff) { this.binding=binding;this.capsule=capsule;this.handoff=handoff; }
    }
    private final ThreadLocal<Context> context=new ThreadLocal<>();
    private final ManagedExecutionGrant proofs;
    private final ExecutionFenceVerifier fences;
    private ManagedGenerationReceiptVerifier generations;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    public void setGenerationReceipts(ManagedGenerationReceiptVerifier value) {generations=value;}
    private StorageHandoffVerifier handoffs=(binding,origin,result,receipt)->false;
    public ManagedResultAuthorizationService(ManagedExecutionGrant proofs,ExecutionFenceVerifier fences) { this.proofs=proofs;this.fences=fences; }
    /** R8 is CLOSED unless a real authenticated storage verifier is explicitly wired. */
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    public void setStorageHandoffVerifier(StorageHandoffVerifier verifier) { handoffs=Objects.requireNonNull(verifier); }
    public <T> T withBinding(ExecutionWorkerAuthFilter.WorkerPrincipal worker,String capsule,StorageHandoffReceipt receipt,Supplier<T> call) {
        if(worker==null) throw new SecurityException("managed result binding required");
        Context previous=context.get();context.set(new Context(new AuthenticatedBinding(worker),capsule,receipt));
        try { return call.get(); } finally { if(previous==null) context.remove();else context.set(previous); }
    }
    public boolean hasContext() { return context.get()!=null; }
    public String currentCapsule() {var current=context.get();return current==null || current.authorization==null?null:current.capsule;}
    public ResultAuthorization authorizeCurrent(long tenant,long executor,JSONObject input,String hash) {
        Context request=context.get();
        if(request==null || request.binding.worker().tenantId()!=tenant || request.binding.worker().executorId()!=executor)
            throw new SecurityException("managed result context required");
        ResultIdentity result=new ResultIdentity(input.getLongValue("dispatchId"),input.getString("resultId"),hash,
                input.getLong("checkpointSeq"),input.getString("checkpointSha256"),request.capsule);
        String transportDigest=null;
        if(request.handoff!=null) {
            var original=proofs.verifyResultOrigin(result.resultOriginCapsule());
            if(original.fence().executorId().value()==request.binding.worker().executorId()
                    && original.fence().workerGeneration().value()!=request.binding.worker().generation())
                transportDigest=WorkerPendingPayloadDigest.digest(input);
        }
        request.authorization=authorizeResult(request.binding,result,request.handoff,transportDigest);
        return request.authorization;
    }
    public ResultAuthorization authorizeResult(AuthenticatedBinding binding,ResultIdentity result,StorageHandoffReceipt receipt) {
        return authorizeResult(binding,result,receipt,null);
    }
    public ResultAuthorization authorizeResult(AuthenticatedBinding binding,ResultIdentity result,StorageHandoffReceipt receipt,String transportPayloadDigest) {
        var origin=proofs.verifyResultOrigin(result.resultOriginCapsule());
        var worker=binding.worker();
        if(origin.instanceRef().tenantId().value()!=worker.tenantId() || origin.fence().dispatchId()==null
                || origin.fence().dispatchId().value()!=result.dispatchId() || !DispatchResultCoordinator.validResultId(result.resultId())
                || result.digest()==null || !result.digest().matches("[a-f0-9]{64}")) throw new SecurityException("result identity mismatch");
        boolean sameBinding=origin.fence().executorId().value()==worker.executorId()
                && origin.instanceRef().runtimeInstanceId().value()==worker.instanceId();
        boolean same=sameBinding && origin.fence().workerGeneration().value()==worker.generation();
        if(!same) {
            if(sameBinding) {
                if(receipt==null || generations==null || !generations.verifyResult(worker,origin,receipt.receiptRef(),result,transportPayloadDigest))
                    throw new SecurityException("managed generation result receipt unavailable");
            } else if(receipt==null || !handoffs.verify(binding,origin,result,receipt))
                throw new SecurityException("result storage handoff unavailable");
        }
        fences.lockSubjectPrefix(worker.tenantId(),origin.fence());
        fences.verifyResultBinding(worker,sameBinding?origin.instanceRef():null);
        // A new generation can transport the original receipt, but first application
        // still requires the original DB owner fence. No cross-binding R8 privilege.
        return new ResultAuthorization(origin,result,!sameBinding);
    }

    public ManagedResultOrigin currentOrigin() { Context current=context.get();return current==null || current.authorization==null?null:current.authorization.origin(); }
    public boolean mayReplay(DispatchResultStore.Decision decision) {
        Context current=context.get();
        return current!=null && current.authorization!=null && decision.managedOrigin()!=null
                && decision.managedOrigin().equals(current.authorization.origin());
    }
    public boolean ownsCurrent(DispatchDO row) {
        Context current=context.get(); if(current==null || current.authorization==null) return false;
        var authority=current.authorization;var fence=authority.origin().fence();
        return Objects.equals(row.getAttempt(),Math.toIntExact(fence.attempt().value()))
                && (authority.inherited() || row.getTenantId()!=null && row.getId()!=null
                    && fences.ownsOriginalResult(authority.origin(),row.getTenantId(),row.getId()));
    }
}
