package com.aliyun.autowonder.memory.store;

import com.aliyun.autowonder.dispatch.ExecutionOwnershipService;
import com.aliyun.autowonder.dispatch.ManagedWriteGuard;
import com.aliyun.autowonder.mcp.DispatchMcpTokenService.DispatchPrincipal;
import com.aliyun.autowonder.mcp.McpAccessTokenService.ManagedExecution;
import com.aliyun.autowonder.runtimeinstance.RuntimeCredentialService.InstanceAuth;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/** Authority metadata on existing memory business leases. No independent work or lease is created here. */
@Service
public class ManagedMemoryContinuationService {
    public record Owner(ManagedExecution identity, ExecutionOwnershipService.ExecutionScope scope,
                        long agentId, String lineageId, String leaseId, boolean settled,
                        ExecutionOwnershipService.StopReceipt acceptedStop) { }
    private final JdbcTemplate jdbc;
    private final ManagedWriteGuard writes;
    private final ObjectMapper json = new ObjectMapper().setSerializationInclusion(JsonInclude.Include.NON_NULL);
    public ManagedMemoryContinuationService(JdbcTemplate jdbc, ManagedWriteGuard writes) { this.jdbc=jdbc; this.writes=writes; }

    public void action(DispatchPrincipal principal) { writes.verifyDispatchCommit(principal, false); }
    public Owner prepareMaintenance(DispatchPrincipal principal, long storeId, boolean reclaim) {
        var identity=writes.verifyDispatchCommit(principal,reclaim);
        if(identity==null) return null;
        requireSchema("memory_store","maintenance_managed_owner");
        var row=jdbc.queryForMap("SELECT maintenance_managed_owner,maintenance_lease_dispatch_id FROM memory_store WHERE tenant_id=? AND id=? FOR UPDATE",principal.workspaceId(),storeId);
        Owner prior=decode(row.get("maintenance_managed_owner"));
        if(reclaim) { requireSame(principal,prior); return prior; }
        if(prior==null && row.get("maintenance_lease_dispatch_id")!=null)
            throw new SecurityException("unknown maintenance lineage requires handoff");
        return prepare(principal,identity,prior);
    }
    public void maintenanceClaimed(DispatchPrincipal principal,long storeId,String leaseId,Owner prepared) {
        if(prepared==null) return;
        jdbc.update("UPDATE memory_store SET maintenance_managed_owner=? WHERE tenant_id=? AND id=? AND maintenance_lease_owner=?",
                encode(withLease(prepared,leaseId)),principal.workspaceId(),storeId,leaseId);
    }
    public void maintenance(DispatchPrincipal principal,long storeId,String leaseId) {
        if(writes.verifyDispatchCommit(principal,true)==null) return;
        requireSchema("memory_store","maintenance_managed_owner");
        Owner owner=decode(jdbc.queryForObject("SELECT maintenance_managed_owner FROM memory_store WHERE tenant_id=? AND id=? FOR UPDATE",String.class,principal.workspaceId(),storeId));
        requireSame(principal,owner);
        if(!java.util.Objects.equals(owner.leaseId(),leaseId)) throw new SecurityException("maintenance lease lineage mismatch");
    }
    /** Called only after the original lease DAO positively released this exact lease, in its transaction. */
    public void maintenanceReleased(DispatchPrincipal principal,long storeId,String leaseId) {
        if(writes.verifyDispatchCommit(principal,true)==null)return;
        requireSchema("memory_store","maintenance_managed_owner");
        Owner owner=decode(jdbc.queryForObject("SELECT maintenance_managed_owner FROM memory_store WHERE tenant_id=? AND id=? FOR UPDATE",String.class,principal.workspaceId(),storeId));
        requireSame(principal,owner);
        if(!java.util.Objects.equals(owner.leaseId(),leaseId))throw new SecurityException("maintenance lease lineage mismatch");
        jdbc.update("UPDATE memory_store SET maintenance_managed_owner=? WHERE tenant_id=? AND id=?",
                encode(new Owner(owner.identity(),owner.scope(),owner.agentId(),owner.lineageId(),owner.leaseId(),true,owner.acceptedStop())),principal.workspaceId(),storeId);
    }
    public Owner prepareImport(DispatchPrincipal principal,long snapshotId) {
        var identity=writes.verifyDispatchCommit(principal,false);
        if(identity==null) return null;
        requireSchema("memory_import_snapshot","managed_claim_owner");
        var row=jdbc.queryForMap("SELECT managed_claim_owner,curation_lease_id FROM memory_import_snapshot WHERE tenant_id=? AND id=? FOR UPDATE",principal.workspaceId(),snapshotId);
        Owner prior=decode(row.get("managed_claim_owner"));
        if(prior==null && row.get("curation_lease_id")!=null) throw new SecurityException("unknown import lineage requires handoff");
        return prepare(principal,identity,prior);
    }
    public void importClaimed(DispatchPrincipal principal,long snapshotId,String leaseId,Owner prepared) {
        if(prepared==null) return;
        jdbc.update("UPDATE memory_import_snapshot SET managed_claim_owner=? WHERE tenant_id=? AND id=? AND curation_lease_id=?",
                encode(withLease(prepared,leaseId)),principal.workspaceId(),snapshotId,leaseId);
    }
    public void imported(DispatchPrincipal principal,long snapshotId,String leaseId,boolean settle) {
        if(writes.verifyDispatchCommit(principal,true)==null) return;
        requireSchema("memory_import_snapshot","managed_claim_owner");
        Owner owner=decode(jdbc.queryForObject("SELECT managed_claim_owner FROM memory_import_snapshot WHERE tenant_id=? AND id=? FOR UPDATE",String.class,principal.workspaceId(),snapshotId));
        requireSame(principal,owner);
        if(!java.util.Objects.equals(owner.leaseId(),leaseId)) throw new SecurityException("import lease lineage mismatch");
        if(settle) jdbc.update("UPDATE memory_import_snapshot SET managed_claim_owner=? WHERE tenant_id=? AND id=?",
                encode(new Owner(owner.identity(),owner.scope(),owner.agentId(),owner.lineageId(),owner.leaseId(),true,owner.acceptedStop())),principal.workspaceId(),snapshotId);
    }
    private Owner prepare(DispatchPrincipal principal,ManagedExecution identity,Owner prior) {
        if(prior!=null && !prior.identity().equals(identity) && !prior.settled() && !stopped(prior))
            throw new SecurityException("previous memory continuation stop unproven");
        var scope=scope(principal);
        if(prior!=null && prior.identity().equals(identity)) {
            requireSame(principal,prior); return prior;
        }
        return new Owner(identity,scope,principal.agentId(),null,null,false,null);
    }
    private void requireSame(DispatchPrincipal principal,Owner owner) {
        if(owner==null || !owner.identity().equals(principal.managedExecution())
                || principal.agentId()==null || owner.agentId()!=principal.agentId()
                || !owner.scope().equals(scope(principal)) || owner.acceptedStop()!=null)
            throw new SecurityException("memory continuation owner mismatch");
    }
    private ExecutionOwnershipService.ExecutionScope scope(DispatchPrincipal principal) {
        try {
            var authority=json.readTree(jdbc.queryForObject("SELECT execution_authority FROM dispatch WHERE tenant_id=? AND id=? FOR UPDATE",String.class,principal.workspaceId(),principal.dispatchId()));
            var scope=json.treeToValue(authority.path("ownerScope"),ExecutionOwnershipService.ExecutionScope.class);
            if(scope==null || scope.reservationId()==null || scope.executionRoot()==null || scope.operationRef()==null) throw new SecurityException("memory scope unavailable");
            return scope;
        } catch(java.io.IOException | IllegalArgumentException invalid) { throw new SecurityException("memory scope unavailable",invalid); }
    }
    private Owner withLease(Owner owner,String leaseId) { return new Owner(owner.identity(),owner.scope(),owner.agentId(),owner.lineageId()==null?leaseId:owner.lineageId(),leaseId,false,null); }
    private boolean stopped(Owner owner) { return owner.acceptedStop()!=null && owner.identity().fence().equals(owner.acceptedStop().fence()) && owner.scope().equals(owner.acceptedStop().scope()); }
    private Owner decode(Object value) {
        if(value==null) return null;
        try { return json.readValue(value.toString(),Owner.class); }
        catch(java.io.IOException invalid) { throw new SecurityException("invalid memory owner metadata",invalid); }
    }
    private String encode(Object value) {
        try { String encoded=json.writeValueAsString(value); if(encoded.getBytes(java.nio.charset.StandardCharsets.UTF_8).length>16384) throw new IllegalArgumentException("memory owner metadata too large"); return encoded; }
        catch(java.io.IOException invalid) { throw new IllegalStateException("memory owner encoding failed",invalid); }
    }
    private boolean schema(String table,String column) { return Integer.valueOf(1).equals(jdbc.queryForObject("SELECT COUNT(*) FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name=? AND column_name=? AND data_type='json'",Integer.class,table,column)); }
    private boolean importIndex() { return jdbc.queryForList("SELECT GROUP_CONCAT(column_name ORDER BY seq_in_index SEPARATOR ',') FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name='memory_import_snapshot' AND index_name='idx_memory_import_managed_claim' GROUP BY index_name",String.class).contains("tenant_id,managed_claim_dispatch_id"); }
    private void requireSchema(String table,String column) { if(!schema(table,column) || ("memory_import_snapshot".equals(table) && !importIndex())) throw new IllegalStateException("managed memory schema unavailable"); }

