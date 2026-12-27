package com.aliyun.autowonder.runtimeinstance;

import static com.aliyun.autowonder.runtimeinstance.ManagedProtocol.Decimal;
import static com.aliyun.autowonder.runtimeinstance.RuntimeCredentialService.*;

import com.aliyun.autowonder.executor.*;
import com.aliyun.autowonder.security.crypto.SecretCrypto;
import com.aliyun.autowonder.websocket.PresenceManager;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.*;

/** Installation identity and control state. No business execution ownership is granted here. */
@Service
public class RuntimeInstanceService {
    private RuntimeStatusRealtimePublisher runtimeStatusPublisher;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    public void setRuntimeStatusPublisher(RuntimeStatusRealtimePublisher publisher) { this.runtimeStatusPublisher=publisher; }
    private com.aliyun.autowonder.executor.ExecutorConcurrencyPolicy concurrencyPolicy;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    public void setConcurrencyPolicy(com.aliyun.autowonder.executor.ExecutorConcurrencyPolicy policy) { this.concurrencyPolicy=policy; }
    public record AuthenticatedPrincipal(long tenantId, long workspaceId) {
        public AuthenticatedPrincipal {
            if (tenantId <= 0 || workspaceId <= 0)
                throw new IllegalArgumentException("workspace required");
        }
    }

    public record BindingHandoffRequest(
            long tenantId,
            long workspaceId,
            long executorId,
            long runtimeInstanceId,
            String expectedMode,
            Long expectedGeneration,
            String handoffId) {
        public BindingHandoffRequest {
            if (tenantId <= 0
                    || workspaceId <= 0
                    || executorId <= 0
                    || runtimeInstanceId <= 0
                    || expectedMode == null
                    || !Set.of("legacy", "managed").contains(expectedMode)
                    || (expectedGeneration != null && expectedGeneration <= 0))
                throw new IllegalArgumentException("invalid handoff precondition");
            validRequestId(handoffId);
        }
    }

    /**
     * P3/R8 owns trusted stopped-writer/storage evidence consumption. No opaque reference can
     * authorize handoff.
     */
    public void handoffBinding(BindingHandoffRequest request) {
        enabled();
        RuntimeInstanceDO instance =
                instances.findById(request.tenantId, request.runtimeInstanceId);
        if (instance == null
                || !Objects.equals(
                        instance.getWorkspaceAuthorization(), Long.toString(request.workspaceId)))
            throw new SecurityException("instance not authorized");
        ExecutorDO binding = bindings.findManagedById(request.tenantId, request.executorId);
        String mode =
                binding == null
                        ? null
                        : binding.getManagementMode() == null
                                ? "legacy"
                                : binding.getManagementMode();
        if (binding == null
                || !Objects.equals(mode, request.expectedMode)
                || !Objects.equals(binding.getWorkerGeneration(), request.expectedGeneration))
            throw new IllegalStateException("handoff precondition changed");
        throw new ManagedCompatibilityGate.Unavailable(
                "handoff closed pending trusted storage and stopped-writer evidence");
    }

    /** Authenticated Manager's descriptor-rooted disk and OS facts. Never an actor evidenceRef. */
    public record StorageHandoffProof(
            String handoffId, ManagedProtocol.Decimal executorId,
            ManagedProtocol.Decimal managerEpoch, String expectedMode,
            ManagedProtocol.Decimal expectedGeneration, String storageRevision,
            String canonicalDataRoot, String rootIdentity, String sourceConfigSha256,String sourceBinarySha256,
            String oldUnitId, String oldInvocationId, List<String> sourceBirths,
            List<String> consumers, boolean oldTreeStopped, boolean nativeProducersClosed,
            boolean pendingResultsSettled, boolean credentialsRevoked,
            String sourceBootRequestId) {}

    public record StorageHandoffAck(String handoffId, String ownerMode,
            String storageRevision, String canonicalDataRoot, String rootIdentity, String legacyCredential) { @Override public String toString(){return "StorageHandoffAck[REDACTED]";} }

    private org.springframework.jdbc.core.JdbcTemplate handoffJdbc;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    public void configureStorageHandoff(org.springframework.jdbc.core.JdbcTemplate jdbc) { handoffJdbc=jdbc; }

