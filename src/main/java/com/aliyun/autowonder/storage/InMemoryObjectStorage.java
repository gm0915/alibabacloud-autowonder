package com.aliyun.autowonder.storage;

import java.time.Duration;
import java.util.concurrent.ConcurrentHashMap;

public class InMemoryObjectStorage implements ObjectStorage {

    private final ConcurrentHashMap<String, byte[]> store = new ConcurrentHashMap<>();

    @Override
    public StoredObject put(String bucket, String key, byte[] data) {
        String ossRef = bucket + "/" + key;
        store.put(ossRef, data.clone());
        return new StoredObject(ossRef, StorageRefs.md5Hex(data), data.length);
    }

    @Override
    public byte[] get(String ossRef) {
        return get(ossRef, Integer.MAX_VALUE);
    }

    @Override
    public byte[] get(String ossRef, int maxBytes) {
        if (maxBytes < 0) throw new IllegalArgumentException("Negative object size limit");
        byte[] v = store.get(ossRef);
        if (v != null && v.length > maxBytes) throw new SizeLimitExceededException();
        return v == null ? null : v.clone();
    }

    @Override
    public java.io.InputStream openStream(String ossRef) {
        byte[] v = store.get(ossRef);
        return v == null ? null : new java.io.ByteArrayInputStream(v);
    }

    @Override
    public long maxPutFileBytes() {
        return 128L << 20;
    }

    @Override
    public StoredObject putFile(String bucket, String key, java.nio.file.Path file) {
        try {
            if (java.nio.file.Files.size(file) > maxPutFileBytes()) {
                throw new IllegalArgumentException("file exceeds in-memory storage limit");
            }
            return put(bucket, key, java.nio.file.Files.readAllBytes(file));
        } catch (java.io.IOException failure) {
            throw new ObjectStorageException("read upload file failed", bucket, key, null, failure);
        }
    }

    @Override
    public String presignGet(String ossRef, int ttlSeconds) {
        return "mem://" + ossRef + "?ttl=" + ttlSeconds;
    }

    @Override
    public String presignPut(String bucket, String key, Duration ttl) {
        return "mem-put://" + bucket + "/" + key + "?ttl=" + ttl.toSeconds();
    }

    @Override
    public boolean exists(String ossRef) {
        return store.containsKey(ossRef);
    }

    @Override
    public void delete(String ossRef) {
        store.remove(ossRef);
    }
    @Override public boolean supportsListing() { return true; }
    @Override public ObjectPage listPage(String bucket,String prefix,String cursor,int limit) {
        if(limit<1 || limit>100) throw new IllegalArgumentException("invalid object page bound");
        String start=bucket+"/";
        var keys=store.keySet().stream().filter(k->k.startsWith(start+prefix)).map(k->k.substring(start.length()))
                .filter(k->cursor==null || k.compareTo(cursor)>0).sorted().limit(limit+1L).toList();
        boolean more=keys.size()>limit;var page=keys.subList(0,Math.min(limit,keys.size()));
        return new ObjectPage(page,more?page.get(page.size()-1):null);
    }
}
