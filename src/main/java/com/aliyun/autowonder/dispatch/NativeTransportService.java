package com.aliyun.autowonder.dispatch;

import com.aliyun.autowonder.dispatch.NativeTransportProtocol.*;
import com.aliyun.autowonder.executor.ExecutorDao;
import com.aliyun.autowonder.executor.ExecutorDO;
import com.aliyun.autowonder.runtimeinstance.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.util.Objects;
import java.util.Set;

/** Stateless private native transport admission, with bounded indexed current-binding reads.
 * No business lease creation/renewal, dispatch-owner lookup on renew, or native credential issuance.
 * Runtime must own/reserve/observe the native containment before activation. Expired identity
 * evidence cannot reopen a closed local owner; exact birth re-adoption is a local obligation.
 */
@Service
public class NativeTransportService {
    private final ExecutionFenceVerifier verifier;
    private final ManagedExecutionGrant signer;
    private final ExecutorDao executors;
    private final ProviderBindingPolicy providers;
    private final JdbcTemplate jdbc;
    private final ObjectMapper json=new ObjectMapper();
    public NativeTransportService(ExecutionFenceVerifier verifier,ManagedExecutionGrant signer,ExecutorDao executors,
            ProviderBindingPolicy providers,JdbcTemplate jdbc) {
        this.verifier=verifier;this.signer=signer;this.executors=executors;this.providers=providers;this.jdbc=jdbc;
    }
    @Transactional
    public NativeTransportPermit admit(ExecutionWorkerAuthFilter.WorkerPrincipal worker,AdmitRequest request) {
        if(request==null || request.nativeLifetimeRef()==null) throw NativeTransportProtocol.invalid();
        NativeLifetimeRef ref=request.nativeLifetimeRef();
        // Existing pure verifier locks and authenticates the real already-admitted business owner.
        var proof=verifier.verifyForCommit(worker,request.originalGrant());
        if(!Objects.equals(proof.instanceRef(),ref.instanceRef()) || !Objects.equals(proof.reservationId(),request.reservationRef()))
            throw NativeTransportProtocol.invalid();
        // This is an already-consumed, current DB business grant, including an epoch-one
        // owner retired after admission. NNA blocks first business admission, not cold native rebuild.
        var binding=requireBinding(worker,ref);
        var fence=request.originalGrant().fence();
        String table=fence.dispatchId()!=null?"dispatch":"agent_conversation_turn";
        long id=fence.dispatchId()!=null?fence.dispatchId().value():fence.conversationTurnId().value();
        var rows=jdbc.queryForList("SELECT provider_config_snapshot FROM "+table+" WHERE tenant_id=? AND id=?",worker.tenantId(),id);
        try {
            if(rows.size()!=1 || rows.get(0).get("provider_config_snapshot")==null) throw NativeTransportProtocol.invalid();
            var snapshot=json.readTree(rows.get(0).get("provider_config_snapshot").toString());
            // A later step may need a fresh process for the same admitted execution.
            // During a pending edit, both frozen versions must identify the running configuration.
            long applied=binding.getObservedConfigVersion();
            if(applied!=binding.getConfigVersion() &&
                    (!sameVersion(snapshot.path("config_version"),applied)
                    || !sameVersion(snapshot.path("observed_config_version"),applied)))
                throw NativeTransportProtocol.invalid();
            if(!Objects.equals(ref.provider(),json.treeToValue(snapshot.get("providerIdentity"),ProviderBindingPolicy.ProviderConfig.class)))
                throw NativeTransportProtocol.invalid();
        } catch(java.io.IOException invalid) { throw NativeTransportProtocol.invalid(); }
        // Verify expiry again after bounded locking reads. This never extends the original grant.
        signer.verify(request.originalGrant());
        return signer.issueNativeTransport(ref);
    }
    @Transactional
    public NativeTransportPermit renew(ExecutionWorkerAuthFilter.WorkerPrincipal worker,RenewRequest request) {
        if(request==null) throw NativeTransportProtocol.invalid();
        var ref=signer.verifyNativeTransportIdentity(request.nativeLifetimeRef(),request.identitySeal());
        requireBinding(worker,ref);
        return signer.issueNativeTransport(ref);
    }
    private ExecutorDO requireBinding(ExecutionWorkerAuthFilter.WorkerPrincipal worker,NativeLifetimeRef ref) {
        if(worker==null || ref.instanceRef().tenantId().value()!=worker.tenantId()
                || ref.instanceRef().workspaceId().value()!=worker.tenantId()
                || ref.instanceRef().runtimeInstanceId().value()!=worker.instanceId()
                || ref.executorId().value()!=worker.executorId() || ref.workerGeneration().value()!=worker.generation())
            throw NativeTransportProtocol.invalid();
        // Locks runtime -> binding and checks installation, deletion, token, generation, managed gate.
        verifier.verifyResultBinding(worker,ref.instanceRef());
        var row=executors.findById(worker.executorId());
        ProviderBindingPolicy.ProviderConfig current;
        try { current=ProviderBindingPolicy.identity(row); }
        catch(ProviderBindingPolicy.SessionIdentityMismatch malformed) { throw NativeTransportProtocol.invalid(); }
        if(row==null || !ProviderBindingPolicy.acceptsContinuation(row)
                || !Objects.equals(row.getProviderId(),ref.provider().providerId())
                || !Objects.equals(current,ref.provider()) || !providers.verified(ref.provider())
                || !appliedConfigVersion(row))
            throw NativeTransportProtocol.invalid();
        var runtime=jdbc.queryForList("SELECT lifecycle_state FROM runtime_instance WHERE workspace_id=? AND id=?",worker.tenantId(),worker.instanceId());
        // Manager epoch/connection/admission closure is not revocation of an owned healthy Worker.
        if(runtime.size()!=1 || !Set.of("READY","RECOVERING","DEGRADED","OFFLINE","STOP_REQUESTED")
                .contains(Objects.toString(runtime.get(0).get("lifecycle_state"),""))) throw NativeTransportProtocol.invalid();
        return row;
    }
    private static boolean sameVersion(com.fasterxml.jackson.databind.JsonNode value,long applied) {
        return value.isIntegralNumber() && value.canConvertToLong() && value.longValue()==applied;
    }
    /** A saved config version may be waiting for an idle restart; the applied version must stay a valid
     * non-empty prefix of the saved version so active native lifetimes can finish under it. */
    private static boolean appliedConfigVersion(ExecutorDO row) {
        Integer saved=row.getConfigVersion();
        Long observed=row.getObservedConfigVersion();
        return saved!=null && saved>0 && observed!=null && observed>0 && observed<=saved.longValue();
    }
}
