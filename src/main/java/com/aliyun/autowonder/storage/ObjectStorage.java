package com.aliyun.autowonder.storage;

/**
 * Abstraction over object storage (OSS). ossRef is the storage-internal reference
 * "{bucket}/{key}" and is what callers persist (e.g. dispatch.package_oss_ref, artifact.oss_ref).
 */
public interface ObjectStorage {

    /** The object exists but exceeds this caller's bounded read. */
    class SizeLimitExceededException extends IllegalArgumentException {
        public SizeLimitExceededException() { super("Object exceeds size limit"); }
    }

    /** Store bytes at bucket/key. Returns the ossRef plus computed md5 (hex) and size. */
    StoredObject put(String bucket, String key, byte[] data);

    /** Policy bound for file uploads; deliberately below cloud single-PUT limits. */
    default long maxPutFileBytes() {
        return 1L << 30;
    }

    /** Store a verified large file without loading it into heap memory. */
    default StoredObject putFile(String bucket, String key, java.nio.file.Path file) {
        throw new UnsupportedOperationException("file upload is not supported by this storage backend");
    }

    /** Fetch bytes by ossRef, or null if absent. */
    byte[] get(String ossRef);

    /** Stream the object by ossRef, or return null if absent; caller owns closing the stream. */
    default java.io.InputStream openStream(String ossRef) {
        throw new UnsupportedOperationException("stream read is not supported by this storage backend");
    }

    /** Fetch the whole object, rejecting it if it exceeds maxBytes. Returns null if absent.
     * @throws SizeLimitExceededException when the stored object exceeds maxBytes
     * @throws IllegalArgumentException when maxBytes is negative
     */
    byte[] get(String ossRef, int maxBytes);

    /** Short-lived, externally reachable presigned download URL for the ossRef. */
    String presignGet(String ossRef, int ttlSeconds);

    /** Short-lived, externally reachable presigned upload (PUT) URL for bucket/key. */
    String presignPut(String bucket, String key, java.time.Duration ttl);

    /** Bind the upload Content-Type when supported; existing backends retain their original behavior. */
    default String presignPut(String bucket, String key, java.time.Duration ttl, String contentType) {
        return presignPut(bucket, key, ttl);
    }

    /** Return whether the referenced object currently exists. */
    boolean exists(String ossRef);

    record ObjectPage(java.util.List<String> keys,String nextCursor) { public ObjectPage { keys=java.util.List.copyOf(keys); } }
    default boolean supportsListing() { return false; }
    /** One bounded page of object keys; callers own fair cursor progression. */
    default ObjectPage listPage(String bucket,String prefix,String cursor,int limit) { throw new UnsupportedOperationException("object listing unavailable"); }

    /** Delete by ossRef; no-op if absent. */
    void delete(String ossRef);
}
