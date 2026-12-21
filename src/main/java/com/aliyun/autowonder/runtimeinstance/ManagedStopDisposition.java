package com.aliyun.autowonder.runtimeinstance;

import com.fasterxml.jackson.databind.*;
import org.springframework.jdbc.core.JdbcTemplate;
import java.util.*;

/** Server-only stopped intent, compressed from one exact accepted predecessor, never action authority. */
final class ManagedStopDisposition {
    private static final ObjectMapper JSON=new ObjectMapper();
    record Fact(String desiredState,String generation,String commitRevision,String unitId,String processBirthId,
            String canonicalDataRoot,String storageRevision,String proxyScope) {
        Fact atCommit(long commit){return new Fact(desiredState,generation,Long.toString(commit),unitId,processBirthId,canonicalDataRoot,storageRevision,proxyScope);}
    }
    private static JsonNode tree(String value) {
        try {if(value==null || RuntimeInstanceService.utf8Bytes(value)>4*1024*1024)throw new IllegalStateException();return JSON.readTree(value);}
        catch(Exception invalid){throw new IllegalStateException("bounded stopped disposition unavailable",invalid);}
    }
    private static void operation(RuntimeInstanceDO row,RuntimeInstanceOperationDO op,String kind) {
        if(op==null || !kind.equals(op.getOperationType()) || !"COMMITTED".equals(op.getPhase())
                || !Objects.equals(op.getTenantId(),row.getTenantId()) || !Objects.equals(op.getRuntimeInstanceId(),row.getId()))throw new IllegalStateException("accepted stopped lineage unavailable");
    }
    private static String disposition(JsonNode frozen,long executor,long generation) {
        String id=Long.toString(executor),gen=Long.toString(generation);int deployments=0;
        for(var item:frozen.path("deployments"))if(id.equals(item.path("executorId").asText()) && gen.equals(item.path("workerGeneration").asText()))deployments++;
        var states=new ArrayList<String>();for(var item:frozen.path("bindings"))if(id.equals(item.path("executorId").asText()))states.add(item.path("desiredState").asText());
        if(deployments!=1 || states.size()!=1)throw new IllegalStateException("stopped disposition scope unavailable");
        return "READY".equals(states.getFirst())?"RUNNING":states.getFirst();
    }
    private static Fact identity(RuntimeInstanceDO row,long executor,long generation,JsonNode receipt) {
        String id=Long.toString(executor),gen=Long.toString(generation),commit=Long.toString(row.getCommitRevision());JsonNode source=null;int sources=0;
        for(var closed:receipt.path("closedWorkers"))if(id.equals(closed.path("source").path("executorId").asText())) {
            if(!closed.path("unitInactive").asBoolean() || !closed.path("nativeProducersClosed").asBoolean() || !closed.path("usageTransferred").asBoolean())throw new IllegalStateException("stopped source not closed");
            source=closed.path("source");sources++;
        }
        if(sources!=1 || !gen.equals(source.path("generation").asText()))throw new IllegalStateException("stopped source generation changed");
        var observed=tree(row.getCapabilities()).path("autowonder.managed.v1").path("observedWorkerRoots");var cached=observed.path("bindings").path(id);
        if(!Long.toString(row.getTenantId()).equals(observed.path("tenantId").asText()) || !Long.toString(row.getId()).equals(observed.path("runtimeInstanceId").asText())
                || !commit.equals(observed.path("commitRevision").asText()) || !gen.equals(cached.path("generation").asText())
                || !Objects.equals(row.getInstallationId(),source.path("proxyScope").asText()))throw new IllegalStateException("stopped observation changed");
        for(String key:List.of("unitId","processBirthId","canonicalDataRoot","storageRevision"))if(source.path(key).asText().isBlank() || !source.path(key).asText().equals(cached.path(key).asText()))throw new IllegalStateException("stopped source identity changed");
        String root=source.path("canonicalDataRoot").asText();if(!ManagedWorkerObservation.validObservedRoot(root))throw new IllegalStateException("stopped root unavailable");
        return new Fact("STOPPED",gen,commit,source.path("unitId").asText(),source.path("processBirthId").asText(),root,source.path("storageRevision").asText(),source.path("proxyScope").asText());
    }
    private static Fact retained(JsonNode frozen,long executor,Fact identity,long sourceCommit) {
        try {
            var fact=JSON.treeToValue(frozen.path("retainedStoppedDispositions").path(Long.toString(executor)),Fact.class);
            if(fact==null || !Set.of("RUNNING","NO_NEW_ASSIGNMENTS").contains(fact.desiredState()) || !Long.toString(sourceCommit).equals(fact.commitRevision())
                    || !identity.equals(new Fact("STOPPED",fact.generation(),identity.commitRevision(),fact.unitId(),fact.processBirthId(),fact.canonicalDataRoot(),fact.storageRevision(),fact.proxyScope())))throw new IllegalStateException("stopped disposition continuity unavailable");
            return fact.atCommit(Long.parseLong(identity.commitRevision()));
        } catch(java.io.IOException invalid){throw new IllegalStateException("stopped disposition unavailable",invalid);}
    }
    static Fact resolve(RuntimeInstanceDO row,long executor,long generation,RuntimeInstanceOperationDO stop) {
        operation(row,stop,"STOP");var receipt=tree(stop.getReceipt());var frozen=tree(stop.getFrozenInventory());
        if(!Objects.equals(stop.getRequestId(),receipt.path("requestId").asText()) || !Objects.equals(stop.getTargetDigest(),receipt.path("sourceDigest").asText())
                || !Objects.equals(stop.getTargetDigest(),receipt.path("actualBootRecord").path("active").asText()) || !Long.toString(row.getCommitRevision()).equals(receipt.path("actualBootRecord").path("revision").asText()))throw new IllegalStateException("stopped source commit changed");
        var identity=identity(row,executor,generation,receipt);String wanted=disposition(frozen,executor,generation);
        if("STOPPED".equals(wanted))return retained(frozen,executor,identity,row.getCommitRevision());
        if(!Set.of("RUNNING","NO_NEW_ASSIGNMENTS").contains(wanted))throw new IllegalStateException("stopped disposition unknown");
        return new Fact(wanted,identity.generation(),identity.commitRevision(),identity.unitId(),identity.processBirthId(),identity.canonicalDataRoot(),identity.storageRevision(),identity.proxyScope());
    }
    static boolean frozenStopped(RuntimeInstanceOperationDO op,long executor) {
        if(op==null)return false;for(var item:tree(op.getFrozenInventory()).path("bindings"))if(Long.toString(executor).equals(item.path("executorId").asText()) && "STOPPED".equals(item.path("desiredState").asText()))return true;return false;
    }
    static Fact current(RuntimeInstanceDO row,long executor,long generation,RuntimeInstanceOperationDO stop,RuntimeInstanceOperationDO upgrade) {
        if(upgrade==null || stop!=null && stop.getId()>upgrade.getId())return resolve(row,executor,generation,stop);
        operation(row,upgrade,"UPGRADE");var receipt=tree(upgrade.getReceipt()).path("receipt");var frozen=tree(upgrade.getFrozenInventory());
        if(!Objects.equals(upgrade.getRequestId(),receipt.path("txId").asText()) || !Objects.equals(upgrade.getTargetDigest(),receipt.path("actualBootRecord").path("active").asText())
                || !Long.toString(row.getCommitRevision()).equals(receipt.path("actualBootRecord").path("revision").asText()) || !"STOPPED".equals(disposition(frozen,executor,generation)))throw new IllegalStateException("stopped upgrade lineage changed");
        return retained(frozen,executor,identity(row,executor,generation,receipt),Math.subtractExact(receipt.path("sourceBootRecord").path("revision").asLong(),1));
    }
    static Map<String,Fact> carry(RuntimeInstanceDO row,List<ManagedProtocol.BindingSpec> bindings,List<Map<String,Object>> deployments,RuntimeInstanceOperationDO previous) {return carry(row,bindings,deployments,previous,null);}
    static Map<String,Fact> carry(RuntimeInstanceDO row,List<ManagedProtocol.BindingSpec> bindings,List<Map<String,Object>> deployments,RuntimeInstanceOperationDO stop,RuntimeInstanceOperationDO upgrade) {
        var result=new LinkedHashMap<String,Fact>();if(stop==null && upgrade==null)return result;
        for(var binding:bindings)if("STOPPED".equals(binding.desiredState())) {
            long id=binding.executorId().value();var matches=deployments.stream().filter(d->Long.toString(id).equals(Objects.toString(d.get("executorId")))).toList();
            if(matches.size()!=1)throw new IllegalStateException("stopped deployment unavailable");
            try {long generation=Long.parseLong(Objects.toString(matches.getFirst().get("workerGeneration")));result.put(Long.toString(id),current(row,id,generation,stop,upgrade));}
            catch(RuntimeException unknown) { /* Preserve STOPPED without inventing runnable intent. */ }
        }
        return Map.copyOf(result);
    }
    /** Called only after the original complete R7 proof and source ownership checks have succeeded. */
    static Map<String,Fact> acceptedUpgrade(RuntimeInstanceDO row,RuntimeInstanceOperationDO op,RuntimeInstanceOperationService.CandidateReceipt receipt,JdbcTemplate jdbc) {
        var frozen=tree(op.getFrozenInventory());var result=new LinkedHashMap<String,Fact>();var actual=JSON.valueToTree(receipt);
        for(var source:receipt.closedWorkers()) {
            long id=source.source().executorId().value(),generation=source.source().generation().value();
            try {if(!"STOPPED".equals(disposition(frozen,id,generation)))continue;}
            catch(RuntimeException unknown) {continue;}
            // Database failures must abort the original R7 transaction, never become missing evidence.
            var current=jdbc.queryForList("SELECT id FROM executor WHERE tenant_id=? AND runtime_instance_id=? AND id=? AND worker_generation=? AND desired_state='STOPPED' AND management_mode='managed' AND is_deleted=0 FOR UPDATE",row.getTenantId(),row.getId(),id,generation);
            if(current.size()!=1)continue;
            try {
                var fact=retained(frozen,id,identity(row,id,generation,actual),row.getCommitRevision());result.put(Long.toString(id),fact.atCommit(receipt.commitRevision().value()));
            } catch(RuntimeException unknown) { /* A complete upgrade never manufactures unknown static stopped history. */ }
        }
        return Map.copyOf(result);
    }
    private ManagedStopDisposition() {}
}
