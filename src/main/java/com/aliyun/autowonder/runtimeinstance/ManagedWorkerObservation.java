package com.aliyun.autowonder.runtimeinstance;

import com.aliyun.autowonder.executor.ExecutorDO;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.*;

/** Server-only finite metadata in the existing capabilities column; never a qualification switch. */
final class ManagedWorkerObservation {
    private static final String KEY="autowonder.managed.v1";
    private static final ObjectMapper JSON=new ObjectMapper();
    private static ObjectNode capabilities(RuntimeInstanceDO row) {
        try {
            var value=row.getCapabilities()==null?JSON.createObjectNode():JSON.readTree(row.getCapabilities());
            if(!(value instanceof ObjectNode object))throw new IllegalStateException("capabilities metadata unavailable");
            return object;
        } catch(java.io.IOException invalid) {throw new IllegalStateException("capabilities metadata unavailable");}
    }
    private static ObjectNode section(ObjectNode value) {
        var current=value.get(KEY);
        if(current==null)return value.putObject(KEY);
        if(!(current instanceof ObjectNode object))throw new IllegalStateException("managed observation unavailable");
        return object;
    }
    static void roots(RuntimeInstanceDO row,List<RuntimeReadinessVerifier.AppliedWorker> workers) {
        var value=capabilities(row);var prior=section(value).path("observedWorkerRoots");
        var observed=section(value).putObject("observedWorkerRoots");
        observed.put("tenantId",Long.toString(row.getTenantId()));observed.put("runtimeInstanceId",Long.toString(row.getId()));
        observed.put("managerEpoch",Long.toString(row.getManagerEpoch()));observed.put("commitRevision",Long.toString(row.getCommitRevision()));
        var bindings=observed.putObject("bindings");
        if(Long.toString(row.getCommitRevision()).equals(prior.path("commitRevision").asText()) && prior.path("bindings").isObject())
            bindings.setAll((ObjectNode)prior.path("bindings"));
        var roots=new HashSet<String>();
        for(var fact:workers) {
            var snapshot=fact.snapshot();roots.add(snapshot.canonicalDataRoot());
            bindings.putObject(Long.toString(snapshot.executorId().value())).put("generation",Long.toString(snapshot.generation().value()))
                    .put("storageRevision",Long.toString(snapshot.storageRevision().value()))
                    .put("unitId",snapshot.unitId()).put("processBirthId",snapshot.processBirthId()).put("canonicalDataRoot",snapshot.canonicalDataRoot());
        }
        if(roots.size()==1)observed.put("canonicalDataRoot",roots.iterator().next());
        row.setCapabilities(value.toString());
    }
    /** Accepted R7 closure carries only unchanged, already trusted stopped sources; this is not readiness. */
    static void rebaseStopped(RuntimeInstanceDO row,long commit,Map<String,ManagedStopDisposition.Fact> facts) {
        if(facts.isEmpty())return;
        var value=capabilities(row);var observed=section(value).putObject("observedWorkerRoots");
        observed.put("tenantId",Long.toString(row.getTenantId()));observed.put("runtimeInstanceId",Long.toString(row.getId()));observed.put("managerEpoch",Long.toString(row.getManagerEpoch()));observed.put("commitRevision",Long.toString(commit));
        var bindings=observed.putObject("bindings");var roots=new HashSet<String>();
        facts.forEach((id,fact)->{bindings.putObject(id).put("generation",fact.generation()).put("storageRevision",fact.storageRevision()).put("unitId",fact.unitId()).put("processBirthId",fact.processBirthId()).put("canonicalDataRoot",fact.canonicalDataRoot());roots.add(fact.canonicalDataRoot());});
        if(roots.size()==1)observed.put("canonicalDataRoot",roots.iterator().next());row.setCapabilities(value.toString());
    }
    /** Static source identity survives control ownership changes; readiness still requires its current fence. */
    static String root(RuntimeInstanceDO row,ExecutorDO binding) {
        if(!started(row,binding))return null;
        try {return capabilities(row).path(KEY).path("observedWorkerRoots").path("bindings")
                .path(Long.toString(binding.getId())).path("canonicalDataRoot").asText();}
        catch(RuntimeException invalid){return null;}
    }
    static boolean started(RuntimeInstanceDO row,ExecutorDO binding) {
        try {
            var observed=capabilities(row).path(KEY).path("observedWorkerRoots");
            var fact=observed.path("bindings").path(Long.toString(binding.getId()));
            String root=fact.path("canonicalDataRoot").asText();
            return Objects.equals(row.getTenantId(),binding.getTenantId()) && Objects.equals(row.getId(),binding.getRuntimeInstanceId())
                    && Long.toString(row.getTenantId()).equals(observed.path("tenantId").asText())
                    && Long.toString(row.getId()).equals(observed.path("runtimeInstanceId").asText())
                    && Long.toString(row.getCommitRevision()).equals(observed.path("commitRevision").asText())
                    && Long.toString(binding.getWorkerGeneration()).equals(fact.path("generation").asText())
                    && fact.path("storageRevision").asText().matches("[1-9][0-9]*")
                    && !fact.path("unitId").asText().isBlank() && !fact.path("processBirthId").asText().isBlank()
                    && validObservedRoot(root);
        } catch(RuntimeException invalid) {return false;}
    }
    // These roots were already accepted by the signed-release-specific readiness verifier.
    static boolean validObservedRoot(String root) {
        return RuntimeReadinessVerifier.windowsPath(root)
                || root.startsWith("/") && !root.equals("/") && java.nio.file.Path.of(root).normalize().toString().equals(root);
    }
    static boolean validWorkspaceTarget(String source, String proposed) {
        if (proposed == null || proposed.isBlank() || proposed.length() > 4096
                || proposed.chars().anyMatch(Character::isISOControl)) return false;
        if (RuntimeReadinessVerifier.windowsPath(source)) return RuntimeReadinessVerifier.windowsPath(proposed);
        return source.startsWith("/") && proposed.startsWith("/") && validObservedRoot(proposed);
    }
    static boolean sourceCompatible(RuntimeInstanceDO row,ManagedProtocol.WorkerSnapshot source) {
        try {
            var observed=capabilities(row).path(KEY).path("observedWorkerRoots");
            var fact=observed.path("bindings").path(Long.toString(source.executorId().value()));
            if(!Long.toString(row.getCommitRevision()).equals(observed.path("commitRevision").asText())
                    || !Long.toString(source.generation().value()).equals(fact.path("generation").asText()))return true;
            return source.unitId().equals(fact.path("unitId").asText()) && source.processBirthId().equals(fact.path("processBirthId").asText())
                    && source.canonicalDataRoot().equals(fact.path("canonicalDataRoot").asText())
                    && Long.toString(source.storageRevision().value()).equals(fact.path("storageRevision").asText());
        } catch(RuntimeException invalid){return false;}
    }
    static void resumedStop(RuntimeInstanceDO row,String request) {var value=capabilities(row);section(value).put("resumedStopRequestId",request);row.setCapabilities(value.toString());}
    static String resumedStop(RuntimeInstanceDO row) {try{var value=capabilities(row).path(KEY).path("resumedStopRequestId");return value.isTextual()?value.asText():null;}catch(RuntimeException invalid){return null;}}
}
