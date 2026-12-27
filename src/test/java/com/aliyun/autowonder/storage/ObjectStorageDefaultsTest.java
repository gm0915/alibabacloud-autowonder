package com.aliyun.autowonder.storage;

import org.junit.jupiter.api.Test;

import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class ObjectStorageDefaultsTest {

    @Test
    void contentTypeOverloadRemainsCompatibleWithLegacyBackends() {
        assertEquals("", withoutFileUpload().presignPut("bucket", "key", Duration.ofMinutes(20), "application/gzip"));
        var local = new LocalHttpObjectStorage("http://127.0.0.1:7001");
        String url = local.presignPut("bucket", "key", Duration.ofMinutes(20), "application/gzip");
        String token = url.substring(url.lastIndexOf('/') + 1);
        org.junit.jupiter.api.Assertions.assertTrue(local.upload(token, new byte[]{1, 2}));
        org.junit.jupiter.api.Assertions.assertArrayEquals(new byte[]{1, 2}, local.get("bucket/key"));
    }

    private static ObjectStorage withoutFileUpload() {
        return new ObjectStorage() {
            @Override
            public StoredObject put(String bucket, String key, byte[] data) {
                throw new UnsupportedOperationException();
            }

            @Override
            public byte[] get(String ossRef) {
                return null;
            }

            @Override
            public byte[] get(String ossRef, int maxBytes) {
                return null;
            }

            @Override
            public String presignGet(String ossRef, int ttlSeconds) {
                return "";
            }

            @Override
            public String presignPut(String bucket, String key, Duration ttl) {
                return "";
            }

            @Override
            public boolean exists(String ossRef) {
                return false;
            }

            @Override
            public void delete(String ossRef) {
            }
        };
    }

    @Test
    void defaultPutFileLimitAndUnsupportedFileUploadAreExplicit() throws Exception {
        ObjectStorage storage = withoutFileUpload();
        assertEquals(1L << 30, storage.maxPutFileBytes());
        assertThrows(UnsupportedOperationException.class, () -> storage.openStream("bucket/key"));
        var file = java.nio.file.Files.createTempFile("object-storage-default-", ".bin");
        try {
            assertThrows(UnsupportedOperationException.class, () -> storage.putFile("bucket", "key", file));
        } finally {
            java.nio.file.Files.deleteIfExists(file);
        }
    }
}
