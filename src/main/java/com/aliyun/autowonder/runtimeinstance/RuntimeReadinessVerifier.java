package com.aliyun.autowonder.runtimeinstance;

import static com.aliyun.autowonder.runtimeinstance.ManagedProtocol.*;

import com.aliyun.autowonder.executor.*;
import com.aliyun.autowonder.websocket.PresenceManager;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import java.util.*;

/** Consumes the authenticated Manager's bounded R6/private Worker/R7 projection.
 * Heartbeat lifecycle text is never evidence of admission. No continuing execution is changed here.
 */
@Component
public final class RuntimeReadinessVerifier {
    public record AppliedWorker(WorkerSnapshot snapshot, Decimal configVersion, String configRef, String configSha256) {}
    public record Readiness(InstanceRef instanceRef, ControlFence controlFence, BootRecord bootRecord,
            List<AppliedWorker> workers, JsonNode resources, JsonNode proxy) {}
    private final RuntimeInstanceOperationDao operations;
    private final ExecutorDao bindings;
    private final ExecutorRegistry registry;
    private final PresenceManager presence;
    private final ProviderBindingPolicy providers;
    private final JdbcTemplate jdbc;
    private static final ObjectMapper json = new ObjectMapper().setSerializationInclusion(
            com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL);
    public RuntimeReadinessVerifier(RuntimeInstanceOperationDao operations, ExecutorDao bindings,
            ExecutorRegistry registry, PresenceManager presence, ProviderBindingPolicy providers, JdbcTemplate jdbc) {
        this.operations=operations; this.bindings=bindings; this.registry=registry;
        this.presence=presence; this.providers=providers; this.jdbc=jdbc;
    }
    private com.aliyun.autowonder.executor.ExecutorConcurrencyPolicy concurrencyPolicy;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setConcurrencyPolicy(com.aliyun.autowonder.executor.ExecutorConcurrencyPolicy policy) { concurrencyPolicy=policy; }
    static boolean independentStartup(RuntimeInstanceDO row) {
        return advertises(row, "independentWorkerStartup");
    }

    // Older Managers reject a changed tombstone list at the same revision.
    public static boolean independentRemoval(RuntimeInstanceDO row) {
        return "READY".equals(row.getLifecycleState()) && "OPEN".equals(row.getAdmissionState())
                && row.getActiveOperationId() == null && row.getDesiredRevision() != null
                && row.getDesiredRevision().equals(row.getObservedRevision())
                && advertises(row, "independentWorkerRemoval");
    }

    private static boolean advertises(RuntimeInstanceDO row, String capability) {
        try {
            var flag = json.readTree(Objects.toString(row.getResourceSummary(), "{}"))
                    .path(capability);
            return flag.isBoolean() && flag.booleanValue();
        } catch (java.io.IOException | RuntimeException invalid) {
            return false;
        }
    }

    private static boolean firstStart(ExecutorDO binding) {
        return binding.getObservedConfigVersion() == null && Long.valueOf(1).equals(binding.getWorkerGeneration())
                && "READY".equals(binding.getDesiredState());
    }

