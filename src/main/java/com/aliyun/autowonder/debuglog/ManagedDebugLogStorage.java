package com.aliyun.autowonder.debuglog;

import com.aliyun.autowonder.dispatch.*;
import com.aliyun.autowonder.storage.*;
import org.springframework.stereotype.Service;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import java.time.Duration;
import java.util.*;
import java.util.function.Supplier;

/** A presigned PUT only owns a staging object. Published debug bytes never receive a PUT capability. */
@Service
public final class ManagedDebugLogStorage {
    static final String STAGE="managed-debug/stage/v1/", PUBLISHED="managed-debug/published/v1/";
    record Metadata(String capsule,String stageRef,String publishedRef,long putExpiresAt,String expectedSha,Long expectedSize) { }
    private final JdbcTemplate jdbc;private final ObjectStorage storage;private final String bucket;
    private final ManagedWriteGuard writes;private final ExecutionOwnershipService owners;private final ExecutionFenceVerifier fences;
    private final com.fasterxml.jackson.databind.ObjectMapper json=new com.fasterxml.jackson.databind.ObjectMapper();
    @org.springframework.beans.factory.annotation.Autowired private ManagedResultAuthorizationService results;
    private boolean ready;private long cleanupCursor;
    public ManagedDebugLogStorage(JdbcTemplate jdbc,ObjectStorage storage,OssProperties properties,ManagedWriteGuard writes,ExecutionOwnershipService owners,ExecutionFenceVerifier fences) {
        this.jdbc=jdbc;this.storage=storage;this.bucket=properties.getArtifactBucket()==null?"autowonder-artifact-daily":properties.getArtifactBucket();this.writes=writes;this.owners=owners;this.fences=fences;
    }
    public boolean action() {return writes.hasContext();}
    private boolean ready() {
        if(!ready) ready=Integer.valueOf(1).equals(jdbc.queryForObject("SELECT COUNT(*) FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='debug_log' AND column_name='managed_storage' AND data_type='json'",Integer.class));
        return ready;
    }
    private Metadata read(long dispatch) {
        if(!ready()) return null;
        var rows=jdbc.queryForList("SELECT managed_storage FROM debug_log WHERE dispatch_id=?"+(org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive()?" FOR UPDATE":""),String.class,dispatch);
        if(rows.isEmpty() || rows.getFirst()==null) return null;
        try {return json.readValue(rows.getFirst(),Metadata.class);}catch(Exception invalid) {throw new SecurityException("invalid debug storage identity");}
    }
    private void write(long tenant,long dispatch,Metadata meta) {
        try {String encoded=json.writeValueAsString(meta);if(encoded.getBytes(java.nio.charset.StandardCharsets.UTF_8).length>24576) throw new IllegalArgumentException();
            if(jdbc.update("UPDATE debug_log SET managed_storage=? WHERE tenant_id=? AND dispatch_id=?",encoded,tenant,dispatch)!=1) throw new IllegalStateException("debug publication row unavailable");
        }catch(com.fasterxml.jackson.core.JsonProcessingException invalid) {throw new IllegalStateException(invalid);}
    }
    public String issue(DispatchDO dispatch,String expectedSha,Long expectedSize,Runnable persistPending) {
        if(!ready()) throw new IllegalStateException("managed debug storage schema unavailable");
        var proof=owners.currentGrant(dispatch.getTenantId(),dispatch.getExecutorId(),dispatch.getId(),null);
        if(proof.resultOriginCapsule()==null) throw new IllegalStateException("debug origin unavailable");
        String ref=writes.commit(dispatch.getTenantId(),()->{
            var old=read(dispatch.getId());
            if(old!=null && !Objects.equals(old.capsule(),proof.resultOriginCapsule())) throw new SecurityException("debug upload belongs to previous owner");
            if(old!=null && old.publishedRef()!=null) return null;
            persistPending.run();
            String stage=old==null?bucket+"/"+STAGE+dispatch.getTenantId()+"/"+dispatch.getId()+"/"+UUID.randomUUID():old.stageRef();
            write(dispatch.getTenantId(),dispatch.getId(),new Metadata(proof.resultOriginCapsule(),stage,null,System.currentTimeMillis()+Duration.ofMinutes(20).toMillis(),expectedSha,expectedSize));
            return stage;
        });
        if(ref==null)return null;
        String url=storage.presignPut(bucket,ref.substring(bucket.length()+1),Duration.ofMinutes(20),"application/gzip");
        // The stored expiry is sampled AFTER signing, so cleanup cannot outrun a still-valid URL.
        return writes.commit(dispatch.getTenantId(),()->{
            var current=read(dispatch.getId());
            if(current==null || !Objects.equals(current.capsule(),proof.resultOriginCapsule()) || !Objects.equals(current.stageRef(),ref)) throw new SecurityException("debug issue owner changed");
            if(current.publishedRef()!=null)return null;
            write(dispatch.getTenantId(),dispatch.getId(),new Metadata(current.capsule(),ref,null,System.currentTimeMillis()+Duration.ofMinutes(20).toMillis(),current.expectedSha(),current.expectedSize()));
            return url;
        });
    }
    public String immutableRelay(long tenant,byte[] content) {
        if(!ready()) throw new IllegalStateException("managed debug storage schema unavailable");
        return storage.put(bucket,PUBLISHED+tenant+"/"+digest(content),content).getOssRef();
    }
    public void relay(DispatchDO dispatch,String ref,Runnable persist) {
        if(!ref.startsWith(bucket+"/"+PUBLISHED+dispatch.getTenantId()+"/")) throw new SecurityException("invalid debug publication reference");
        var proof=owners.currentGrant(dispatch.getTenantId(),dispatch.getExecutorId(),dispatch.getId(),null);
        writes.commit(dispatch.getTenantId(),()->{
            var old=read(dispatch.getId());if(old!=null && !old.capsule().equals(proof.resultOriginCapsule())) throw new SecurityException("debug publication owner changed");
            persist.run();
            if(old==null || old.publishedRef()==null) write(dispatch.getTenantId(),dispatch.getId(),new Metadata(proof.resultOriginCapsule(),old==null?null:old.stageRef(),ref,old==null?0:old.putExpiresAt(),null,null));
            return null;
        });
    }
    public boolean managed(long dispatch) {return read(dispatch)!=null;}
    public boolean managedResult(long tenant,long executor,long dispatch) {return managed(dispatch) || owners.isManagedBinding(tenant,executor);}
    /** Server-owned, purpose-separated origin authenticates background or result-only completion. */
    public boolean finish(long tenant,long dispatch,String reportedSha,boolean uploaded,Runnable persist) {
        var stored=read(dispatch);
        if(stored==null && results!=null && results.currentCapsule()!=null) stored=new Metadata(results.currentCapsule(),null,null,0,null,null);
        if(stored==null) throw new SecurityException("debug result origin unavailable");
        final var meta=stored;
        String physical=meta.publishedRef();
        if(uploaded && physical==null) {
            if(meta.stageRef()==null) throw new IllegalStateException("debug upload stage not recorded");
            byte[] content=storage.get(meta.stageRef());if(content==null) throw new IllegalStateException("debug stage not available");
            String sha=digest(content);
            if(meta.expectedSize()!=null && meta.expectedSize()!=content.length
                    || meta.expectedSha()!=null && !sha.equalsIgnoreCase(meta.expectedSha())
                    || reportedSha!=null && !sha.equalsIgnoreCase(reportedSha)) throw new SecurityException("debug stage digest mismatch");
            physical=storage.put(bucket,PUBLISHED+tenant+"/"+sha,content).getOssRef();
        }
        String published=physical;
        fences.executeStoredLifecycleReceipt(meta.capsule(),dispatch,()->{
            var current=read(dispatch);if(current!=null && !current.capsule().equals(meta.capsule())) throw new SecurityException("debug publication owner changed");
            persist.run();
            if(current==null || uploaded && current.publishedRef()==null) write(tenant,dispatch,new Metadata(meta.capsule(),meta.stageRef(),published,meta.putExpiresAt(),meta.expectedSha(),meta.expectedSize()));
        });
        return true;
    }
    public String downloadRef(long dispatch,String legacy) {var meta=read(dispatch);if(meta==null)return legacy;if(meta.publishedRef()==null)throw new IllegalStateException("debug snapshot pending");return meta.publishedRef();}
    /** At most 100 existing rows per run. Revisit on wrap handles PUTs finishing after their URL expired. */
    @Scheduled(fixedDelay=60000)
    public synchronized void cleanupStages() {
        if(!ready())return;
        var rows=jdbc.queryForList("SELECT id,dispatch_id FROM debug_log WHERE id>? ORDER BY id LIMIT 100",cleanupCursor);
        if(rows.isEmpty()){cleanupCursor=0;return;}
        for(var row:rows) {
            cleanupCursor=((Number)row.get("id")).longValue();var meta=read(((Number)row.get("dispatch_id")).longValue());
            if(meta!=null && meta.publishedRef()!=null && meta.stageRef()!=null && meta.putExpiresAt()<System.currentTimeMillis()) {
                try{storage.delete(meta.stageRef());}catch(RuntimeException retryLater){/* bounded fair revisit */}
            }
        }
    }
    private static String digest(byte[] bytes) {try{return HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(bytes));}catch(java.security.NoSuchAlgorithmException impossible){throw new IllegalStateException(impossible);}}
}