    @Transactional
    public StorageHandoffAck handoffBinding(InstanceAuth auth, StorageHandoffProof proof) {return handoffBinding(auth,proof,null);}
    @Transactional
    public StorageHandoffAck handoffBinding(InstanceAuth auth, StorageHandoffProof proof,String previousWorkerCredential) {
        requireScope(auth,Scope.MANAGER);
        var instance=require(auth,true);
        if(handoffJdbc==null || !org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive())
            throw new ManagedCompatibilityGate.Unavailable("storage handoff transaction unavailable");
        if(proof==null || proof.executorId()==null || proof.managerEpoch()==null
                || proof.managerEpoch().value()!=instance.getManagerEpoch()) throw new SecurityException("storage handoff scope denied");
        validRequestId(proof.handoffId());
        if(!Set.of("legacy","managed").contains(proof.expectedMode())
                || proof.storageRevision()==null || !proof.storageRevision().matches("[1-9][0-9]{0,18}")
                || proof.canonicalDataRoot()==null || !proof.canonicalDataRoot().startsWith("/")
                || proof.canonicalDataRoot().contains("/../") || proof.canonicalDataRoot().length()>4096
                || proof.rootIdentity()==null || !proof.rootIdentity().matches("[0-9a-f]{64}")
                || proof.sourceBinarySha256()==null||!proof.sourceBinarySha256().matches("[0-9a-f]{64}")
                || proof.sourceConfigSha256()==null || !proof.sourceConfigSha256().matches("[0-9a-f]{64}")
                || proof.oldUnitId()==null || proof.oldUnitId().isBlank() || proof.oldUnitId().length()>512
                || proof.oldInvocationId()==null || proof.oldInvocationId().isBlank() || proof.oldInvocationId().length()>512
                || proof.sourceBirths()==null || proof.sourceBirths().isEmpty() || proof.sourceBirths().size()>50
                || proof.sourceBirths().stream().anyMatch(v->v==null||v.isBlank()||v.length()>512)
                || proof.consumers()==null || !proof.consumers().equals(List.of(Long.toString(proof.executorId().value())))
                || !proof.oldTreeStopped() || !proof.nativeProducersClosed() || !proof.pendingResultsSettled()
                || ("managed".equals(proof.expectedMode())&&!proof.credentialsRevoked()))
            throw new IllegalArgumentException("complete stopped source and disk facts required");
        // The same runtime -> binding -> original owners suffix as P3. Bounded
        // indexed existence reads retain every historical owner; epoch0 is not
        // misclassified as a never-started binding.
        var rows=handoffJdbc.queryForList("SELECT * FROM executor WHERE tenant_id=? AND id=? AND is_deleted=0 FOR UPDATE",auth.tenantId(),proof.executorId().value());
        if(rows.size()!=1) throw new SecurityException("storage binding unavailable");
        var binding=rows.get(0);
        String target="legacy".equals(proof.expectedMode())?"managed":"legacy";
        com.fasterxml.jackson.databind.node.ObjectNode config;
        try {var raw=binding.get("launch_config");config=raw==null?json.createObjectNode():(com.fasterxml.jackson.databind.node.ObjectNode)json.readTree(raw.toString());}
        catch(Exception invalid){throw new IllegalStateException("original configuration unavailable",invalid);}
        var previous=config.path("runtimeStorageHandoff");
        var frozen=json.valueToTree(proof);
        // managerEpoch authenticates the current caller separately from the
        // immutable transaction, allowing same-ID retry after Manager adoption.
        ((com.fasterxml.jackson.databind.node.ObjectNode)frozen).remove("managerEpoch");
        String provider=switch(Objects.toString(binding.get("client_kind"),"")){case "QODER_CLI"->"qoder";case "QODER_CN_CLI"->"qodercn";default->throw new IllegalStateException("unsupported historical provider");};
        String providerIdentity=handoffProviderIdentity(binding,instance,provider);
        if(previous.path("proof").path("handoffId").asText().equals(proof.handoffId())) {
            if(previous.has("providerIdentitySha256")&&!previous.path("providerIdentitySha256").asText().equals(providerIdentityDigest(providerIdentity))
                    ||!previous.path("committedCredentialRefSha256").asText().equals(storageCredentialDigest((String)binding.get("token_ref")))||!previous.path("runtimeInstanceId").asText().equals(Long.toString(auth.instanceId()))||!previous.path("proof").equals(frozen) || !Objects.equals(binding.get("management_mode"),target))
                throw new IllegalStateException("storage handoff replay conflict");
            return new StorageHandoffAck(proof.handoffId(),target,proof.storageRevision(),proof.canonicalDataRoot(),proof.rootIdentity(),target.equals("legacy")?workerTokens.resolve((String)binding.get("token_ref")):null);
        }
        if(previousWorkerCredential==null||previousWorkerCredential.length()>8192||!workerTokens.validate((String)binding.get("token_ref"),previousWorkerCredential))throw new SecurityException("original binding credential required");
        if(instance.getActiveOperationId()!=null || !"CLOSED".equals(instance.getAdmissionState()))throw new IllegalStateException("instance handoff admission must be closed");
        String actual=Objects.toString(binding.get("management_mode"),"legacy");
        Long generation=binding.get("worker_generation")==null?null:((Number)binding.get("worker_generation")).longValue();
        Long expected=proof.expectedGeneration()==null?null:proof.expectedGeneration().value();
        if(!actual.equals(proof.expectedMode()) || (actual.equals("legacy")&&binding.get("runtime_instance_id")!=null) || !Objects.equals(generation,expected)
                || (actual.equals("managed")&&!Objects.equals(((Number)binding.get("runtime_instance_id")).longValue(),auth.instanceId())))
            throw new IllegalStateException("storage handoff owner changed");
        if(!previous.isMissingNode() && (!previous.path("proof").path("storageRevision").asText().equals(proof.storageRevision())
                || !previous.path("proof").path("canonicalDataRoot").asText().equals(proof.canonicalDataRoot())
                || !previous.path("proof").path("rootIdentity").asText().equals(proof.rootIdentity())))
            throw new IllegalStateException("storage root or revision changed");
        for(String table:List.of("dispatch","agent_conversation_turn")) {
            String owner=table.equals("dispatch")?"executor_id":"owner_executor_id";
            String state="status";
            String terminal=table.equals("dispatch")?"'SUCCEEDED','FAILED','TIMEOUT','CANCELED'":"'SUCCESS','FAILED','CANCELED'";
            // All old owners must be terminal before changing modes. This is
            // admission/drain, not execution transfer or a substitute stop proof.
            if(!handoffJdbc.queryForList("SELECT id FROM "+table+" WHERE tenant_id=? AND "+owner+"=? AND "+state+" NOT IN ("+terminal+") LIMIT 1 FOR UPDATE",auth.tenantId(),proof.executorId().value()).isEmpty())
                throw new IllegalStateException("original execution still draining");
        }
        if(actual.equals("managed")) {
            // Consume the real R7 accepted STOP receipt, not a supplied string.
            boolean retainedHistorical = generation!=null&&generation==1&&binding.get("observed_config_version")==null
                    && previous.path("ownerMode").asText().equals("managed")&&previous.path("proof").path("expectedMode").asText().equals("legacy")
                    && previous.path("proof").path("rootIdentity").asText().equals(proof.rootIdentity());
            if(retainedHistorical) {
                for(String table:List.of("dispatch","agent_conversation_turn")){String owner=table.equals("dispatch")?"executor_id":"owner_executor_id";if(!handoffJdbc.queryForList("SELECT id FROM "+table+" WHERE tenant_id=? AND "+owner+"=? AND (owner_worker_generation>0 OR execution_epoch>0) LIMIT 1 FOR UPDATE",auth.tenantId(),proof.executorId().value()).isEmpty())throw new IllegalStateException("retained historical handoff has managed ownership");}
            } else {
            if(proof.sourceBootRequestId()==null)throw new IllegalStateException("accepted managed stop required");
            var stops=handoffJdbc.queryForList("SELECT receipt FROM runtime_instance_operation WHERE workspace_id=? AND runtime_instance_id=? AND request_id=? AND operation_type='STOP' AND phase='COMMITTED'",auth.tenantId(),auth.instanceId(),proof.sourceBootRequestId());
            if(stops.size()!=1)throw new IllegalStateException("accepted managed stop unavailable");
            try {var receipt=json.readTree(stops.get(0).get("receipt").toString());boolean found=false;for(var closed:receipt.path("closedWorkers")){var source=closed.path("source");if(proof.expectedGeneration()!=null&&source.path("generation").asText().equals(Long.toString(proof.expectedGeneration().value()))&&source.path("unitId").asText().equals(proof.oldUnitId())&&proof.sourceBirths().contains(source.path("processBirthId").asText())&&source.path("executorId").asText().equals(Long.toString(proof.executorId().value()))&&source.path("canonicalDataRoot").asText().equals(proof.canonicalDataRoot())&&source.path("storageRevision").asText().equals(proof.storageRevision()))found=true;}if(!found)throw new IllegalStateException("accepted stop storage mismatch");}
            catch(java.io.IOException invalid){throw new IllegalStateException("accepted stop invalid",invalid);}
            }
        }
        var receipt=json.createObjectNode();receipt.set("proof",frozen);receipt.put("ownerMode",target);receipt.put("runtimeInstanceId",Long.toString(auth.instanceId()));config.set("runtimeStorageHandoff",receipt);
        // Revoke the original authenticated channel before exposing LEGACY.
        // The new token is committed atomically with the mode and retained only
        // by the existing token store; exact ACK retry resolves that same token.
        String nextTokenRef=(String)binding.get("token_ref");
        String legacyCredential=null;
        if(target.equals("legacy")) {
            var issued=workerTokens.issue(proof.executorId().value());
            nextTokenRef=issued.getTokenRef();legacyCredential=issued.getPlaintext();
            if(presence!=null){String session=presence.currentSessionId(proof.executorId().value());if(session!=null)presence.unregisterIfCurrent(proof.executorId().value(),((Number)binding.get("agent_id")).longValue(),session);}
        }
        receipt.put("committedCredentialRefSha256",storageCredentialDigest(nextTokenRef));
        if(providerIdentity!=null)receipt.put("providerIdentitySha256",providerIdentityDigest(providerIdentity));
        String encoded;try{encoded=json.writeValueAsString(config);}catch(java.io.IOException invalid){throw new IllegalArgumentException("configuration encoding failed",invalid);}
        if(utf8Bytes(encoded)>16384)throw new IllegalArgumentException("storage configuration exceeds bound");
        if(handoffJdbc.update("UPDATE executor SET management_mode=?,runtime_instance_id=?,worker_generation=?,desired_state='STOPPED',launch_config=?,token_ref=?,provider_id=?,provider_identity=? WHERE tenant_id=? AND id=? AND COALESCE(management_mode,'legacy')=? AND worker_generation <=> ?",target,target.equals("managed")?auth.instanceId():null,target.equals("managed")?(generation==null?1:generation):generation,encoded,nextTokenRef,provider,providerIdentity,auth.tenantId(),proof.executorId().value(),actual,generation)!=1)
            throw new IllegalStateException("storage ownership CAS changed");
        long desiredRevision=instance.getDesiredRevision();instance.setDesiredRevision(Math.addExact(desiredRevision,1));save(instance,desiredRevision);
        return new StorageHandoffAck(proof.handoffId(),target,proof.storageRevision(),proof.canonicalDataRoot(),proof.rootIdentity(),legacyCredential);
    }

    /** Only the authenticated CAS produces missing historical identity. This is the existing
     * logical installation credential/environment scope, not a claim about remote OS facts. */
    private String handoffProviderIdentity(Map<String,Object> binding,RuntimeInstanceDO instance,String provider) {
        Object existing=binding.get("provider_identity");
        if(binding.get("provider_id")!=null&&!provider.equals(binding.get("provider_id")))throw new SecurityException("provider identity unavailable");
        // Earlier authenticated handoffs did not produce this column. Preserve their
        // rollback/ACK path; NULL never grants the opt-in private native authorization.
        if(existing==null&&"managed".equals(binding.get("management_mode")))return null;
        ProviderBindingPolicy.ProviderConfig identity;
        try {
            identity=existing==null?new ProviderBindingPolicy.ProviderConfig(provider,"installation:"+instance.getInstallationId(),
                    new ManagedProtocol.EnvironmentRef("local",instance.getInstallationId(),List.of("task","conversation")),"v1")
                    :json.readValue(existing.toString(),ProviderBindingPolicy.ProviderConfig.class);
        } catch(java.io.IOException|IllegalArgumentException invalid){throw new SecurityException("provider identity unavailable");}
        if(identity==null||!provider.equals(identity.providerId())||!"local".equals(identity.environmentRef().kind())
                ||!"v1".equals(identity.adapterContractVersion())||nativeProviderBindings==null||!nativeProviderBindings.verified(identity)
                ||binding.get("provider_id")!=null&&!provider.equals(binding.get("provider_id")))
            throw new SecurityException("provider identity unavailable");
        if(existing!=null)return existing.toString(); // Immutable account/environment survives rollback and remigration.
        if(!"legacy".equals(Objects.toString(binding.get("management_mode"),"legacy")))throw new SecurityException("provider identity unavailable");
        try{return json.writeValueAsString(identity);}catch(java.io.IOException invalid){throw new IllegalStateException("provider identity unavailable");}
    }

    private String providerIdentityDigest(String encoded) {
        // MySQL JSON normalizes whitespace/key order. Pin the typed immutable identity,
        // so an ACK retry survives its round trip while changes to any identity field fail.
        try{return storageCredentialDigest(json.writeValueAsString(json.readValue(encoded,ProviderBindingPolicy.ProviderConfig.class)));}
        catch(java.io.IOException invalid){throw new SecurityException("provider identity unavailable");}
    }