    public record Continuation(String kind,String entityId,String lineageId,String leaseId,boolean settled,boolean acceptedStop) { }
    public record ContinuationPage(java.util.List<Continuation> claims,String nextSnapshotId,boolean hasMore) { }
    /** Existing unique store lookup and tenant/dispatch snapshot index; at most 16 entries per response. */
    public ContinuationPage readback(com.aliyun.autowonder.dispatch.ManagedResultOrigin origin,long afterSnapshot) {
        if(!org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive())throw new IllegalStateException("continuation readback requires owner transaction");
        requireSchema("memory_store","maintenance_managed_owner");requireSchema("memory_import_snapshot","managed_claim_owner");
        long tenant=origin.instanceRef().tenantId().value(),dispatch=origin.fence().dispatchId().value();
        var identity=new ManagedExecution(origin.instanceRef(),origin.fence());
        long agent=jdbc.queryForObject("SELECT agent_id FROM dispatch WHERE tenant_id=? AND id=? FOR SHARE",Long.class,tenant,dispatch);
        java.util.List<Continuation> claims=new java.util.ArrayList<>();
        if(afterSnapshot==0) for(var row:jdbc.queryForList("SELECT id,maintenance_managed_owner FROM memory_store WHERE tenant_id=? AND scope='AGENT' AND owner_ref=? FOR SHARE",tenant,agent)) {
            Owner owner=decode(row.get("maintenance_managed_owner"));
            if(owner!=null && owner.identity().equals(identity) && owner.scope().equals(origin.executionScope()))claims.add(new Continuation("MAINTENANCE",row.get("id").toString(),owner.lineageId(),owner.leaseId(),owner.settled(),stopped(owner)));
        }
        int available=16-claims.size();
        var rows=jdbc.queryForList("SELECT id,managed_claim_owner FROM memory_import_snapshot FORCE INDEX(idx_memory_import_managed_claim) WHERE tenant_id=? AND managed_claim_dispatch_id=? AND id>? ORDER BY id LIMIT ? FOR SHARE",tenant,dispatch,afterSnapshot,available+1);
        boolean more=rows.size()>available;long cursor=afterSnapshot;
        for(int i=0;i<Math.min(available,rows.size());i++) {
            var row=rows.get(i);cursor=((Number)row.get("id")).longValue();Owner owner=decode(row.get("managed_claim_owner"));
            if(owner!=null && owner.identity().equals(identity) && owner.scope().equals(origin.executionScope()))claims.add(new Continuation("IMPORT",Long.toString(cursor),owner.lineageId(),owner.leaseId(),owner.settled(),stopped(owner)));
        }
        return new ContinuationPage(java.util.List.copyOf(claims),Long.toString(cursor),more);
    }

