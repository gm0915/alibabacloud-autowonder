package com.aliyun.autowonder.artifact;

import com.aliyun.autowonder.dispatch.ExecutionFenceVerifier;
import com.aliyun.autowonder.dispatch.ExecutionSourceType;
import com.aliyun.autowonder.storage.ObjectStorage;
import com.aliyun.autowonder.storage.OssProperties;
import com.aliyun.autowonder.storage.StoredObject;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** Private, non-reusable requirement preparations only; not a general artifact collector. */
@Service
public class ManagedRequirementStaging {
    public static final String PREFIX="managed-requirements/v1/";
    public record Prepared(StoredObject object,long tenant,ArtifactOwnerRef owner,long expiresAt) { }
    private final JdbcTemplate jdbc;
    private final ObjectStorage storage;
    private final String bucket;
    private final TransactionTemplate tx;
    private final boolean qualifiedNamespace;
    private volatile boolean indexed;
    private String cursor;
    public ManagedRequirementStaging(JdbcTemplate jdbc,ObjectStorage storage,OssProperties properties,PlatformTransactionManager manager,
            @Value("${autowonder.runtime.managed-requirement-namespace-qualified:false}") boolean qualifiedNamespace) {
        this.jdbc=jdbc;this.storage=storage;this.bucket=properties.getArtifactBucket()==null?"autowonder-artifact-daily":properties.getArtifactBucket();
        tx=new TransactionTemplate(manager);this.qualifiedNamespace=qualifiedNamespace;
    }
    public static boolean reserved(String ref) { int slash=ref==null?-1:ref.indexOf('/');return slash>0 && ref.substring(slash+1).startsWith(PREFIX); }
    public static void rejectGenericReference(String ref) { if(reserved(ref)) throw new SecurityException("private requirement reference cannot be republished"); }
    public ExecutionFenceVerifier.Target target(ArtifactOwnerRef owner) {
        return switch(owner.sourceType()) {
            case WORKITEM->ExecutionFenceVerifier.Target.workitem(owner.sourceId());
            case SCHEDULED_TASK->ExecutionFenceVerifier.Target.scheduledTask(owner.sourceId());
            default->throw new IllegalArgumentException("invalid requirement owner");
        };
    }
    private boolean ready() {
        if(!qualifiedNamespace || !storage.supportsListing()) return false;
        if(!indexed) indexed=jdbc.queryForList("SELECT GROUP_CONCAT(column_name ORDER BY seq_in_index SEPARATOR ',') FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name='artifact' AND index_name='idx_artifact_tenant_oss_ref' AND sub_part IS NULL GROUP BY index_name",String.class)
                .contains("tenant_id,oss_ref");
        return indexed;
    }
    public Prepared prepare(long tenant,ArtifactOwnerRef owner,java.nio.file.Path file,long size) {
        if(!ready()) throw new IllegalStateException("managed requirement retention capability unavailable");
        target(owner);
        long expires=now()+3600000L;
        String digest;
        try {
            java.security.MessageDigest md=java.security.MessageDigest.getInstance("SHA-256");
            try(var input=new java.security.DigestInputStream(java.nio.file.Files.newInputStream(file),md)) {
                byte[] buffer=new byte[8192];
                while(input.read(buffer)!=-1) { /* stream digest only */ }
            }
            digest=java.util.HexFormat.of().formatHex(md.digest());
        }
        catch(java.security.NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
        catch(java.io.IOException failure) { throw new com.aliyun.autowonder.storage.ObjectStorageException("read staging file failed",bucket,"staging",null,failure); }
        String key=PREFIX+tenant+"/"+owner.sourceType().name()+"/"+owner.sourceId()+"/"+expires+"/"+java.util.UUID.randomUUID()+"/"+digest;
        return new Prepared(storage.putFile(bucket,key,file),tenant,owner,expires);
    }
    /** The caller already holds this exact target owner in the canonical source/target prefix. */
    public void verifyAttach(Prepared prepared,long tenant,ArtifactOwnerRef owner) {
        if(!ready() || prepared.tenant()!=tenant || !prepared.owner().equals(owner) || now()>=prepared.expiresAt())
            throw new SecurityException("requirement preparation expired or belongs to another owner");
    }
    public void deleteAfterDetach(String ref) { if(reserved(ref)) { try { storage.delete(ref); } catch(RuntimeException ignored) { /* Fair collector revisits this private key. */ } } }
    private long now() { return jdbc.queryForObject("SELECT CAST(UNIX_TIMESTAMP(CURRENT_TIMESTAMP(3))*1000 AS UNSIGNED)",Long.class); }

    /** Bounded work; fairness holds in a stable process epoch, with end-of-list rotation for late PUTs. */
    @Scheduled(fixedDelayString="${autowonder.runtime.managed-requirement-cleanup-ms:60000}")
    public synchronized void collect() {
        if(!ready()) return;
        var page=storage.listPage(bucket,PREFIX,cursor,100);
        for(String key:page.keys()) {
            Prepared candidate=parse(key);if(candidate==null) continue;
            boolean remove=Boolean.TRUE.equals(tx.execute(status->{
                String table=candidate.owner().sourceType()==ExecutionSourceType.WORKITEM?"workitem":"scheduled_task";
                if(jdbc.queryForList("SELECT id FROM "+table+" WHERE "+(candidate.owner().sourceType()==ExecutionSourceType.WORKITEM?"tenant_id":"workspace_id")+"=? AND id=? FOR UPDATE",candidate.tenant(),candidate.owner().sourceId()).isEmpty()) return false;
                if(now()<candidate.expiresAt()) return false;
                return jdbc.queryForList("SELECT id FROM artifact FORCE INDEX(idx_artifact_tenant_oss_ref) WHERE tenant_id=? AND oss_ref=? LIMIT 1 FOR SHARE",candidate.tenant(),candidate.object().getOssRef()).isEmpty();
            }));
            if(remove) deleteAfterDetach(candidate.object().getOssRef());
        }
        cursor=page.nextCursor();
    }
    private Prepared parse(String key) {
        try {
            if(!key.startsWith(PREFIX)) return null;
            String[] part=key.substring(PREFIX.length()).split("/",-1);
            if(part.length!=6 || !part[0].matches("[1-9][0-9]*") || !part[2].matches("[1-9][0-9]*") || !part[3].matches("[1-9][0-9]*") || !part[5].matches("[a-f0-9]{64}")) return null;
            if(!java.util.UUID.fromString(part[4]).toString().equals(part[4])) return null;
            var owner=new ArtifactOwnerRef(ExecutionSourceType.valueOf(part[1]),Long.parseLong(part[2]));target(owner);
            return new Prepared(new StoredObject(bucket+"/"+key,"",0),Long.parseLong(part[0]),owner,Long.parseLong(part[3]));
        } catch(RuntimeException invalid) { return null; }
    }
}
