package com.aliyun.autowonder.storage;

import org.junit.jupiter.api.Test;

import java.time.Duration;

import static org.junit.jupiter.api.Assertions.*;

class LocalHttpObjectStorageTest {
    @Test
    void enforcesBoundedReadsWithoutExposingStoredBytes() {
        LocalHttpObjectStorage storage = new LocalHttpObjectStorage("http://127.0.0.1:7001");
        storage.put("packages", "turn.zip", new byte[]{1, 2, 3});

        assertArrayEquals(new byte[]{1, 2, 3}, storage.get("packages/turn.zip", 3));
        assertThrows(ObjectStorage.SizeLimitExceededException.class,
                () -> storage.get("packages/turn.zip", 2));
        assertThrows(IllegalArgumentException.class,
                () -> storage.get("packages/turn.zip", -1));
        assertNull(storage.get("packages/missing.zip", 0));
    }

    @Test
    void putFileRejectsDirectoriesAndSparseFilesBeyondLimit() throws Exception {
        LocalHttpObjectStorage storage = new LocalHttpObjectStorage("http://127.0.0.1:7001");
        java.nio.file.Path directory = java.nio.file.Files.createTempDirectory("local-http-dir-");
        try {
            assertThrows(ObjectStorageException.class,
                    () -> storage.putFile("packages", "dir.bin", directory));
        } finally {
            java.nio.file.Files.deleteIfExists(directory);
        }
        java.nio.file.Path sparse = java.nio.file.Files.createTempFile("local-http-sparse-", ".bin");
        try {
            try (var file = new java.io.RandomAccessFile(sparse.toFile(), "rw")) {
                file.setLength(storage.maxPutFileBytes() + 1);
            }
            assertThrows(IllegalArgumentException.class,
                    () -> storage.putFile("packages", "large.bin", sparse));
        } finally {
            java.nio.file.Files.deleteIfExists(sparse);
        }
    }

    @Test
    void openStreamAndPutFileRoundTrip() throws Exception {
        LocalHttpObjectStorage storage = new LocalHttpObjectStorage("http://127.0.0.1:7001");
        assertNull(storage.openStream("packages/missing.bin"));
        var file = java.nio.file.Files.createTempFile("local-http-put-", ".bin");
        try {
            java.nio.file.Files.write(file, new byte[]{7, 8, 9});
            StoredObject stored = storage.putFile("packages", "stream.bin", file);
            assertEquals(3L, stored.getSize());
            try (var in = storage.openStream(stored.getOssRef())) {
                assertNotNull(in);
                assertArrayEquals(new byte[]{7, 8, 9}, in.readAllBytes());
            }
        } finally {
            java.nio.file.Files.deleteIfExists(file);
        }
    }

    @Test
    void exposesOpaqueHttpGrantsForNativeDaemonDownloadsAndUploads() {
        LocalHttpObjectStorage storage = new LocalHttpObjectStorage("http://127.0.0.1:7001/");
        storage.put("packages", "turn.zip", new byte[]{1, 2, 3});

        String download = storage.presignGet("packages/turn.zip", 60);
        String downloadToken = download.substring(download.lastIndexOf('/') + 1);
        assertEquals("http://127.0.0.1:7001/api/daemon/local-objects/", download.substring(0, download.lastIndexOf('/') + 1));
        assertArrayEquals(new byte[]{1, 2, 3}, storage.download(downloadToken));
        assertFalse(storage.upload(downloadToken, new byte[]{4}));

        String upload = storage.presignPut("artifacts", "preview.zip", Duration.ofMinutes(1));
        String uploadToken = upload.substring(upload.lastIndexOf('/') + 1);
        assertTrue(storage.upload(uploadToken, new byte[]{4, 5}));
        assertArrayEquals(new byte[]{4, 5}, storage.get("artifacts/preview.zip"));
        assertNull(storage.download(uploadToken));
    }
}
