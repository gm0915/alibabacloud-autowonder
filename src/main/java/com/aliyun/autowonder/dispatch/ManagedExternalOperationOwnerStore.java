package com.aliyun.autowonder.dispatch;

import com.aliyun.autowonder.mcp.McpAccessTokenService.ManagedExecution;
import com.aliyun.autowonder.runtimeinstance.ManagedProtocol.InstanceRef;
import com.aliyun.autowonder.runtimeinstance.ManagedProtocol.ExecutionFence;
import com.aliyun.autowonder.runtimeinstance.RuntimeCredentialService.InstanceAuth;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** Additional authority evidence on the existing operation row, not an execution or retry ledger. */
final class ManagedExternalOperationOwnerStore {
    record Owner(InstanceRef instanceRef, ExecutionFence fence,
                 ExecutionOwnershipService.ExecutionScope scope,
                 ExecutionOwnershipService.StopReceipt acceptedStop) { }
    private final JdbcTemplate jdbc;
    private final ObjectMapper json = new ObjectMapper().setSerializationInclusion(JsonInclude.Include.NON_NULL);
    private volatile boolean ready;
    ManagedExternalOperationOwnerStore(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    private boolean schemaReady() {
        if (!ready) ready = Integer.valueOf(1).equals(jdbc.queryForObject(
                "SELECT COUNT(*) FROM information_schema.columns WHERE table_schema=DATABASE() "
                        + "AND table_name='delivery_external_operation' AND column_name='managed_owner' AND data_type='json'", Integer.class));
        return ready;
    }

    String capture(ManagedExecution identity) {
        requireTransaction();
        if (!schemaReady()) throw new IllegalStateException("managed operation owner schema unavailable");
        try {
            String value = jdbc.queryForObject("SELECT execution_authority FROM dispatch WHERE tenant_id=? AND id=? FOR UPDATE",
                    String.class, identity.instanceRef().tenantId().value(), identity.fence().dispatchId().value());
            var authority = json.readTree(value);
            var admittedInstance = json.treeToValue(authority.path("preparation").path("instanceRef"), InstanceRef.class);
            var admittedFence = json.treeToValue(authority.path("preparation").path("fence"), ExecutionFence.class);
            var scope = json.treeToValue(authority.path("ownerScope"), ExecutionOwnershipService.ExecutionScope.class);
            if (!identity.instanceRef().equals(admittedInstance) || !identity.fence().equals(admittedFence)
                    || scope == null || scope.reservationId() == null || scope.executionRoot() == null || scope.operationRef() == null)
                throw new SecurityException("operation execution owner unavailable");
            return encode(new Owner(identity.instanceRef(), identity.fence(), scope, null));
        } catch (java.io.IOException | IllegalArgumentException invalid) {
            throw new SecurityException("operation execution owner unavailable", invalid);
        }
    }

    Owner decode(Object value) {
        if (value == null) return null;
        try { return json.readValue(value.toString(), Owner.class); }
        catch (java.io.IOException invalid) { throw new SecurityException("invalid operation execution owner", invalid); }
    }

    void requireStopped(Object value) {
        Owner owner = decode(value);
        if (owner == null || owner.acceptedStop() == null
                || !owner.fence().equals(owner.acceptedStop().fence())
                || !owner.scope().equals(owner.acceptedStop().scope()))
            throw new SecurityException("previous operation execution stop unproven");
    }

    /** Called only after the canonical Manager stop validator accepted this exact receipt. */
    void acceptedStop(InstanceAuth manager, long workitemId, ExecutionOwnershipService.StopReceipt receipt) {
        requireTransaction();
        if (receipt.fence().dispatchId() == null || !schemaReady()) return;
        String installation = jdbc.queryForObject("SELECT installation_id FROM runtime_instance WHERE workspace_id=? AND id=?",
                String.class, manager.tenantId(), manager.instanceId());
        var instance = new InstanceRef(installation,
                com.aliyun.autowonder.runtimeinstance.ManagedProtocol.Decimal.of(manager.instanceId()),
                com.aliyun.autowonder.runtimeinstance.ManagedProtocol.Decimal.of(manager.tenantId()),
                com.aliyun.autowonder.runtimeinstance.ManagedProtocol.Decimal.of(manager.tenantId()));
        // Existing PK prefix bounds the lookup to this target workitem. Owner lock is already held.
        // The proof copy and the authoritative stop receipt commit atomically, before transfer can replace it.
        jdbc.update("UPDATE delivery_external_operation SET managed_owner=JSON_SET(managed_owner,'$.acceptedStop',CAST(? AS JSON)) "
                        + "WHERE tenant_id=? AND workitem_id=? AND owner_dispatch_id=? AND managed_owner IS NOT NULL "
                        + "AND JSON_EXTRACT(managed_owner,'$.instanceRef')=CAST(? AS JSON) "
                        + "AND JSON_EXTRACT(managed_owner,'$.fence')=CAST(? AS JSON) "
                        + "AND JSON_EXTRACT(managed_owner,'$.scope')=CAST(? AS JSON)",
                encode(receipt), manager.tenantId(), workitemId, receipt.fence().dispatchId().value(),
                encode(instance), encode(receipt.fence()), encode(receipt.scope()));
    }

    private String encode(Object value) {
        try { return json.writeValueAsString(value); }
        catch (java.io.IOException invalid) { throw new IllegalStateException("operation authority encoding failed", invalid); }
    }
    private static void requireTransaction() {
        if (!TransactionSynchronizationManager.isActualTransactionActive())
            throw new IllegalStateException("operation owner requires the business transaction");
    }
}