    /** Caller holds runtime_instance FOR UPDATE, then locks bindings before observing versions. */
    public List<Decimal> verify(RuntimeInstanceDO row, RuntimeCredentialService.InstanceAuth auth, Readiness proof) {
        try {
            if (proof == null || json.writeValueAsBytes(proof).length > 1024*1024) deny();
            var ref=new InstanceRef(row.getInstallationId(),Decimal.of(row.getId()),Decimal.of(row.getTenantId()),Decimal.of(auth.workspaceId()));
            var fence=new ControlFence(Decimal.of(row.getManagerEpoch()),Decimal.of(row.getDesiredRevision()),Decimal.of(row.getCommitRevision()));
            if (!ref.equals(proof.instanceRef()) || !fence.equals(proof.controlFence())
                    || row.getManagerEpoch()<=0 || row.getCommitRevision()<=0 || row.getActiveOperationId()!=null
                    || "STOPPED".equals(row.getLifecycleState())) deny();
            var committed=operations.findLatestCommittedUpgrade(auth.tenantId(),auth.instanceId());
            var stop=operations.findLatestCommittedStop(auth.tenantId(),auth.instanceId());
            if (committed==null || !"COMMITTED".equals(committed.getPhase())
                    || !Objects.equals(committed.getTargetRelease(),row.getDesiredRelease())
                    || stop!=null && stop.getId()>committed.getId() && !resumedStop(auth,row,stop)) deny();
            boolean windows = committed.getFrozenInventory() != null
                    && "windows".equals(json.readTree(committed.getFrozenInventory()).path("manifest").path("os").asText());
            var accepted=json.readTree(committed.getReceipt()).path("receipt");
            var boot=proof.bootRecord();
            ManagedProtocol.managed("bootRecord/v1",boot);
            if (boot.revision().value()!=row.getCommitRevision() || !committed.getTargetDigest().equals(boot.active())
                    || !accepted.path("actualBootRecord").path("active").asText().equals(boot.active())
                    || !accepted.path("actualBootRecord").path("revision").asText().equals(Long.toString(row.getCommitRevision()))
                    || !Set.of("CLOSED","OPEN").contains(boot.admissionState())
                    || boot.pending()!=null && (!"COMMITTED".equals(boot.pending().phase())
                        || !committed.getRequestId().equals(boot.pending().txId())
                        || !committed.getTargetDigest().equals(boot.pending().targetDigest()))) deny();
            verifyResources(proof.resources(),ref,fence);
            verifyProxy(proof.proxy(),row.getInstallationId(),windows);
            if (proof.workers()==null || proof.workers().size()>256) deny();
            var current=bindings.listManagedByInstance(auth.tenantId(),auth.instanceId(),0,257);
            if (current.size()>256) deny();
            var expected=new HashMap<Long,ExecutorDO>();
            for (var binding:current) {
                if (binding.getIsDeleted()!=null && binding.getIsDeleted()!=0) continue;
                if (!Set.of("READY","NO_NEW_ASSIGNMENTS","STOPPED").contains(binding.getDesiredState())) deny();
                if (!"STOPPED".equals(binding.getDesiredState())) expected.put(binding.getId(),binding);
            }
            boolean independent = independentStartup(row) && expected.values().stream()
                    .anyMatch(b -> b.getObservedConfigVersion() != null);
            var seen=new HashSet<Long>();
            var confirmed=new HashSet<Long>();
            var pending = new ArrayList<Decimal>();
            int executionCount=0;
            for (var fact:proof.workers()) {
                if (fact==null || fact.snapshot()==null) deny();
                var worker=fact.snapshot();
                ManagedProtocol.managed("workerSnapshot/v1",worker);
                if (!seen.add(worker.executorId().value())) deny();
                var binding=expected.get(worker.executorId().value());
                if (binding==null) {
                    var deleted=jdbc.queryForList("SELECT id FROM executor WHERE tenant_id=? AND runtime_instance_id=? AND id=? AND worker_generation=? AND is_deleted=1 FOR UPDATE",auth.tenantId(),auth.instanceId(),worker.executorId().value(),worker.generation().value());
                    if (deleted.size()!=1) deny();
                    continue;
                }
                // Config updates and provider replacement cannot race this observation write.
                var locked=jdbc.queryForList("SELECT id FROM executor WHERE tenant_id=? AND runtime_instance_id=? AND id=? AND management_mode='managed' AND worker_generation=? AND config_version=? AND desired_state=? AND is_deleted=0 FOR UPDATE",auth.tenantId(),auth.instanceId(),binding.getId(),binding.getWorkerGeneration(),binding.getConfigVersion(),binding.getDesiredState());
                if (locked.size()!=1) deny();
                var config=ManagedBindingConfiguration.of(binding);
                var provider=ProviderBindingPolicy.identity(binding);
                if (provider==null || !providers.verified(provider)
                        || !Objects.equals(binding.getProviderId(),provider.providerId())
                        || !Objects.equals(binding.getWorkerGeneration(),worker.generation().value())
                        || !config.configVersion().equals(fact.configVersion()) || !config.configRef().equals(fact.configRef())
                        || !config.configSha256().equals(fact.configSha256())
                        || !row.getInstallationId().equals(worker.proxyScope())
                        || !nativeWorkerPath(worker.canonicalDataRoot(), windows)
                        || !Set.of("IDLE","RUNNING","BUSY").contains(worker.state()) || worker.executions().size()>100) deny();
                var ws=registry.currentDispatchSnapshot(binding.getId()).orElse(null);
                if (ws == null || !presence.isExecutorOnline(binding.getId()) || !presence.isCurrentSession(binding.getId(),ws.sessionId())
                        || !Objects.equals(ws.workerGeneration(),binding.getWorkerGeneration())
                        || !ws.authoritativeInventory() || !ws.inventoryReady() || ws.inventoryError()!=null
                        || System.currentTimeMillis()-ws.reportedAt()>60000 || ws.reportedAt()>System.currentTimeMillis()+5000) {
                    if (independent && firstStart(binding) && worker.executions().isEmpty()) {
                        pending.add(worker.executorId());
                        continue;
                    }
                    deny();
                }
                confirmed.add(binding.getId());
                var dispatches=new HashSet<Long>(); var turns=new HashSet<Long>();
                for (var execution:worker.executions()) {
                    ManagedProtocol.managed("executionFence/v1",execution);
                    var ids=execution.dispatchId()!=null?dispatches:turns;
                    long id=(execution.dispatchId()!=null?execution.dispatchId():execution.conversationTurnId()).value();
                    if (!ids.add(id)) deny();
                    if(++executionCount>256) deny();
                    String table=execution.dispatchId()!=null?"dispatch":"agent_conversation_turn";
                    String owner=execution.dispatchId()!=null?"executor_id":"owner_executor_id";
                    String attempt=execution.dispatchId()!=null?"attempt":"dispatch_attempt";
                    var owners=jdbc.query("SELECT "+owner+" AS owner_id,owner_worker_generation,execution_epoch,lease_expires_at,status,execution_authority,"+attempt+" AS attempt FROM "+table+" WHERE tenant_id=? AND id=?",(rs,index)->{
                        // DATETIME getObject is LocalDateTime in Connector/J; use the
                        // same typed lease read as execution admission/verification.
                        Map<String,Object> data=new HashMap<>();
                        for(int column=1;column<=rs.getMetaData().getColumnCount();column++) {
                            String name=rs.getMetaData().getColumnLabel(column);
                            data.put(name,name.equals("lease_expires_at")?rs.getTimestamp(column):rs.getObject(column));
                        }
                        return data;
                    },auth.tenantId(),id);
                    if(owners.size()!=1) deny();
                    var original=owners.get(0);
                    boolean owned=number(original.get("owner_id"))==binding.getId()
                            && number(original.get("owner_worker_generation"))==worker.generation().value()
                            && number(original.get("execution_epoch"))==execution.executionEpoch().value()
                            && number(original.get("attempt"))==execution.attempt().value();
                    String executionStatus=Objects.toString(original.get("status"),"");
                    boolean retained=terminal(table,executionStatus)
                            || table.equals("dispatch") && "PAUSED".equals(executionStatus);
                    if(owned) {
                        // Confirmed paused and terminal owners retain physical custody after
                        // action leases expire. Inventory grants no execution authority;
                        // the exact owner fence and complete occupancy remain required.
                        if(!retained && (!(original.get("lease_expires_at") instanceof java.util.Date lease)
                                || lease.getTime()<=System.currentTimeMillis())) deny();
                    } else {
                        // RetainPending can precede business ownership; only the exact existing
                        // server preparation may explain this physical reservation.
                        var preparation=json.readTree(Objects.toString(original.get("execution_authority"),"{}")).path("preparation");
                        if(!preparation.path("fence").equals(json.valueToTree(execution))
                                || !preparation.path("instanceRef").equals(json.valueToTree(ref))
                                || !Set.of("REQUESTED","PREPARED","CONSUMED").contains(preparation.path("state").asText())) deny();
                    }
                }
                // Both WS inventory and current unfinished server owners must be represented;
                // retained terminal warm-owner reservations are allowed as additional occupancy.
                if (!dispatches.containsAll(ws.runningDispatchIds()) || !turns.containsAll(ws.runningConversationTurnIds())) deny();
                verifyActiveOwners(auth,ref,binding,"dispatch","executor_id",dispatches,ws.ownedDispatchIds());
                verifyActiveOwners(auth,ref,binding,"agent_conversation_turn","owner_executor_id",turns,Set.of());
            }
            // An unobserved new binding cannot receive work. Never infer its
            // applied version from a sibling's proof or skip a previous owner.
            for (var binding : expected.values()) {
                if (!confirmed.contains(binding.getId()) && !(independent && firstStart(binding))) deny();
            }
            for (var binding : expected.values()) {
                if (!confirmed.contains(binding.getId())) continue;
                if(jdbc.update("UPDATE executor SET observed_config_version=? WHERE tenant_id=? AND runtime_instance_id=? AND id=? AND management_mode='managed' AND worker_generation=? AND config_version=? AND desired_state=? AND is_deleted=0",binding.getConfigVersion(),auth.tenantId(),auth.instanceId(),binding.getId(),binding.getWorkerGeneration(),binding.getConfigVersion(),binding.getDesiredState())!=1) deny();
            }
            return pending;
        } catch (SecurityException denied) { throw denied; }
        catch (Exception invalid) { throw new SecurityException("readiness unavailable"); }
    }
    private boolean resumedStop(RuntimeCredentialService.InstanceAuth auth,RuntimeInstanceDO row,RuntimeInstanceOperationDO stop) {
        String request=ManagedWorkerObservation.resumedStop(row);if(request==null)return false;
        var transition=operations.findByRequest(auth.tenantId(),auth.instanceId(),request);
        if(transition==null || transition.getId()<=stop.getId() || !"RESTART".equals(transition.getOperationType()))return false;
        try {
            var scope=json.readTree(transition.getFrozenInventory()).path("workerTransition");
            var receipt=json.readTree(transition.getReceipt());
            return "COMMITTED".equals(transition.getPhase()) && "STOPPED".equals(scope.path("sourceDesiredState").asText())
                    && Set.of("RUNNING","NO_NEW_ASSIGNMENTS").contains(scope.path("targetDesiredState").asText())
                    && Long.toString(row.getCommitRevision()).equals(receipt.path("completion").path("actualBootRecord").path("revision").asText());
        } catch(Exception invalid) {return false;}
    }
    // A business pause confirmation survives checkpoint GC. Verify the matching
    // physical stop separately before treating WS ownership as historical.
    private static final String CONFIRMED_STOPPED_PAUSE = """
            EXISTS (SELECT 1 FROM dispatch_recovery r
                WHERE r.tenant_id=d.tenant_id AND r.dispatch_id=d.id AND r.stop_pending=0 AND d.execution_epoch>0
                  AND (d.status='PAUSED' OR (d.status='CANCELED' AND d.error='MANUAL_CONTINUE'))
                  AND d.execution_authority->>'$.stopReceipt.state'='CONFIRMED_STOPPED'
                  AND d.execution_authority->'$.stopReceipt.fence'=JSON_OBJECT(
                      'dispatchId',CAST(d.id AS CHAR), 'executorId',CAST(d.executor_id AS CHAR),
                      'workerGeneration',CAST(d.owner_worker_generation AS CHAR),
                      'executionEpoch',CAST(d.execution_epoch AS CHAR), 'attempt',CAST(d.attempt AS CHAR))
                  AND EXISTS (SELECT 1 FROM workitem_event e WHERE e.tenant_id=d.tenant_id AND e.workitem_id=d.workitem_id
                      AND e.event_type='EXECUTION_CONTROL' AND e.from_val=CAST(d.id AS CHAR) AND e.actor_type='SYSTEM'
                      AND e.detail_json->>'$.action'='PAUSE' AND e.detail_json->>'$.phase'='CONFIRMED'))
            """;

