package com.aliyun.autowonder.storage;

import java.security.SecureRandom;
import java.time.Duration;
import java.util.Base64;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Process-local object storage that exposes short-lived HTTP URLs to a daemon on the same host.
 *
 * <p>This backend is intended for native local development only. It must be enabled explicitly;
 * production continues to use OSS or S3. Opaque 256-bit grants keep object references out of URLs
 * and expire independently of the stored bytes.
 */
public final class LocalHttpObjectStorage implements ObjectStorage {
    private final ConcurrentHashMap<String, byte[]> objects = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, Grant> grants = new ConcurrentHashMap<>();
    private final SecureRandom random = new SecureRandom();
    private final String baseUrl;

    public LocalHttpObjectStorage(String baseUrl) {
        if (baseUrl == null || baseUrl.isBlank()) {
            throw new IllegalArgumentException("local-object-storage.base-url is required");
        }
        this.baseUrl = baseUrl.replaceAll("/+$", "");
    }

    @Override
    public StoredObject put(String bucket, String key, byte[] data) {
        String ref = bucket + "/" + key;
        objects.put(ref, data.clone());
        return new StoredObject(ref, StorageRefs.md5Hex(data), data.length);
    }

    @Override
    public byte[] get(String ossRef) {
        return get(ossRef, Integer.MAX_VALUE);
    }

    @Override
    public java.io.InputStream openStream(String ossRef) {
        byte[] value = objects.get(ossRef);
        return value == null ? null : new java.io.ByteArrayInputStream(value);
    }

    @Override
    public StoredObject putFile(String bucket, String key, java.nio.file.Path file) {
        try {
            if (java.nio.file.Files.size(file) > maxPutFileBytes()) {
                throw new IllegalArgumentException("file exceeds local storage limit");
            }
            return put(bucket, key, java.nio.file.Files.readAllBytes(file));
        } catch (java.io.IOException failure) {
            throw new ObjectStorageException("read upload file failed", bucket, key, null, failure);
        }
    }

    @Override
    public byte[] get(String ossRef, int maxBytes) {
        if (maxBytes < 0) throw new IllegalArgumentException("Negative object size limit");
        byte[] value = objects.get(ossRef);
        if (value != null && value.length > maxBytes) throw new SizeLimitExceededException();
        return value == null ? null : value.clone();
    }

    @Override
    public String presignGet(String ossRef, int ttlSeconds) {
        return grant(ossRef, false, Duration.ofSeconds(ttlSeconds));
    }

    @Override
    public String presignPut(String bucket, String key, Duration ttl) {
        return grant(bucket + "/" + key, true, ttl);
    }

    @Override
    public boolean exists(String ossRef) {
        return objects.containsKey(ossRef);
    }

    @Override
    public void delete(String ossRef) {
        objects.remove(ossRef);
    }

    public byte[] download(String token) {
        Grant grant = validGrant(token, false);
        return grant == null ? null : get(grant.ref());
    }

    public boolean upload(String token, byte[] data) {
        Grant grant = validGrant(token, true);
        if (grant == null) return false;
        objects.put(grant.ref(), data.clone());
        return true;
    }

    private String grant(String ref, boolean upload, Duration ttl) {
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        long expiresAt = System.currentTimeMillis() + Math.max(1, ttl.toMillis());
        grants.put(token, new Grant(ref, upload, expiresAt));
        return baseUrl + "/api/daemon/local-objects/" + token;
    }

    private Grant validGrant(String token, boolean upload) {
        Grant grant = grants.get(token);
        if (grant == null || grant.upload() != upload) return null;
        if (grant.expiresAt() < System.currentTimeMillis()) {
            grants.remove(token, grant);
            return null;
        }
        return grant;
    }

    private record Grant(String ref, boolean upload, long expiresAt) {}
}