    /** Canonical Manager validation has already accepted the receipt under the owner lock. */
    public void acceptedStop(InstanceAuth manager,long agentId,ExecutionOwnershipService.StopReceipt receipt) {
        if(receipt.fence().dispatchId()==null) return;
        String instance=encode(new com.aliyun.autowonder.runtimeinstance.ManagedProtocol.InstanceRef(
                jdbc.queryForObject("SELECT installation_id FROM runtime_instance WHERE workspace_id=? AND id=?",String.class,manager.tenantId(),manager.instanceId()),
                com.aliyun.autowonder.runtimeinstance.ManagedProtocol.Decimal.of(manager.instanceId()),
                com.aliyun.autowonder.runtimeinstance.ManagedProtocol.Decimal.of(manager.tenantId()),
                com.aliyun.autowonder.runtimeinstance.ManagedProtocol.Decimal.of(manager.tenantId())));
        if(schema("memory_store","maintenance_managed_owner")) jdbc.update(
                "UPDATE memory_store SET maintenance_managed_owner=JSON_SET(maintenance_managed_owner,'$.acceptedStop',CAST(? AS JSON)) WHERE tenant_id=? AND scope='AGENT' AND owner_ref=? "
                        + "AND JSON_EXTRACT(maintenance_managed_owner,'$.identity.instanceRef')=CAST(? AS JSON) AND JSON_EXTRACT(maintenance_managed_owner,'$.identity.fence')=CAST(? AS JSON) AND JSON_EXTRACT(maintenance_managed_owner,'$.scope')=CAST(? AS JSON)",
                encode(receipt),manager.tenantId(),agentId,instance,encode(receipt.fence()),encode(receipt.scope()));
        if(schema("memory_import_snapshot","managed_claim_owner") && importIndex()) jdbc.update(
                "UPDATE memory_import_snapshot SET managed_claim_owner=JSON_SET(managed_claim_owner,'$.acceptedStop',CAST(? AS JSON)) WHERE tenant_id=? AND managed_claim_dispatch_id=? "
                        + "AND JSON_EXTRACT(managed_claim_owner,'$.identity.instanceRef')=CAST(? AS JSON) AND JSON_EXTRACT(managed_claim_owner,'$.identity.fence')=CAST(? AS JSON) AND JSON_EXTRACT(managed_claim_owner,'$.scope')=CAST(? AS JSON)",
                encode(receipt),manager.tenantId(),receipt.fence().dispatchId().value(),instance,encode(receipt.fence()),encode(receipt.scope()));
    }
}