    private void verifyActiveOwners(RuntimeCredentialService.InstanceAuth auth, InstanceRef ref, ExecutorDO binding,
            String table, String owner, Set<Long> reported, Set<Long> wsOwned) throws java.io.IOException {
        boolean dispatch = table.equals("dispatch");
        String terminal = dispatch ? "'SUCCEEDED','FAILED','TIMEOUT','CANCELED'" : "'SUCCESS','FAILED','CANCELED'";
        String excludeHistory = dispatch ? " AND NOT "+CONFIRMED_STOPPED_PAUSE : "";
        var active = jdbc.queryForList("SELECT id FROM "+table+" d WHERE tenant_id=? AND "+owner
                +"=? AND owner_worker_generation=? AND execution_epoch>0 AND status NOT IN ("+terminal+")"
                +excludeHistory+" LIMIT 101", auth.tenantId(), binding.getId(), binding.getWorkerGeneration());
        if (active.size()>100 || active.stream().anyMatch(v->!reported.contains(number(v.get("id"))))) deny();
        Set<Long> missing = new HashSet<>(wsOwned);
        missing.removeAll(reported);
        if (missing.isEmpty()) return;
        if (!dispatch || missing.size()>1000) deny();
        String placeholders = String.join(",", Collections.nCopies(missing.size(), "?"));
        List<Object> parameters = new ArrayList<>(List.of(auth.tenantId(), binding.getId(), binding.getWorkerGeneration()));
        parameters.addAll(missing);
        var stopped = jdbc.queryForList("SELECT d.id FROM dispatch d WHERE d.tenant_id=? AND d.executor_id=?"
                +" AND d.owner_worker_generation=? AND d.id IN ("+placeholders+") AND "+CONFIRMED_STOPPED_PAUSE,
                Long.class, parameters.toArray());
        missing.removeAll(stopped);
        if (missing.isEmpty()) return;
        // A successor reports its scanned capsule before it has any right to run it. The
        // predecessor's accepted stop explains this observation, never a running R6 entry.
        parameters = new ArrayList<>(List.of(auth.tenantId(), binding.getId()));
        parameters.addAll(missing);
        placeholders = String.join(",", Collections.nCopies(missing.size(), "?"));
        var predecessors = jdbc.queryForList("SELECT id,attempt,execution_epoch,owner_worker_generation,status,execution_authority"
                +" FROM dispatch WHERE tenant_id=? AND executor_id=? AND is_deleted=0 AND id IN ("+placeholders+")", parameters.toArray());
        for (var row : predecessors) {
            long id = number(row.get("id")), generation = number(row.get("owner_worker_generation"));
            long epoch = number(row.get("execution_epoch")), attempt = number(row.get("attempt"));
            if (generation <= 0 || generation >= binding.getWorkerGeneration() || epoch <= 0 || attempt <= 0
                    || !Set.of("DISPATCHED","ACKED","RUNNING").contains(Objects.toString(row.get("status"),""))) deny();
            var original = new ExecutionFence(Decimal.of(binding.getId()), Decimal.of(generation), Decimal.of(epoch),
                    Decimal.of(id), null, Decimal.of(attempt));
            if (!com.aliyun.autowonder.dispatch.ExecutionOwnershipService.observesStoppedPredecessor(json,ref,original,
                    Objects.toString(row.get("execution_authority"),null))) deny();
            missing.remove(id);
        }
        if (!missing.isEmpty()) deny();
    }
    private static long number(Object value) { return value instanceof Number n?n.longValue():-1; }
    private static boolean terminal(String table,String state) {
        return (table.equals("dispatch")?Set.of("SUCCEEDED","FAILED","TIMEOUT","CANCELED"):Set.of("SUCCESS","FAILED","CANCELED")).contains(state);
    }
    private void verifyResources(JsonNode resources, InstanceRef ref, ControlFence fence) throws Exception {
        if(resources==null || !ref.equals(json.treeToValue(resources.path("instanceRef"),InstanceRef.class))
                || !fence.equals(json.treeToValue(resources.path("controlFence"),ControlFence.class))) deny();
        for(String key:List.of("localProcessSlots","remoteSessions","toolSlots","eventBufferBytes","diskBytes")) {
            var max=resources.path("capacity").path(key); var used=resources.path("occupied").path(key);
            if(!max.isIntegralNumber() || !max.canConvertToLong() || max.longValue()<0
                    || !used.isIntegralNumber() || !used.canConvertToLong() || used.longValue()<0 || used.longValue()>max.longValue()) deny();
        }
        for(String key:List.of("reservationCount","fixedCount")) {
            var count=resources.path(key);if(!count.isIntegralNumber() || !count.canConvertToInt() || count.intValue()<0 || count.intValue()>10000) deny();
        }
    }
    private void verifyProxy(JsonNode proxy, String installation, boolean windows) {
        if(proxy==null || !installation.equals(proxy.path("installationId").asText())) deny();
        for(String key:List.of("endpoint","processGeneration")) text(proxy.path(key));
        if (proxy.path("protocol").isIntegralNumber() && proxy.path("protocol").intValue()==2) {
            if (!"qoder-native-credits-v1".equals(proxy.path("nativeTransportProtocol").asText())) deny();
            for (String key : List.of("caPath", "caFingerprint", "caGeneration", "httpForward", "nativeDenialProtocol"))
                if (proxy.has(key)) deny();
            String endpoint = proxy.path("endpoint").asText();
            if (windows) {
                String prefix = "\\\\.\\pipe\\autowonder-";
                if (!endpoint.startsWith(prefix) || !endpoint.substring(prefix.length()).matches("[a-f0-9]{64}")) deny();
            } else if (!endpoint.startsWith("/") || endpoint.endsWith("/..") || endpoint.contains("/../")
                    || endpoint.chars().anyMatch(c -> c < 32 || c == 127)) deny();
        } else {
            if(proxy.path("protocol").asInt()!=1 || !proxy.path("caFingerprint").asText().matches("[a-f0-9]{64}")) deny();
            for(String key:List.of("caPath","caGeneration")) text(proxy.path(key));
            String caPath = proxy.path("caPath").asText();
            if (!(windows ? windowsPath(caPath) : caPath.startsWith("/"))) deny();
        }
        if (proxy.path("owner").path("pid").asLong() <= 0) deny();
        for(String key:List.of("bootId","birthId","invocationId","cgroup")) text(proxy.path("owner").path(key));
    }
    private static boolean nativeWorkerPath(String value, boolean windows) {
        return windows ? windowsPath(value) : value.startsWith("/") && !value.contains("/../");
    }

    // Runtime paths are observations of a remote host. Using the server's
    // filesystem parser would interpret Windows separators as Unix filename bytes.
    static boolean windowsPath(String value) {
        if (value == null || value.length() < 4 || value.length() > 4096 || value.charAt(1) != ':'
                || value.charAt(2) != '\\' || !(value.charAt(0) >= 'A' && value.charAt(0) <= 'Z'
                        || value.charAt(0) >= 'a' && value.charAt(0) <= 'z')) return false;
        for (String component : value.substring(3).split("\\\\", -1)) {
            if (component.isEmpty() || component.endsWith(".") || component.endsWith(" ")
                    || component.chars().anyMatch(c -> c < 32 || "<>:\"/|?*".indexOf(c) >= 0)) return false;
        }
        return true;
    }
    private static void text(JsonNode value) { if(!value.isTextual() || value.textValue().isBlank() || value.textValue().length()>4096) deny(); }
    private static void deny() { throw new SecurityException("readiness unavailable"); }
}
