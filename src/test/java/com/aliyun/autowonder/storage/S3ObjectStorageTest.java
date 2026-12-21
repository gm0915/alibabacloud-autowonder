package com.aliyun.autowonder.storage;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import software.amazon.awssdk.awscore.exception.AwsErrorDetails;
import software.amazon.awssdk.core.ResponseInputStream;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.http.SdkHttpMethod;
import software.amazon.awssdk.http.SdkHttpRequest;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.DeleteObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectResponse;
import software.amazon.awssdk.services.s3.model.HeadObjectRequest;
import software.amazon.awssdk.services.s3.model.HeadObjectResponse;
import software.amazon.awssdk.services.s3.model.NoSuchKeyException;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.model.S3Exception;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;
import software.amazon.awssdk.services.s3.presigner.model.PresignedPutObjectRequest;
import software.amazon.awssdk.services.s3.presigner.model.PutObjectPresignRequest;

import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class S3ObjectStorageTest {

    @Test
    void explicitContentTypeIsSignedAndLegacyPutDoesNotRequireIt() {
        var presigner = S3Presigner.builder()
                .endpointOverride(URI.create("http://minio.example.com:9000"))
                .region(software.amazon.awssdk.regions.Region.US_EAST_1)
                .credentialsProvider(software.amazon.awssdk.auth.credentials.StaticCredentialsProvider.create(
                        software.amazon.awssdk.auth.credentials.AwsBasicCredentials.create("test-id", "test-secret")))
                .build();
        try {
            var storage = new S3ObjectStorage(mock(S3Client.class), presigner);
            String typed = storage.presignPut("bucket", "key", Duration.ofMinutes(20), "application/gzip");
            String legacy = storage.presignPut("bucket", "key", Duration.ofMinutes(20));
            assertTrue(java.net.URLDecoder.decode(typed, java.nio.charset.StandardCharsets.UTF_8).contains("X-Amz-SignedHeaders=content-type;host"));
            assertTrue(legacy.contains("X-Amz-SignedHeaders=host"));
        } finally { presigner.close(); }
    }

    @Test
    void openStreamReturnsBodyAndNullForMissingObject() throws Exception {
        S3Client client = mock(S3Client.class);
        byte[] data = {4, 5};
        var response = new ResponseInputStream<>(GetObjectResponse.builder().build(),
                software.amazon.awssdk.http.AbortableInputStream.create(new java.io.ByteArrayInputStream(data)));
        when(client.getObject(any(GetObjectRequest.class))).thenReturn(response);
        try (var stream = new S3ObjectStorage(client, mock(S3Presigner.class)).openStream("bucket/key")) {
            assertArrayEquals(data, stream.readAllBytes());
        }

        S3Client missing = mock(S3Client.class);
        when(missing.getObject(any(GetObjectRequest.class))).thenThrow(NoSuchKeyException.builder().build());
        assertNull(new S3ObjectStorage(missing, mock(S3Presigner.class)).openStream("bucket/key"));

        S3Client missing404 = mock(S3Client.class);
        when(missing404.getObject(any(GetObjectRequest.class)))
                .thenThrow(S3Exception.builder().statusCode(404).message("not found").build());
        assertNull(new S3ObjectStorage(missing404, mock(S3Presigner.class)).openStream("bucket/key"));

        S3Client failing = mock(S3Client.class);
        when(failing.getObject(any(GetObjectRequest.class)))
                .thenThrow(S3Exception.builder().statusCode(500).message("boom").build());
        assertThrows(ObjectStorageException.class,
                () -> new S3ObjectStorage(failing, mock(S3Presigner.class)).openStream("bucket/key"));

        S3Client runtimeFailure = mock(S3Client.class);
        when(runtimeFailure.getObject(any(GetObjectRequest.class))).thenThrow(new IllegalStateException("boom"));
        assertThrows(ObjectStorageException.class,
                () -> new S3ObjectStorage(runtimeFailure, mock(S3Presigner.class)).openStream("bucket/key"));
    }

    @Test
    void putFileStreamsOriginalFileAndKeepsSizeAndDigest() throws Exception {
        var file = java.nio.file.Files.createTempFile("storage-stream-", ".log");
        try {
            byte[] data = {1,2,3,4};
            java.nio.file.Files.write(file,data);
            S3Client client = mock(S3Client.class);
            var body = ArgumentCaptor.forClass(RequestBody.class);
            var stored = new S3ObjectStorage(client,mock(S3Presigner.class)).putFile("bucket","key",file);
            verify(client).putObject(any(PutObjectRequest.class),body.capture());
            try(var input=body.getValue().contentStreamProvider().newStream()) { assertArrayEquals(data,input.readAllBytes()); }
            assertEquals(data.length,stored.getSize());
            assertEquals(StorageRefs.md5Hex(data),stored.getMd5());
        } finally { java.nio.file.Files.delete(file); }
    }

    @Test
    void boundedGetAbortsOnlyAnUnconsumedResponse() {
        for (int size : new int[]{0, 4, 20}) {
            S3Client client = mock(S3Client.class);
            var input = new java.io.ByteArrayInputStream(new byte[size]);
            var aborted = new java.util.concurrent.atomic.AtomicBoolean();
            var response = new software.amazon.awssdk.core.ResponseInputStream<>(GetObjectResponse.builder().build(),
                    software.amazon.awssdk.http.AbortableInputStream.create(input, () -> aborted.set(true)));
            when(client.getObject(any(GetObjectRequest.class))).thenReturn(response);
            var storage = new S3ObjectStorage(client, mock(S3Presigner.class));
            if (size > 4) {
                assertThrows(ObjectStorage.SizeLimitExceededException.class, () -> storage.get("bucket/key", 4));
                assertEquals(size - 5, input.available());
                assertTrue(aborted.get());
            } else {
                assertArrayEquals(new byte[size], storage.get("bucket/key", 4));
                assertFalse(aborted.get());
            }
        }
    }

    @Test
    void boundedGetRejectsOversizeMetadataEvenIfAbortFails() {
        S3Client client = mock(S3Client.class);
        var input = new java.io.ByteArrayInputStream(new byte[20]);
        var response = new software.amazon.awssdk.core.ResponseInputStream<>(GetObjectResponse.builder().contentLength(20L).build(),
                software.amazon.awssdk.http.AbortableInputStream.create(input, () -> { throw new IllegalStateException("abort failed"); }));
        when(client.getObject(any(GetObjectRequest.class))).thenReturn(response);
        var failure = assertThrows(ObjectStorage.SizeLimitExceededException.class,
                () -> new S3ObjectStorage(client, mock(S3Presigner.class)).get("bucket/key", 4));
        assertEquals(20, input.available());
        assertEquals(1, failure.getSuppressed().length);
    }

    @Test
    void putUsesServiceClientWithoutCallingPresigner() {
        S3Client serviceClient = mock(S3Client.class);
        S3Presigner presigner = mock(S3Presigner.class);
        S3ObjectStorage storage = new S3ObjectStorage(serviceClient, presigner);

        StoredObject stored = storage.put("bucket", "object", new byte[]{1, 2, 3});

        verify(serviceClient).putObject(any(PutObjectRequest.class), any(RequestBody.class));
        verifyNoInteractions(presigner);
        assertEquals("bucket/object", stored.getOssRef());
        assertEquals(3, stored.getSize());
        assertEquals(StorageRefs.md5Hex(new byte[]{1, 2, 3}), stored.getMd5());
    }

    @Test
    void getReturnsBytesOnSuccess() {
        S3Client serviceClient = mock(S3Client.class);
        S3Presigner presigner = mock(S3Presigner.class);
        byte[] data = {10, 20, 30};
        when(serviceClient.getObject(any(GetObjectRequest.class)))
                .thenAnswer(ignored -> new ResponseInputStream<>(GetObjectResponse.builder().build(),
                        new java.io.ByteArrayInputStream(data)));
        S3ObjectStorage storage = new S3ObjectStorage(serviceClient, presigner);

        byte[] result = storage.get("bucket/key");

        assertArrayEquals(data, result);
        assertArrayEquals(data, storage.get("bucket/key", Integer.MAX_VALUE));
    }

    @Test
    void getReturnsNullForNoSuchKey() {
        S3Client serviceClient = mock(S3Client.class);
        S3Presigner presigner = mock(S3Presigner.class);
        when(serviceClient.getObject(any(GetObjectRequest.class)))
                .thenThrow(NoSuchKeyException.builder().build());
        S3ObjectStorage storage = new S3ObjectStorage(serviceClient, presigner);

        assertNull(storage.get("bucket/key"));
    }

    @Test
    void getThrowsObjectStorageExceptionForTransientS3Error() {
        S3Client serviceClient = mock(S3Client.class);
        S3Presigner presigner = mock(S3Presigner.class);
        when(serviceClient.getObject(any(GetObjectRequest.class)))
                .thenThrow((S3Exception) S3Exception.builder()
                        .awsErrorDetails(AwsErrorDetails.builder().errorCode("InternalError").build())
                        .build());
        S3ObjectStorage storage = new S3ObjectStorage(serviceClient, presigner);

        ObjectStorageException ex = assertThrows(ObjectStorageException.class,
                () -> storage.get("bucket/key"));
        assertEquals("InternalError", ex.getErrorCode());
    }

    @Test
    void getReturnsNullForS3Exception404() {
        S3Client serviceClient = mock(S3Client.class);
        S3Presigner presigner = mock(S3Presigner.class);
        when(serviceClient.getObject(any(GetObjectRequest.class)))
                .thenThrow((S3Exception) S3Exception.builder().statusCode(404).build());
        S3ObjectStorage storage = new S3ObjectStorage(serviceClient, presigner);

        assertNull(storage.get("bucket/key"));
    }

    @Test
    void existsReturnsTrueWhenHeadSucceeds() {
        S3Client serviceClient = mock(S3Client.class);
        S3Presigner presigner = mock(S3Presigner.class);
        when(serviceClient.headObject(any(HeadObjectRequest.class)))
                .thenReturn(HeadObjectResponse.builder().build());
        S3ObjectStorage storage = new S3ObjectStorage(serviceClient, presigner);

        assertTrue(storage.exists("bucket/key"));
    }

    @Test
    void existsReturnsFalseForNoSuchKey() {
        S3Client serviceClient = mock(S3Client.class);
        S3Presigner presigner = mock(S3Presigner.class);
        when(serviceClient.headObject(any(HeadObjectRequest.class)))
                .thenThrow(NoSuchKeyException.builder().build());
        S3ObjectStorage storage = new S3ObjectStorage(serviceClient, presigner);

        assertFalse(storage.exists("bucket/key"));
    }

    @Test
    void existsReturnsFalseForS3Exception404() {
        S3Client serviceClient = mock(S3Client.class);
        S3Presigner presigner = mock(S3Presigner.class);
        when(serviceClient.headObject(any(HeadObjectRequest.class)))
                .thenThrow((S3Exception) S3Exception.builder().statusCode(404).build());
        S3ObjectStorage storage = new S3ObjectStorage(serviceClient, presigner);

        assertFalse(storage.exists("bucket/key"));
    }

    @Test
    void existsThrowsObjectStorageExceptionForOtherS3Error() {
        S3Client serviceClient = mock(S3Client.class);
        S3Presigner presigner = mock(S3Presigner.class);
        when(serviceClient.headObject(any(HeadObjectRequest.class)))
                .thenThrow((S3Exception) S3Exception.builder()
                        .statusCode(500)
                        .awsErrorDetails(AwsErrorDetails.builder().errorCode("InternalError").build())
                        .build());
        S3ObjectStorage storage = new S3ObjectStorage(serviceClient, presigner);

        ObjectStorageException ex = assertThrows(ObjectStorageException.class,
                () -> storage.exists("bucket/key"));
        assertEquals("InternalError", ex.getErrorCode());
    }

    @Test
    void deleteInvokesServiceClient() {
        S3Client serviceClient = mock(S3Client.class);
        S3Presigner presigner = mock(S3Presigner.class);
        S3ObjectStorage storage = new S3ObjectStorage(serviceClient, presigner);

        storage.delete("bucket/key");

        verify(serviceClient).deleteObject(any(DeleteObjectRequest.class));
    }

    @Test
    void deleteSwallowsExceptions() {
        S3Client serviceClient = mock(S3Client.class);
        S3Presigner presigner = mock(S3Presigner.class);
        when(serviceClient.deleteObject(any(DeleteObjectRequest.class)))
                .thenThrow(new RuntimeException("network down"));
        S3ObjectStorage storage = new S3ObjectStorage(serviceClient, presigner);

        storage.delete("bucket/key");

        verify(serviceClient).deleteObject(any(DeleteObjectRequest.class));
    }

    @Test
    void getThrowsObjectStorageExceptionForNonS3Exception() {
        S3Client serviceClient = mock(S3Client.class);
        S3Presigner presigner = mock(S3Presigner.class);
        when(serviceClient.getObject(any(GetObjectRequest.class)))
                .thenThrow(new RuntimeException("connection reset"));
        S3ObjectStorage storage = new S3ObjectStorage(serviceClient, presigner);

        ObjectStorageException ex = assertThrows(ObjectStorageException.class,
                () -> storage.get("bucket/key"));
        assertNull(ex.getErrorCode());
    }

    @Test
    void presignBuildsPathStyleUrlFromPublicEndpoint() {
        S3ObjectStorage storage = new S3ObjectStorage(
                "http://minio-internal.example.com:9000",
                "http://minio.example.com:9000",
                "us-east-1",
                "test-access-key-id", "test-access-key-secret",
                true);

        URI url = URI.create(storage.presignGet("bucket/object", 600));

        assertEquals("minio.example.com", url.getHost());
        assertEquals(9000, url.getPort());
        assertTrue(url.getPath().contains("/bucket/object"),
                "path-style URL should embed bucket in path, was: " + url.getPath());
        assertTrue(url.getQuery().contains("X-Amz-Signature"),
                "presigned URL should carry a SigV4 signature, was: " + url.getQuery());
    }

    @Test
    void presignPutSignsAgainstPresignerWithRequestedDuration() {
        S3Client serviceClient = mock(S3Client.class);
        S3Presigner presigner = mock(S3Presigner.class);
        PresignedPutObjectRequest presigned = PresignedPutObjectRequest.builder()
                .httpRequest(SdkHttpRequest.builder()
                        .protocol("https").host("minio-public.example")
                        .method(SdkHttpMethod.PUT)
                        .encodedPath("bucket/debug/1/k.log.gz").build())
                .expiration(Instant.now().plus(Duration.ofMinutes(20)))
                .signedHeaders(Map.of("host", List.of("minio-public.example")))
                .isBrowserExecutable(false)
                .build();
        when(presigner.presignPutObject(any(PutObjectPresignRequest.class))).thenReturn(presigned);
        S3ObjectStorage storage = new S3ObjectStorage(serviceClient, presigner);

        String url = storage.presignPut("bucket", "debug/1/k.log.gz", Duration.ofMinutes(20));

        assertEquals("https://minio-public.example/bucket/debug/1/k.log.gz", url);
        ArgumentCaptor<PutObjectPresignRequest> cap =
                ArgumentCaptor.forClass(PutObjectPresignRequest.class);
        verify(presigner).presignPutObject(cap.capture());
        verifyNoInteractions(serviceClient);
        assertEquals(Duration.ofMinutes(20), cap.getValue().signatureDuration());
        assertEquals("bucket", cap.getValue().putObjectRequest().bucket());
        assertEquals("debug/1/k.log.gz", cap.getValue().putObjectRequest().key());
    }

    @Test
    void presignPutBuildsUrlFromPublicEndpointWithSignedExpiry() {
        // 本地真实签名（presign 不发网络请求），断言公网 endpoint + TTL 进入签名参数
        S3ObjectStorage storage = new S3ObjectStorage(
                "http://minio-internal.example", "https://minio-public.example", "us-east-1",
                "test-access-key-id", "test-access-key-secret", true);

        String url = storage.presignPut("bucket", "debug/200/DevAgent-run-1.log.gz",
                Duration.ofMinutes(20));

        URI uri = URI.create(url);
        assertEquals("minio-public.example", uri.getHost());
        assertEquals("/bucket/debug/200/DevAgent-run-1.log.gz", uri.getPath());
        assertTrue(uri.getQuery().contains("X-Amz-Signature="));
        assertTrue(uri.getQuery().contains("X-Amz-Expires=1200"));
    }

    @Test
    void putFileReportsS3ErrorCodeAndGenericFailures() throws Exception {
        var file = java.nio.file.Files.createTempFile("storage-stream-failure-", ".log");
        try {
            java.nio.file.Files.write(file, new byte[]{1, 2, 3});
            S3Client failing = mock(S3Client.class);
            when(failing.putObject(any(PutObjectRequest.class), any(RequestBody.class)))
                    .thenThrow((S3Exception) S3Exception.builder()
                            .awsErrorDetails(AwsErrorDetails.builder().errorCode("InternalError").build())
                            .build());
            ObjectStorageException coded = assertThrows(ObjectStorageException.class,
                    () -> new S3ObjectStorage(failing, mock(S3Presigner.class)).putFile("bucket", "key", file));
            assertEquals("InternalError", coded.getErrorCode());

            S3Client broken = mock(S3Client.class);
            when(broken.putObject(any(PutObjectRequest.class), any(RequestBody.class)))
                    .thenThrow(new IllegalStateException("boom"));
            ObjectStorageException generic = assertThrows(ObjectStorageException.class,
                    () -> new S3ObjectStorage(broken, mock(S3Presigner.class)).putFile("bucket", "key", file));
            assertNull(generic.getErrorCode());
        } finally {
            java.nio.file.Files.deleteIfExists(file);
        }
    }
}