    private static String storageCredentialDigest(String reference) {
        if(reference==null||reference.length()>16384)throw new IllegalStateException("binding credential identity unavailable");
        try{return java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(reference.getBytes(java.nio.charset.StandardCharsets.UTF_8)));}
        catch(java.security.NoSuchAlgorithmException impossible){throw new IllegalStateException(impossible);}
    }

    public record RegistrationRequest(String installationId, String displayName) {
        public RegistrationRequest {
            if (installationId == null
                    || !installationId.matches("[A-Za-z0-9][A-Za-z0-9_-]{0,63}")
                    || displayName == null
                    || displayName.length() > 128)
                throw new IllegalArgumentException("invalid installation");
        }
    }

    public record InstanceRegistration(
            Decimal runtimeInstanceId, String installationId, String registrationCredential) {
        @Override
        public String toString() {
            return "InstanceRegistration[REDACTED]";
        }
    }

    public record InitialAuthorization(
            Decimal runtimeInstanceId,
            String bootstrapCredential,
            String managerCredential,
            Object manifest) {
        @Override
        public String toString() {
            return "InitialAuthorization[REDACTED]";
        }
    }

    public record ManagerAuthorization(String managerCredential, Decimal credentialRevision) {
        public ManagerAuthorization(String managerCredential) {
            this(managerCredential, Decimal.of(0));
        }

        @Override
        public String toString() {
            return "ManagerAuthorization[REDACTED]";
        }
    }

    public record BindingAuthorization(
            Decimal executorId, Decimal workerGeneration, String credential) {
        @Override
        public String toString() {
            return "BindingAuthorization[REDACTED]";
        }
    }

    /** Opt-in private configuration response; legacy BindingAuthorization wire stays unchanged. */
    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    public record NativeBindingAuthorization(Decimal executorId, Decimal workerGeneration, String credential,
            ProviderBindingPolicy.ProviderConfig providerIdentity, Decimal configVersion, String configRef,
            String configSha256, String configJson, QcaBindingService.ProviderCredentials providerCredentials) {
        public NativeBindingAuthorization(Decimal executorId, Decimal workerGeneration, String credential,
                ProviderBindingPolicy.ProviderConfig providerIdentity, Decimal configVersion, String configRef,
                String configSha256, String configJson) {
            this(executorId,workerGeneration,credential,providerIdentity,configVersion,configRef,configSha256,configJson,null);
        }
        public NativeBindingAuthorization(Decimal executorId, Decimal workerGeneration, String credential,
                ProviderBindingPolicy.ProviderConfig providerIdentity) {
            this(executorId, workerGeneration, credential, providerIdentity, null, null, null, null);
        }
        @Override public String toString() { return "NativeBindingAuthorization[REDACTED]"; }
    }

    public record Credentials(
            State state,
            String exchangeRequestId,
            String initialManagerCredential,
            long managerRevision,
            String rotationRequestId,
            Long rotationExpectedRevision,
            Boolean rotationWasRevocation,
            String rotationSourceKeyId,
            PendingManager pending,
            LastActivation lastActivation,
            PendingInstallation pendingInstallation) {
        public Credentials(State state, String exchangeRequestId, String initialManagerCredential,
                long managerRevision, String rotationRequestId, Long rotationExpectedRevision,
                Boolean rotationWasRevocation, String rotationSourceKeyId, PendingManager pending,
                LastActivation lastActivation) {
            this(state,exchangeRequestId,initialManagerCredential,managerRevision,rotationRequestId,
                    rotationExpectedRevision,rotationWasRevocation,rotationSourceKeyId,pending,lastActivation,null);
        }
        public Credentials(
                State state,
                String exchangeRequestId,
                String initialManagerCredential,
                long managerRevision,
                String rotationRequestId,
                Long rotationExpectedRevision,
                Boolean rotationWasRevocation,
                String rotationSourceKeyId) {
            this(
                    state,
                    exchangeRequestId,
                    initialManagerCredential,
                    managerRevision,
                    rotationRequestId,
                    rotationExpectedRevision,
                    rotationWasRevocation,
                    rotationSourceKeyId,
                    null,
                    null);
        }

        public Credentials(State state, String exchangeRequestId) {
            this(state, exchangeRequestId, null, 0, null, null, null, null);
        }

        @Override
        public String toString() {
            return "Credentials[REDACTED]";
        }
    }

    public record PendingManager(
            String requestId, long baseRevision, String sourceKeyId, ManagerKey next) {
        @Override
        public String toString() {
            return "PendingManager[REDACTED]";
        }
    }

    public record LastActivation(String requestId, long baseRevision, long nextRevision) {}

    /** A short-lived replacement registration; the current installation remains authorized until exchange. */
    public record PendingInstallation(State state, String requestId, String installationId, String os,
            long sourceEpoch, String sourceInstallationId) {
        @Override public String toString() { return "PendingInstallation[REDACTED]"; }
    }
    private static final String REINSTALL_MANIFEST = "_pendingReinstallation";
    private RuntimeReinstallationReconciler reinstallationReconciler;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    public void setReinstallationReconciler(RuntimeReinstallationReconciler value) { reinstallationReconciler=value; }

    @Transactional
    public InstanceRegistration prepareReinstallation(AuthenticatedPrincipal actor,long id,String requestId,String os) {
        enabled();validRequestId(requestId);
        var row=requireAddress(new InstanceAuth(actor.tenantId(),id,actor.workspaceId(),Scope.REGISTRATION),true);
        var current=decode(row);
        if(!current.state().exchanged()) throw new IllegalStateException("use initial registration for an unregistered instance");
        var pending=current.pendingInstallation();
        if(pending==null || !pending.requestId().equals(requestId)) {
            pending=new PendingInstallation(credentials.create(),requestId,"bootstrap-"+UUID.randomUUID().toString().replace("-",""),os,row.getManagerEpoch(),row.getInstallationId());
            row.setCredentialRef(encode(new Credentials(current.state(),current.exchangeRequestId(),current.initialManagerCredential(),
                    current.managerRevision(),current.rotationRequestId(),current.rotationExpectedRevision(),current.rotationWasRevocation(),
                    current.rotationSourceKeyId(),current.pending(),current.lastActivation(),pending)));
            var manifest=manifestTree(row);manifest.remove(REINSTALL_MANIFEST);row.setBootstrapManifest(manifest.toString());save(row);
        }
        if(!os.equals(pending.os())) throw new IllegalStateException("reinstallation operating system changed");
        return new InstanceRegistration(Decimal.of(id),pending.installationId(),
                credentials.issue(pending.state(),actor.tenantId(),id,actor.workspaceId(),Scope.REGISTRATION));
    }

    /** Only POST enrollment/register may authenticate the replacement ticket. */
    public InstanceAuth authenticateInitial(String token) {
        enabled();var address=credentials.address(token);var row=requireAddress(address,false);var current=decode(row);
        try { return credentials.authenticate(current.state(),token); }
        catch(SecurityException denied) {
            var pending=current.pendingInstallation();if(pending==null || address.scope()!=Scope.REGISTRATION)throw denied;
            var auth=credentials.authenticate(pending.state(),token);requirePendingBase(row,pending);return auth;
        }
    }
    private void requirePendingBase(RuntimeInstanceDO row,PendingInstallation pending) {
        if(row.getManagerEpoch()!=pending.sourceEpoch() || !Objects.equals(row.getInstallationId(),pending.sourceInstallationId()))
            throw new SecurityException("reinstallation source changed; generate a new command");
    }
    private boolean pendingInstallation(Credentials current,InstanceAuth auth) {
        return current.pendingInstallation()!=null && auth.scope()==Scope.REGISTRATION && auth.credentialKeyId()!=null
                && credentials.stillAuthorized(current.pendingInstallation().state(),auth);
    }
    private RuntimeInstanceDO requireInitial(InstanceAuth auth,boolean lock) {
        requireScope(auth,Scope.REGISTRATION);var row=requireAddress(auth,lock);var current=decode(row);
        if(pendingInstallation(current,auth))requirePendingBase(row,current.pendingInstallation());
        else if(auth.credentialKeyId()!=null && !credentials.stillAuthorized(current.state(),auth))throw new SecurityException("registration revoked");
        return row;
    }
    private com.fasterxml.jackson.databind.node.ObjectNode manifestTree(RuntimeInstanceDO row) {
        try { return (com.fasterxml.jackson.databind.node.ObjectNode)json.readTree(row.getBootstrapManifest()); }
        catch(java.io.IOException|ClassCastException invalid) { throw new IllegalStateException("bootstrap manifest unavailable",invalid); }
    }

    public record PreparedCredential(
            String requestId, String managerCredential, Decimal credentialRevision, String state) {
        @Override
        public String toString() {
            return "PreparedCredential[REDACTED]";
        }
    }

    public record ActiveCredential(String requestId, Decimal credentialRevision, String state) {}

    /** Observation only: epoch zero is legal here, never an R1 command authorization. */
    public record ObservedControlFence(
            Decimal managerEpoch, Decimal desiredRevision, Decimal commitRevision) {}

    public record Status(
            ManagedProtocol.InstanceRef instanceRef,
            ObservedControlFence controlFence,
            String admissionState,
            String lifecycleState) {}

    public record InventoryReport(
            long managerEpoch,
            long observedRevision,
            String observedRelease,
            String lifecycleState,
            String resourceSummary, RuntimeReadinessVerifier.Readiness readiness) {
        public InventoryReport(long managerEpoch, long observedRevision, String observedRelease,
                String lifecycleState, String resourceSummary) {
            this(managerEpoch, observedRevision, observedRelease, lifecycleState, resourceSummary, null);
        }
    }

    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    public record InventoryAck(Decimal desiredRevision, boolean persisted, ManagedProtocol.ControlFence controlFence,
            String admissionState, String lifecycleState, List<Decimal> pendingWorkerIds) {
        public InventoryAck(Decimal desiredRevision, boolean persisted) { this(desiredRevision,persisted,null,null,null,null); }
    }

    private final RuntimeInstanceDao instances;
    private final ExecutorDao bindings;
    private final RuntimeCredentialService credentials;
    private final SecretCrypto keys;
    private final TokenService workerTokens;
    private final ManagedCompatibilityGate gate;
    private final PresenceManager presence;
    private final RuntimeReleaseController releases;
    private final ObjectMapper json = new ObjectMapper();
    private RuntimeReadinessVerifier readinessVerifier;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    public void setReadinessVerifier(RuntimeReadinessVerifier verifier) { readinessVerifier=verifier; }
    private ProviderBindingPolicy nativeProviderBindings;
    @org.springframework.beans.factory.annotation.Autowired private RuntimeInstanceOperationDao workerOperations;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    public void setNativeProviderBindings(ProviderBindingPolicy policy) { nativeProviderBindings=policy; }


    public RuntimeInstanceService(
            RuntimeInstanceDao instances,
            ExecutorDao bindings,
            RuntimeCredentialService credentials,
            SecretCrypto keys,
            TokenService workerTokens,
            ManagedCompatibilityGate gate,
            PresenceManager presence,
            RuntimeReleaseController releases) {
        this.instances = instances;
        this.bindings = bindings;
        this.credentials = credentials;
        this.keys = keys;
        this.workerTokens = workerTokens;
        this.gate = gate;
        this.presence = presence;
        this.releases = releases;
    }

    public void enabled() {
        gate.requireMode("managed");
    }

    @Transactional
    public InstanceRegistration register(
            RegistrationRequest request, AuthenticatedPrincipal principal) {
        enabled();
        RuntimeInstanceDO old =
                instances.findByInstallation(principal.tenantId, request.installationId);
        // Existing installation recovery always requires its original credential, never network
        // identity or a user replay.
        if (old != null) throw new IllegalStateException("installation already registered");
        RuntimeInstanceDO row = new RuntimeInstanceDO();
        row.setTenantId(principal.tenantId);
        row.setInstallationId(request.installationId);
        row.setDisplayName(request.displayName);
        row.setWorkspaceAuthorization(Long.toString(principal.workspaceId));
        row.setManagerEpoch(0L);
        row.setDesiredRevision(0L);
        row.setObservedRevision(0L);
        row.setCommitRevision(0L);
        row.setAdmissionState("CLOSED");
        row.setLifecycleState("REGISTERED");
        Credentials c = new Credentials(credentials.create(), null);
        row.setCredentialRef(encode(c));
        instances.insert(row);
        return new InstanceRegistration(
                Decimal.of(row.getId()),
                row.getInstallationId(),
                credentials.issue(
                        c.state,
                        principal.tenantId,
                        row.getId(),
                        principal.workspaceId,
                        Scope.REGISTRATION));
    }

    /** Retry only the same still-unexchanged public onboarding request. Existing
     * generic registration/recovery semantics remain unchanged. */
    @Transactional
    public InstanceRegistration registerOnboarding(RegistrationRequest request,AuthenticatedPrincipal principal,String requestId) {
        enabled();var old=instances.findByInstallation(principal.tenantId(),request.installationId());
        if(old==null) {var registration=register(request,principal);var row=instances.lockById(principal.tenantId(),registration.runtimeInstanceId().value());row.setResourceSummary("{\"onboardingRequestId\":\""+requestId+"\"}");save(row);return registration;}
        var row=instances.lockById(principal.tenantId(),old.getId());var c=decode(row);
        if(!Objects.equals(row.getWorkspaceAuthorization(),Long.toString(principal.workspaceId()))||!Objects.equals(row.getDisplayName(),request.displayName())||!Objects.equals(onboardingRequestId(row),requestId))throw new IllegalStateException("onboarding request changed");
        if(c.state.exchanged())throw new IllegalStateException("onboarding already exchanged; use original private installer request");
        return new InstanceRegistration(Decimal.of(row.getId()),row.getInstallationId(),credentials.issue(c.state,principal.tenantId(),row.getId(),principal.workspaceId(),Scope.REGISTRATION));
    }

    /** A copied bootstrap command carries only a short-lived, revocable registration ticket. */
    public static final class InitializationRequired extends IllegalStateException {
        public InitializationRequired() { super("instance already registered; generate a replacement initialization command"); }
    }
    public static final class EnrollmentSelectionChanged extends IllegalStateException {
        public EnrollmentSelectionChanged(String diagnostic) { super(diagnostic); }
    }

    @Transactional
    public InstanceRegistration bootstrapRegistration(AuthenticatedPrincipal actor, long id, String requestId, String os) {
        enabled(); validRequestId(requestId);
        var row = instances.lockById(actor.tenantId(), id);
        if (row == null || !Objects.equals(row.getWorkspaceAuthorization(), Long.toString(actor.workspaceId())))
            throw new SecurityException("instance not authorized");
        var current = decode(row);
        if (current.state().exchanged()) throw new InitializationRequired();
        try {
            var metadata = (com.fasterxml.jackson.databind.node.ObjectNode) json.readTree(Objects.toString(row.getResourceSummary(), "{}"));
            if (requestId.equals(metadata.path("bootstrapRequestId").asText())
                    && metadata.has("bootstrapOs") && !os.equals(metadata.path("bootstrapOs").asText()))
                throw new IllegalStateException("bootstrap operating system changed");
            if (!requestId.equals(metadata.path("bootstrapRequestId").asText())) {
                current = new Credentials(credentials.create(), null);
                row.setCredentialRef(encode(current));
                row.setBootstrapManifest(null);
                metadata.put("bootstrapOs", os);
                metadata.put("bootstrapRequestId", requestId);
                row.setResourceSummary(json.writeValueAsString(metadata));
                save(row);
            }
            return new InstanceRegistration(Decimal.of(id), row.getInstallationId(),
                    credentials.issue(current.state(), actor.tenantId(), id, actor.workspaceId(), Scope.REGISTRATION));
        } catch (java.io.IOException invalid) { throw new IllegalStateException("invalid bootstrap metadata", invalid); }
    }

    public Map<String,String> bootstrapIdentity(InstanceAuth auth, String os) {
        requireScope(auth, Scope.REGISTRATION);
        var row = requireInitial(auth, false);
        var current=decode(row);
        if(pendingInstallation(current,auth)) {
            var pending=current.pendingInstallation();if(!os.equals(pending.os()))throw new SecurityException("reinstallation operating system mismatch");
            return Map.of("installationId",pending.installationId(),"requestId",pending.requestId());
        }
        if (decode(row).state().exchanged()) throw new IllegalStateException("instance already registered");
        try {
            var metadata = json.readTree(Objects.toString(row.getResourceSummary(), "{}"));
            if (!os.equals(metadata.path("bootstrapOs").asText())) throw new SecurityException("bootstrap operating system mismatch");
            String requestId = metadata.path("bootstrapRequestId").asText();
            validRequestId(requestId);
            return Map.of("installationId", row.getInstallationId(), "requestId", requestId);
        } catch (java.io.IOException invalid) { throw new IllegalStateException("invalid bootstrap metadata", invalid); }
    }

    @Transactional
    public void freezeEnrollmentManifest(InstanceAuth auth, RuntimeReleaseController.SignedManifest candidate) {
        requireScope(auth, Scope.REGISTRATION);
        var row=requireInitial(auth,true);
        if(pendingInstallation(decode(row),auth)) {
            var root=manifestTree(row);var old=root.path(REINSTALL_MANIFEST);
            if(!old.isMissingNode() && !Objects.equals(json.convertValue(old,RuntimeReleaseController.SignedManifest.class),candidate))
                throw new EnrollmentSelectionChanged("reinstallation distribution changed; issue a new command");
            root.set(REINSTALL_MANIFEST,json.valueToTree(candidate));row.setBootstrapManifest(root.toString());save(row);return;
        }
        if(decode(row).state().exchanged())throw new IllegalStateException("instance already registered");
        if(row.getBootstrapManifest()!=null && !Objects.equals(manifest(row),candidate))
            throw new EnrollmentSelectionChanged("enrollment distribution changed; issue a new command");
        if(row.getBootstrapManifest()==null){row.setBootstrapManifest(manifestJson(candidate));save(row);}
    }

    private String onboardingRequestId(RuntimeInstanceDO row) {
        try {return json.readTree(Objects.toString(row.getResourceSummary(),"{}")).path("onboardingRequestId").asText("");}
        catch(java.io.IOException invalid){return "";}
    }

    public InstanceAuth authenticate(String token) {
        enabled();
        InstanceAuth a = credentials.address(token);
        RuntimeInstanceDO row = require(a, false);
        return credentials.authenticate(decode(row).state, token);
    }

    /** Path-specific authentication; a pending principal is unusable by require/ordinary routes. */
    public InstanceAuth authenticateActivation(String token) {
        enabled();
        InstanceAuth address = credentials.address(token);
        Credentials c = decode(requireAddress(address, false));
        try {
            return credentials.authenticate(c.state, token);
        } catch (SecurityException denied) {
            if (!validPendingBase(c)) throw denied;
            return credentials.authenticatePending(c.state, c.pending.next, token);
        }
    }

    private boolean validPendingBase(Credentials c) {
        return c.pending != null
                && c.pending.baseRevision == c.managerRevision
                && Objects.equals(c.pending.sourceKeyId, credentials.managerKeyId(c.state));
    }

    @Transactional
    public PreparedCredential prepareManager(
            InstanceAuth auth, String requestId, long expectedRevision) {
        requireScope(auth, Scope.MANAGER);
        validRequestId(requestId);
        RuntimeInstanceDO row = require(auth, true);
        Credentials c = decode(row);
        if (!Objects.equals(auth.credentialKeyId(), credentials.managerKeyId(c.state)))
            throw new SecurityException("current manager credential required for preparation");
        if (expectedRevision != c.managerRevision)
            throw new IllegalStateException("stale credential revision");
        long nextRevision = Math.addExact(expectedRevision, 1);
        if (c.lastActivation != null && Objects.equals(c.lastActivation.requestId, requestId))
            throw new IllegalStateException("credential request replay conflict");
        PendingManager pending = c.pending;
        if (pending != null) {
            if (!validPendingBase(c) || !Objects.equals(pending.requestId, requestId))
                throw new IllegalStateException("credential preparation conflict");
        } else {
            pending =
                    new PendingManager(
                            requestId,
                            expectedRevision,
                            auth.credentialKeyId(),
                            credentials.prepareManager());
            row.setCredentialRef(
                    encode(
                            new Credentials(
                                    c.state,
                                    c.exchangeRequestId,
                                    c.initialManagerCredential,
                                    c.managerRevision,
                                    c.rotationRequestId,
                                    c.rotationExpectedRevision,
                                    c.rotationWasRevocation,
                                    c.rotationSourceKeyId,
                                    pending,
                                    c.lastActivation)));
            save(row);
        }
        return new PreparedCredential(
                requestId,
                credentials.issuePending(
                        c.state,
                        pending.next,
                        auth.tenantId(),
                        auth.instanceId(),
                        auth.workspaceId()),
                Decimal.of(nextRevision),
                "PREPARED");
    }

    @Transactional
    public ActiveCredential activateManager(
            InstanceAuth auth, String requestId, long expectedRevision) {
        requireScope(auth, Scope.MANAGER);
        validRequestId(requestId);
        // Do not widen require(): pending credentials are accepted only at this exact transition.
        RuntimeInstanceDO row = requireAddress(auth, true);
        Credentials c = decode(row);
        boolean current =
                credentials.stillAuthorized(c.state, auth)
                        && Objects.equals(
                                auth.credentialKeyId(), credentials.managerKeyId(c.state));
        boolean pending =
                validPendingBase(c) && credentials.pendingAuthorized(c.pending.next, auth);
        if (!current && !pending)
            throw new SecurityException(
                    "current or pending manager credential required for activation");
        if (c.lastActivation != null && Objects.equals(c.lastActivation.requestId, requestId)) {
            if (!current
                    || c.lastActivation.baseRevision != expectedRevision
                    || c.lastActivation.nextRevision != c.managerRevision)
                throw new IllegalStateException("credential activation replay conflict");
            return new ActiveCredential(requestId, Decimal.of(c.managerRevision), "ACTIVE");
        }
        if (!validPendingBase(c)
                || expectedRevision != c.managerRevision
                || !Objects.equals(c.pending.requestId, requestId))
            throw new IllegalStateException("credential activation conflict");
        long nextRevision = Math.addExact(expectedRevision, 1);
        State next = credentials.activateManager(c.state, c.pending.next);
        row.setCredentialRef(
                encode(
                        new Credentials(
                                next,
                                c.exchangeRequestId,
                                c.initialManagerCredential,
                                nextRevision,
                                null,
                                null,
                                null,
                                null,
                                null,
                                new LastActivation(requestId, expectedRevision, nextRevision))));
        save(row);
        return new ActiveCredential(requestId, Decimal.of(nextRevision), "ACTIVE");
    }

    public Status status(InstanceAuth auth) {
        requireScope(auth, Scope.MANAGER);
        RuntimeInstanceDO row = require(auth, false);
        return new Status(
                new ManagedProtocol.InstanceRef(
                        row.getInstallationId(),
                        Decimal.of(row.getId()),
                        Decimal.of(row.getTenantId()),
                        Decimal.of(Long.parseLong(row.getWorkspaceAuthorization()))),
                new ObservedControlFence(
                        Decimal.of(row.getManagerEpoch()),
                        Decimal.of(row.getDesiredRevision()),
                        Decimal.of(row.getCommitRevision())),
                row.getAdmissionState(),
                row.getLifecycleState());
    }

    @Transactional
    public InitialAuthorization exchange(
            InstanceAuth auth, String requestId, String os, String arch) {
        requireScope(auth, Scope.REGISTRATION);
        validRequestId(requestId);
        RuntimeInstanceDO row = requireInitial(auth, true);
        Credentials c = decode(row);
        if(pendingInstallation(c,auth)) {
            var pending=c.pendingInstallation();requirePendingBase(row,pending);
            if(!Objects.equals(requestId,pending.requestId()) || !Objects.equals(os,pending.os()))throw new SecurityException("reinstallation request mismatch");
            var candidate=manifestTree(row).get(REINSTALL_MANIFEST);
            if(candidate==null)throw new IllegalStateException("reinstallation enrollment required");
            RuntimeReleaseController.SignedManifest target;
            try {target=json.treeToValue(candidate,RuntimeReleaseController.SignedManifest.class);}
            catch(java.io.IOException invalid){throw new IllegalStateException("invalid reinstallation manifest",invalid);}
            if(!os.equals(target.os()) || !arch.equals(target.arch()))throw new SecurityException("reinstallation platform mismatch");
            if(reinstallationReconciler==null)throw new IllegalStateException("reinstallation reconciliation unavailable");
            reinstallationReconciler.replaceIdleInstallation(row,pending.installationId());
            var exchanged=credentials.exchanged(pending.state());
            var initial=credentials.issue(exchanged,auth.tenantId(),auth.instanceId(),auth.workspaceId(),Scope.MANAGER);
            row.setCredentialRef(encode(new Credentials(exchanged,requestId,initial,0,null,null,null,null)));
            row.setBootstrapManifest(manifestJson(target));row.setDesiredRelease(target.releaseKey());
            row.setObservedRelease(null);row.setLifecycleState("REGISTERED");row.setAdmissionState("CLOSED");
            row.setResourceSummary("{}");row.setLastSeen(null);
            save(row);c=decode(row);
        }
        if (c.state.exchanged() && !Objects.equals(c.exchangeRequestId, requestId))
            throw new SecurityException("registration already exchanged");
        if (!c.state.exchanged()) {
            var manifest = row.getBootstrapManifest()==null
                    ? releases.recommended(os,arch) : manifest(row);
            if(!Objects.equals(os,manifest.os()) || !Objects.equals(arch,manifest.arch()))
                throw new SecurityException("enrollment platform mismatch");
            State exchanged = credentials.exchanged(c.state);
            String initialManager =
                    credentials.issue(
                            exchanged,
                            auth.tenantId(),
                            auth.instanceId(),
                            auth.workspaceId(),
                            Scope.MANAGER);
            c = new Credentials(exchanged, requestId, initialManager, 0, null, null, null, null);
            row.setBootstrapManifest(manifestJson(manifest));
            row.setDesiredRelease(manifest.releaseKey());
            row.setCredentialRef(encode(c));
            save(row);
        }
        return new InitialAuthorization(
                Decimal.of(row.getId()),
                credentials.issue(
                        c.state, auth.tenantId(), row.getId(), auth.workspaceId(), Scope.BOOTSTRAP),
                c.initialManagerCredential,
                manifest(row));
    }

    public Object bootstrap(InstanceAuth auth) {
        requireScope(auth, Scope.BOOTSTRAP);
        Credentials c = decode(require(auth, false));
        if (!c.state.exchanged() || require(auth, false).getBootstrapManifest() == null)
            throw new SecurityException("registration not exchanged");
        return manifest(require(auth, false));
    }

    @Transactional
    public String rotateManager(InstanceAuth auth, boolean revokePrevious) {
        Credentials current = decode(require(auth, true));
        return rotateManager(
                        auth, UUID.randomUUID().toString(), current.managerRevision, revokePrevious)
                .managerCredential;
    }

    @Transactional
    public ManagerAuthorization rotateManager(
            InstanceAuth auth, String requestId, long expectedRevision, boolean revokePrevious) {
        requireScope(auth, Scope.MANAGER);
        validRequestId(requestId);
        RuntimeInstanceDO row = require(auth, true);
        Credentials c = decode(row);
        boolean currentKey =
                Objects.equals(auth.credentialKeyId(), credentials.managerKeyId(c.state));
        if (Objects.equals(requestId, c.rotationRequestId)) {
            if (!Objects.equals(c.rotationExpectedRevision, expectedRevision)
                    || !Objects.equals(c.rotationWasRevocation, revokePrevious)
                    || !(currentKey
                            || Objects.equals(auth.credentialKeyId(), c.rotationSourceKeyId)))
                throw new IllegalStateException("rotation replay conflict");
            return new ManagerAuthorization(
                    credentials.issue(
                            c.state,
                            auth.tenantId(),
                            auth.instanceId(),
                            auth.workspaceId(),
                            Scope.MANAGER),
                    Decimal.of(c.managerRevision));
        }
        if (expectedRevision != c.managerRevision)
            throw new IllegalStateException("stale credential revision");
        if (!currentKey || auth.previousManager())
            throw new SecurityException("current manager credential required for rotation");
        State next =
                revokePrevious
                        ? credentials.revokePreviousManager(c.state)
                        : credentials.rotateManager(c.state);
        long revision = Math.addExact(c.managerRevision, 1);
        row.setCredentialRef(
                encode(
                        new Credentials(
                                next,
                                c.exchangeRequestId,
                                c.initialManagerCredential,
                                revision,
                                requestId,
                                expectedRevision,
                                revokePrevious,
                                auth.credentialKeyId())));
        save(row);
        return new ManagerAuthorization(
                credentials.issue(
                        next,
                        auth.tenantId(),
                        auth.instanceId(),
                        auth.workspaceId(),
                        Scope.MANAGER),
                Decimal.of(revision));
    }

    @Transactional
    public ManagedProtocol.ControlFence adoptManager(InstanceAuth auth, long expectedEpoch) {
        requireScope(auth, Scope.MANAGER);
        RuntimeInstanceDO row = require(auth, true);
        if (expectedEpoch < 0
                || instances.compareAndSetManagerEpoch(
                                auth.tenantId(), auth.instanceId(), expectedEpoch)
                        != 1) throw new IllegalStateException("stale manager epoch");
        row.setManagerEpoch(expectedEpoch + 1);
        row.setAdmissionState("CLOSED");
        row.setLastSeen(new Date());
        save(row);
        // Authenticated connectivity is observable before potentially slow release/readiness
        // verification. Presence alone never grants execution admission.
        presence.recordRuntimeManagerPresence(
                auth.tenantId(), auth.instanceId(), row.getManagerEpoch());
        if(runtimeStatusPublisher!=null) runtimeStatusPublisher.changed(row);
        return new ManagedProtocol.ControlFence(
                Decimal.of(row.getManagerEpoch()),
                Decimal.of(row.getDesiredRevision()),
                Decimal.of(row.getCommitRevision()));
    }

    @Transactional
    public void disconnectManager(InstanceAuth auth, long managerEpoch) {
        requireScope(auth, Scope.MANAGER);
        RuntimeInstanceDO row = require(auth, true);
        if (managerEpoch <= 0 || managerEpoch != row.getManagerEpoch())
            throw new IllegalStateException("stale manager epoch");
        // Retire this epoch so an inventory request already in flight cannot
        // resurrect presence after the shutdown callback wins the row lock.
        if (instances.compareAndSetManagerEpoch(auth.tenantId(), auth.instanceId(), managerEpoch) != 1)
            throw new IllegalStateException("stale manager epoch");
        row.setManagerEpoch(Math.addExact(managerEpoch, 1));
        presence.unregisterRuntimeManagerPresence(auth.tenantId(), auth.instanceId(), managerEpoch);
        row.setAdmissionState("CLOSED");
        if (!"STOPPED".equals(row.getLifecycleState())) row.setLifecycleState("OFFLINE");
        save(row);
        if(runtimeStatusPublisher!=null) runtimeStatusPublisher.changed(row);
    }

    public ManagedProtocol.DesiredSnapshot desiredSnapshot(
            InstanceAuth auth, long revision, String pageToken) {
        requireScope(auth, Scope.MANAGER);
        RuntimeInstanceDO row = require(auth, false);
        long after = 0;
        if (pageToken != null && !pageToken.isEmpty()) {
            String[] parts = pageToken.split(":", -1);
            if (parts.length != 2
                    || !parts[0].equals(Long.toString(revision))
                    || !parts[1].matches("0|[1-9][0-9]{0,18}"))
                throw new IllegalArgumentException("invalid snapshot cursor");
            after = Long.parseLong(parts[1]);
        }
        if ((pageToken == null || pageToken.isEmpty()) && revision == 0)
            revision = row.getDesiredRevision();
        if (revision != row.getDesiredRevision())
            throw new IllegalStateException("snapshot revision changed; restart pagination");
        List<ExecutorDO> page =
                bindings.listManagedSnapshotByInstance(
                        auth.tenantId(), auth.instanceId(), after, 101);
        boolean more = page.size() > 100;
        if (more) page = page.subList(0, 100);
        List<ManagedProtocol.BindingSpec> specs = new ArrayList<>();
        List<Decimal> tombstones = new ArrayList<>();
        for (ExecutorDO b : page) {
            if (Integer.valueOf(1).equals(b.getIsDeleted())) {
                tombstones.add(Decimal.of(b.getId()));
                continue;
            }
            specs.add(
                    new ManagedProtocol.BindingSpec(
                            Decimal.of(b.getId()),
                            Decimal.of(b.getAgentId()),
                            Decimal.of(b.getConfigVersion()),
                            b.getProviderId(),
                            ManagedBindingConfiguration.managerState(b.getDesiredState()),
                            row.getDesiredRelease(),
                            "binding:" + b.getId() + ":" + b.getConfigVersion()));
        }
        RuntimeInstanceDO check = require(auth, false);
        if (!Objects.equals(check.getDesiredRevision(), row.getDesiredRevision()))
            throw new IllegalStateException("snapshot revision changed; restart pagination");
        return new ManagedProtocol.DesiredSnapshot(
                Decimal.of(revision),
                List.copyOf(specs),
                List.copyOf(tombstones),
                more ? revision + ":" + page.get(page.size() - 1).getId() : null);
    }

    /** Frozen deployment facts never contain tokenRef or decrypted credentials. */
    public List<Map<String, Object>> deploymentInventory(InstanceAuth auth) {
        requireScope(auth, Scope.MANAGER);
        require(auth, false);
        List<Map<String, Object>> inventory = new ArrayList<>();
        int deploymentBytes = 2;
        long after = 0;
        while (true) {
            var page =
                    bindings.listManagedByInstance(auth.tenantId(), auth.instanceId(), after, 100);
            for (var binding : page) {
                var item = new LinkedHashMap<String, Object>();
                item.put("executorId", Long.toString(binding.getId()));
                item.put("workerGeneration", Long.toString(binding.getWorkerGeneration()));
                item.put("configVersion", Integer.toString(binding.getConfigVersion()));
                item.put("providerId", binding.getProviderId());
                item.put("providerIdentity", ProviderBindingPolicy.identity(binding));
                item.put("desiredState", ManagedBindingConfiguration.managerState(binding.getDesiredState()));
                item.put("launchConfig", binding.getLaunchConfig());
                try {
                    deploymentBytes =
                            Math.addExact(
                                    deploymentBytes,
                                    utf8Bytes(json.writeValueAsString(item))
                                            + (inventory.isEmpty() ? 0 : 1));
                } catch (java.io.IOException e) {
                    throw new IllegalStateException("deployment encoding unavailable");
                }
                if (deploymentBytes > 4 * 1024 * 1024)
                    throw new IllegalStateException(
                            "deployment inventory exceeds frozen byte budget");
                inventory.add(item);
                if (inventory.size() > 10000)
                    throw new IllegalStateException("instance inventory limit");
                after = binding.getId();
            }
            if (page.size() < 100) return List.copyOf(inventory);
        }
    }

    /**
     * Secret-bearing authorized config channel only; never use this return value in snapshots/logs.
     */
    public BindingAuthorization bindingAuthorization(InstanceAuth auth, long executorId) {
        requireScope(auth, Scope.MANAGER);
        require(auth, false);
        ExecutorDO b = bindings.findManagedById(auth.tenantId(), executorId);
        if (b == null
                || !"managed".equals(b.getManagementMode())
                || !Objects.equals(b.getRuntimeInstanceId(), auth.instanceId()))
            throw new SecurityException("binding not authorized");
        String credential = workerTokens.resolve(b.getTokenRef());
        if (credential == null || credential.isBlank())
            throw new SecurityException("worker credential unavailable");
        return new BindingAuthorization(
                Decimal.of(executorId), Decimal.of(b.getWorkerGeneration()), credential);
    }

    private QcaBindingService qcaBindings;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    public void setQcaBindings(QcaBindingService value) { qcaBindings=value; }

    /** Only new Managers opt into authenticated P5 identity; no legacy account inference. */
    public NativeBindingAuthorization nativeBindingAuthorization(InstanceAuth auth, long executorId) {
        return nativeBindingAuthorizationCurrent(auth,executorId,null);
    }
    private NativeBindingAuthorization nativeBindingAuthorizationCurrent(InstanceAuth auth, long executorId, String expectedRef) {
        requireScope(auth, Scope.MANAGER);
        var instance=require(auth, false);
        ExecutorDO binding=bindings.findManagedById(auth.tenantId(),executorId);
        if(binding==null || !Objects.equals(binding.getId(),executorId)
                || !Objects.equals(binding.getTenantId(),auth.tenantId())
                || !"managed".equals(binding.getManagementMode())
                || !Objects.equals(binding.getRuntimeInstanceId(),auth.instanceId())
                || !Integer.valueOf(0).equals(binding.getIsDeleted())
                || binding.getWorkerGeneration()==null || binding.getWorkerGeneration()<=0
                || !ProviderBindingPolicy.acceptsContinuation(binding) && !stoppedRestartConfiguration(instance,binding,expectedRef))
            throw new SecurityException("binding not authorized");
        ProviderBindingPolicy.ProviderConfig provider;
        try { provider=ProviderBindingPolicy.identity(binding); }
        catch(ProviderBindingPolicy.SessionIdentityMismatch malformed) { throw new SecurityException("provider identity unavailable"); }
        if(provider==null || !Objects.equals(binding.getProviderId(),provider.providerId()))
            throw new SecurityException("provider identity unavailable");
        if(nativeProviderBindings==null) throw new ManagedCompatibilityGate.Unavailable("provider policy unavailable");
        if(!nativeProviderBindings.verified(provider)) throw new SecurityException("provider identity unavailable");
        // All four returned values come from the same current binding row; subsequent native
        // admit/renew independently locks/revalidates that exact generation/token/provider identity.
        String credential=workerTokens.resolve(binding.getTokenRef());
        if(credential==null || credential.isBlank()) throw new SecurityException("worker credential unavailable");
        if (expectedRef != null) {
            var applied=ManagedBindingConfiguration.of(binding);
            if (!Objects.equals(expectedRef,applied.configRef())) throw new IllegalStateException("binding configuration changed");
            return new NativeBindingAuthorization(Decimal.of(executorId),Decimal.of(binding.getWorkerGeneration()),credential,
                    provider,applied.configVersion(),applied.configRef(),applied.configSha256(),applied.configJson(),qcaCredentials(binding,provider));
        }
        return new NativeBindingAuthorization(Decimal.of(executorId),Decimal.of(binding.getWorkerGeneration()),credential,provider,
                null,null,null,null,qcaCredentials(binding,provider));
    }

    private QcaBindingService.ProviderCredentials qcaCredentials(ExecutorDO binding, ProviderBindingPolicy.ProviderConfig provider) {
        if(!"qca".equals(provider.providerId())) return null;
        if(qcaBindings==null) throw new SecurityException("QCA credential authority unavailable");
        return qcaBindings.credentialsForBinding(binding,provider);
    }

    /** Read-only source preflight for the existing explicit actor restart, never execution admission. */
    private boolean stoppedRestartConfiguration(RuntimeInstanceDO instance,ExecutorDO binding,String expectedRef) {
        if(expectedRef==null || !"STOPPED".equals(binding.getDesiredState()) || workerOperations==null
                || instance.getActiveOperationId()==null || !ManagedWorkerObservation.started(instance,binding))return false;
        try {
            var config=ManagedBindingConfiguration.of(binding);
            if(!expectedRef.equals(config.configRef()))return false;
            requireCanonicalWorkspaceRoot(instance,binding,ExecutorLaunchConfigService.parse(binding.getLaunchConfig()).workspaceRoot);
            var op=workerOperations.findById(instance.getTenantId(),instance.getId(),instance.getActiveOperationId());
            if(op==null || !Objects.equals(op.getId(),instance.getActiveOperationId()) || !Objects.equals(op.getTenantId(),instance.getTenantId())
                    || !Objects.equals(op.getRuntimeInstanceId(),instance.getId()) || !"RESTART".equals(op.getOperationType())
                    || !Set.of("REQUESTED","STAGING","WAITING_FOR_IDLE","DRAINING","SWITCHING","VERIFYING").contains(op.getPhase())
                    || op.getFrozenInventory()==null || utf8Bytes(op.getFrozenInventory())>4*1024*1024)return false;
            var frozen=json.readTree(op.getFrozenInventory());
            var deployments=frozen.path("deployments");
            if(!deployments.isArray() || deployments.size()!=1)return false;
            var deployment=deployments.get(0);
            if(!Long.toString(binding.getId()).equals(deployment.path("executorId").asText())
                    || !Long.toString(binding.getWorkerGeneration()).equals(deployment.path("workerGeneration").asText())
                    || !Integer.toString(binding.getConfigVersion()).equals(deployment.path("configVersion").asText()))return false;
            // A directory may change before actor intent is frozen, but this preflight must not
            // expose a different protected configuration under the same version afterwards.
            var frozenBinding=new ExecutorDO();frozenBinding.setId(binding.getId());frozenBinding.setConfigVersion(binding.getConfigVersion());
            frozenBinding.setLaunchConfig(deployment.path("launchConfig").asText(null));
            if(!config.configSha256().equals(ManagedBindingConfiguration.of(frozenBinding).configSha256()))return false;
            var scope=json.treeToValue(frozen.path("workerTransition"),RuntimeWorkerLifecycleService.Scope.class);
            return "STOPPED".equals(scope.sourceDesiredState()) && Set.of("RUNNING","NO_NEW_ASSIGNMENTS").contains(scope.targetDesiredState())
                    && scope.targetExecutorId().value()==binding.getId() && scope.expectedGeneration().value()==binding.getWorkerGeneration()
                    && scope.expectedConfigVersion().value()==binding.getConfigVersion();
        } catch(java.io.IOException|RuntimeException invalid) {return false;}
    }

    /** Exact current configuration opt-in; stale desired pages cannot authorize another payload. */
    public NativeBindingAuthorization nativeBindingAuthorization(InstanceAuth auth, long executorId, String configRef) {
        return nativeBindingAuthorizationCurrent(auth,executorId,Objects.requireNonNull(configRef));
    }

    @Transactional
    public InventoryAck reportInventory(InstanceAuth auth, InventoryReport report) {
        requireScope(auth, Scope.MANAGER);
        RuntimeInstanceDO row = require(auth, true);
        if (report.managerEpoch != row.getManagerEpoch()
                || report.observedRevision < row.getObservedRevision()
                || report.observedRevision > row.getDesiredRevision())
            throw new IllegalStateException("stale inventory");
        if (!Set.of("RECOVERING", "READY", "DEGRADED", "OFFLINE").contains(report.lifecycleState)
                || report.resourceSummary == null
                || utf8Bytes(report.resourceSummary) > 16384)
            throw new IllegalArgumentException("invalid inventory");
        // Presence is ephemeral; no unbounded heartbeat rows. Manager disappearance never fails a
        // live execution.
        boolean wasOnline=presence.runtimeManagerOnline(auth.tenantId(), auth.instanceId());
        presence.recordRuntimeManagerPresence(
                auth.tenantId(), auth.instanceId(), report.managerEpoch);
        String previousCapabilities=row.getCapabilities();
        boolean ready=false;
        List<Decimal> pending = null;
        if (report.readiness()!=null && readinessVerifier!=null
                && report.observedRevision()==row.getDesiredRevision()
                && Objects.equals(report.observedRelease(),row.getDesiredRelease())) {
            try {
                pending = readinessVerifier.verify(row,auth,report.readiness());
                ManagedWorkerObservation.roots(row,report.readiness().workers());
                ready=true;
            }
            catch (SecurityException unavailable) { /* Fail closed without revoking ongoing execution leases. */ }
        }
        String admission=ready?"OPEN":"CLOSED";
        String lifecycle=ready?"READY":("STOPPED".equals(row.getLifecycleState())?"STOPPED":
                report.readiness()!=null?"DEGRADED":report.lifecycleState());
        String resourceSummary=observedResourceSummary(report,ready,admission);
        boolean changed = !Objects.equals(row.getObservedRevision(),report.observedRevision())
                || !Objects.equals(row.getObservedRelease(),report.observedRelease())
                || !Objects.equals(row.getLifecycleState(),lifecycle)
                || !Objects.equals(row.getAdmissionState(),admission) || !Objects.equals(previousCapabilities,row.getCapabilities())
                || !Objects.equals(installationProjection(row.getResourceSummary()),installationProjection(resourceSummary))
                || report.readiness()!=null && !Objects.equals(resourceProjection(row.getResourceSummary()),resourceProjection(resourceSummary));
        boolean due=row.getLastSeen()==null || System.currentTimeMillis()-row.getLastSeen().getTime()>=30000;
        if(changed || due) {
            row.setObservedRevision(report.observedRevision()); row.setObservedRelease(report.observedRelease());
            row.setLifecycleState(lifecycle); row.setAdmissionState(admission);
            row.setResourceSummary(resourceSummary); row.setLastSeen(new Date()); save(row);
        }
        if((changed || !wasOnline) && runtimeStatusPublisher!=null) runtimeStatusPublisher.changed(row);
        if(report.readiness()==null) return new InventoryAck(Decimal.of(row.getDesiredRevision()),changed||due);
        return new InventoryAck(Decimal.of(row.getDesiredRevision()),changed||due,
                new ManagedProtocol.ControlFence(Decimal.of(row.getManagerEpoch()),Decimal.of(row.getDesiredRevision()),Decimal.of(row.getCommitRevision())),
                admission,lifecycle,ready && pending!=null && !pending.isEmpty() ? pending : null);
    }

    private String observedResourceSummary(InventoryReport report, boolean ready, String admission) {
        if(report.readiness()==null) return report.resourceSummary(); // Preserve the existing opaque legacy path.
        try {
            var value=json.readTree(report.resourceSummary());
            if(!(value instanceof ObjectNode summary)) return report.resourceSummary();
            String reason=summary.path("reasonCode").asText("");
            String blocked=summary.path("blocked").path("code").asText("");
            if("CAPACITY_EXHAUSTED".equals(reason)) summary.remove("reasonCode");
            if("CAPACITY_EXHAUSTED".equals(blocked) && summary.path("blocked") instanceof ObjectNode node) node.remove("code");
            String sanitized=json.writeValueAsString(summary);
            boolean full=false;
            if(ready) {
                var resources=report.readiness().resources(); // Entire proof was validated above.
                for(String key:List.of("localProcessSlots","remoteSessions","toolSlots","eventBufferBytes","diskBytes")) {
                    long max=resources.path("capacity").path(key).longValue();
                    full |= max>0 && resources.path("occupied").path(key).longValue()>=max;
                }
            }
            // A resource dimension at its limit is diagnostic, not an admission decision.
            // Preserve more specific existing reasons; never manufacture an actual dispatch wait.
            if(full && (reason.isBlank() || "CAPACITY_EXHAUSTED".equals(reason))
                    && (blocked.isBlank() || "CAPACITY_EXHAUSTED".equals(blocked))) summary.put("reasonCode","CAPACITY_EXHAUSTED");
            summary.put("admissionState",admission);
            String projected=json.writeValueAsString(summary);
            // If an opaque payload already fills the envelope, retain its fields without
            // resurrecting capacity tags removed from the current observation where it fits.
            // Numeric normalization can expand even the sanitized payload: preserve the
            // original bounded opaque report in that exceptional case, without data loss.
            return utf8Bytes(projected)<=16384?projected:
                    utf8Bytes(sanitized)<=16384?sanitized:report.resourceSummary();
        } catch(java.io.IOException invalid) { return report.resourceSummary(); }
    }
    private JsonNode installationProjection(String value) {
        try { var summary=json.readTree(Objects.toString(value,"{}"));return summary==null?json.createObjectNode():summary.path("installation"); }
        catch(java.io.IOException invalid) { return json.createObjectNode(); }
    }
    private JsonNode resourceProjection(String value) {
        try {
            var summary=json.readTree(Objects.toString(value,"{}"));
            return json.createArrayNode().add(summary.path("admissionState").asText(""))
                    .add(summary.path("reasonCode").asText(summary.path("blocked").path("code").asText("")))
                    .add(summary.path("machine")).add(summary.path("independentWorkerStartup"))
                    .add(summary.path("independentWorkerRemoval"));
        } catch(java.io.IOException invalid) { return json.createArrayNode(); }
    }

    /** Validate intent against the existing observed host. The Manager verifies the host filesystem before a restart. */
    public void requireCanonicalWorkspaceRoot(RuntimeInstanceDO instance,ExecutorDO binding,String proposed) {
        if(proposed==null || proposed.isBlank())return;
        String source = ManagedWorkerObservation.root(instance,binding);
        if (source == null || !ManagedWorkerObservation.validWorkspaceTarget(source, proposed))
            throw com.aliyun.autowonder.common.error.BizException.keyed(com.aliyun.autowonder.common.error.ErrorCode.PARAM_INVALID,
                    "runtime.control.workspace_static_incompatible",null,"managed workspace must be an absolute directory on the observed host");
    }

    public RuntimeInstanceDO require(InstanceAuth auth, boolean lock) {
        RuntimeInstanceDO row = requireAddress(auth, lock);
        if (auth.credentialKeyId() != null && !credentials.stillAuthorized(decode(row).state, auth))
            throw new SecurityException("runtime credential revoked");
        return row;
    }

    RuntimeInstanceOperationDO managerStagingTarget(InstanceAuth auth, String digest) {
        requireScope(auth, Scope.MANAGER);
        var instance = require(auth, false);
        var active = instance.getActiveOperationId();
        if (active == null) return null;
        var op = workerOperations.findById(auth.tenantId(), auth.instanceId(), active);
        return op != null && active.equals(op.getId())
                && Objects.equals(op.getTenantId(), auth.tenantId())
                && Objects.equals(op.getRuntimeInstanceId(), auth.instanceId())
                && "UPGRADE".equals(op.getOperationType()) && "STAGING".equals(op.getPhase())
                && digest.equals(op.getTargetDigest()) ? op : null;
    }

    private RuntimeInstanceDO requireAddress(InstanceAuth auth, boolean lock) {
        enabled();
        RuntimeInstanceDO row =
                lock
                        ? instances.lockById(auth.tenantId(), auth.instanceId())
                        : instances.findById(auth.tenantId(), auth.instanceId());
        if (row == null || "DELETED".equals(row.getLifecycleState())
                || !Objects.equals(
                        row.getWorkspaceAuthorization(), Long.toString(auth.workspaceId())))
            throw new SecurityException("instance not authorized");
        return row;
    }

    public List<RuntimeInstanceDO> list(AuthenticatedPrincipal principal, long after) {
        enabled();
        if (after < 0) throw new IllegalArgumentException("invalid cursor");
        // bounded keyset page; management response deliberately excludes credentials
        return instances.listByTenant(principal.tenantId, after, 100).stream()
                .filter(
                        r ->
                                Objects.equals(
                                        r.getWorkspaceAuthorization(),
                                        Long.toString(principal.workspaceId)))
                .map(row -> {
                    row.setRegistrationExchanged(registrationExchanged(row));
                    row.setCredentialRef(null);
                    return row;
                })
                .toList();
    }

    static int utf8Bytes(String value) {
        return value.getBytes(java.nio.charset.StandardCharsets.UTF_8).length;
    }

    void save(RuntimeInstanceDO row) {
        save(row, row.getDesiredRevision());
    }

    void save(RuntimeInstanceDO row, long expectedRevision) {
        if (instances.updateState(row, row.getManagerEpoch(), expectedRevision) != 1)
            throw new IllegalStateException("instance changed");
    }

    public RuntimeReleaseController.SignedManifest manifest(RuntimeInstanceDO row) {
        try {
            var root=manifestTree(row);root.remove(REINSTALL_MANIFEST);
            return json.treeToValue(root,RuntimeReleaseController.SignedManifest.class);
        } catch (Exception e) {
            throw new IllegalStateException("bootstrap manifest unavailable");
        }
    }

    private String manifestJson(Object manifest) {
        try {
            String value = json.writeValueAsString(manifest);
            // npm metadata carries the full signed component list of the published tarball.
            long limit = releases.usesNpmRegistry() ? NpmRuntimeReleaseReader.METADATA_LIMIT : 256 * 1024;
            if (utf8Bytes(value) > limit)
                throw new IllegalArgumentException("bootstrap manifest too large");
            return value;
        } catch (java.io.IOException e) {
            throw new IllegalArgumentException("invalid manifest");
        }
    }

    /** Public observation only; decrypt through the same SecretCrypto path used by authentication. */
    Boolean registrationExchanged(RuntimeInstanceDO row) {
        if (row.getRegistrationExchanged() != null) return row.getRegistrationExchanged();
        if (row.getCredentialRef() == null) return null;
        try { var state=decode(row).state(); return state==null?null:state.exchanged(); }
        catch (SecurityException unavailable) { return null; }
    }

    private Credentials decode(RuntimeInstanceDO row) {
        try {
            if (row.getCredentialRef() == null || utf8Bytes(row.getCredentialRef()) > 16384)
                throw new SecurityException();
            String plain = keys.decrypt(row.getCredentialRef());
            if (utf8Bytes(plain) > 8192) throw new SecurityException();
            return json.readValue(plain, Credentials.class);
        } catch (Exception e) {
            throw new SecurityException("runtime credential unavailable");
        }
    }

    private String encode(Credentials c) {
        try {
            String plain = json.writeValueAsString(c);
            if (utf8Bytes(plain) > 8192) throw new IllegalArgumentException();
            String encrypted = keys.encrypt(plain);
            if (utf8Bytes(encrypted) > 16384) throw new IllegalArgumentException();
            return encrypted;
        } catch (Exception e) {
            throw new IllegalStateException("runtime credential storage unavailable");
        }
    }

    static void requireScope(InstanceAuth auth, Scope scope) {
        if (auth == null || auth.scope() != scope)
            throw new SecurityException("runtime scope denied");
    }

    static void validRequestId(String id) {
        if (id == null || !id.matches("[A-Za-z0-9_-]{1,128}"))
            throw new IllegalArgumentException("invalid requestId");
    }
}
