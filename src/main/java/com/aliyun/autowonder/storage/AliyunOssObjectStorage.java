package com.aliyun.autowonder.storage;

import com.aliyun.oss.HttpMethod;
import com.aliyun.oss.OSS;
import com.aliyun.oss.OSSClientBuilder;
import com.aliyun.oss.OSSException;
import com.aliyun.oss.model.GeneratePresignedUrlRequest;
import com.aliyun.oss.model.OSSObject;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.net.URL;
import java.time.Duration;
import java.util.Date;

public class AliyunOssObjectStorage implements ObjectStorage, AutoCloseable {

    private static final Logger LOGGER = LoggerFactory.getLogger(AliyunOssObjectStorage.class);

    private final OSS serviceClient;
    private final OSS publicClient;
    private final OssStsPresigner stsPresigner;
    private boolean closed;

    public AliyunOssObjectStorage(String endpoint, String publicEndpoint,
                                  String accessKeyId, String accessKeySecret) {
        this(new OSSClientBuilder().build(endpoint, accessKeyId, accessKeySecret),
                new OSSClientBuilder().build(publicEndpoint, accessKeyId, accessKeySecret));
    }

    AliyunOssObjectStorage(OSS serviceClient, OSS publicClient) {
        this.serviceClient = serviceClient;
        this.publicClient = publicClient;
        this.stsPresigner = null;
    }

    AliyunOssObjectStorage(OSS serviceClient, OssStsPresigner stsPresigner) {
        this.serviceClient = serviceClient; this.publicClient = null; this.stsPresigner = stsPresigner;
    }

    static AliyunOssObjectStorage withSts(OssProperties properties) {
        var signer = new OssStsPresigner(properties.resolvePublicEndpoint(),
                new OssStsCredentialsLoader(properties), java.time.Clock.systemUTC());
        try {
            return new AliyunOssObjectStorage(new OSSClientBuilder().build(properties.getEndpoint(),
                    properties.getAccessKeyId(), properties.getAccessKeySecret()), signer);
        } catch (RuntimeException failure) { signer.close(); throw failure; }
    }

    @Override
    public StoredObject put(String bucket, String key, byte[] data) {
        try {
            serviceClient.putObject(bucket, key, new ByteArrayInputStream(data));
            return new StoredObject(bucket + "/" + key, StorageRefs.md5Hex(data), data.length);
        } catch (OSSException e) {
            LOGGER.error("oss put failed bucket={} key={} errorCode={}", bucket, key, e.getErrorCode(), e);
            throw new ObjectStorageException("oss put failed", bucket, key, e.getErrorCode(), e);
        } catch (Exception e) {
            LOGGER.error("oss put failed bucket={} key={}", bucket, key, e);
            throw new ObjectStorageException("oss put failed", bucket, key, null, e);
        }
    }

    @Override
    public byte[] get(String ossRef) {
        return get(ossRef, Integer.MAX_VALUE);
    }

    @Override
    public byte[] get(String ossRef, int maxBytes) {
        if (maxBytes < 0) throw new IllegalArgumentException("Negative object size limit");
        String[] bk = StorageRefs.split(ossRef);
        try (OSSObject obj = serviceClient.getObject(bk[0], bk[1]);
             InputStream in = obj.getObjectContent()) {
            try {
                var metadata = obj.getObjectMetadata();
                if (metadata != null && metadata.getContentLength() > maxBytes) throw new SizeLimitExceededException();
                byte[] bytes = in.readNBytes(maxBytes);
                if (in.read() != -1) throw new SizeLimitExceededException();
                return bytes;
            } catch (Exception failure) {
                try { obj.forcedClose(); } catch (Exception abortFailure) { failure.addSuppressed(abortFailure); }
                throw failure;
            }
        } catch (SizeLimitExceededException e) {
            throw e;
        } catch (OSSException e) {
            String code = e.getErrorCode();
            if ("NoSuchKey".equals(code) || "404".equals(code)) {
                LOGGER.info("oss object not found ref={}", ossRef);
                return null;
            }
            LOGGER.error("oss get failed ref={} errorCode={}", ossRef, code, e);
            throw new ObjectStorageException("oss get failed", bk[0], bk[1], code, e);
        } catch (Exception e) {
            LOGGER.error("oss get failed ref={} errorType={}", ossRef, e.getClass().getSimpleName(), e);
            throw new ObjectStorageException("oss get failed", bk[0], bk[1], null, e);
        }
    }

    @Override
    public InputStream openStream(String ossRef) {
        String[] bk = StorageRefs.split(ossRef);
        try {
            OSSObject obj = serviceClient.getObject(bk[0], bk[1]);
            return obj.getObjectContent();
        } catch (OSSException e) {
            String code = e.getErrorCode();
            if ("NoSuchKey".equals(code) || "404".equals(code)) {
                LOGGER.info("oss object not found ref={}", ossRef);
                return null;
            }
            LOGGER.error("oss stream failed ref={} errorCode={}", ossRef, code, e);
            throw new ObjectStorageException("oss stream failed", bk[0], bk[1], code, e);
        } catch (Exception e) {
            LOGGER.error("oss stream failed ref={} errorType={}", ossRef, e.getClass().getSimpleName(), e);
            throw new ObjectStorageException("oss stream failed", bk[0], bk[1], null, e);
        }
    }

    @Override
    public StoredObject putFile(String bucket, String key, java.nio.file.Path file) {
        try (InputStream input = java.nio.file.Files.newInputStream(file)) {
            var metadata = new com.aliyun.oss.model.ObjectMetadata();
            metadata.setContentLength(java.nio.file.Files.size(file));
            serviceClient.putObject(bucket, key, input, metadata);
            return new StoredObject(bucket + "/" + key, StorageRefs.md5Hex(file), metadata.getContentLength());
        } catch (OSSException failure) {
            throw new ObjectStorageException("oss file upload failed", bucket, key, failure.getErrorCode(), failure);
        } catch (Exception failure) {
            throw new ObjectStorageException("oss file upload failed", bucket, key, null, failure);
        }
    }

    @Override
    public String presignGet(String ossRef, int ttlSeconds) {
        String[] bk = StorageRefs.split(ossRef);
        Date expiry = new Date(System.currentTimeMillis() + ttlSeconds * 1000L);
        GeneratePresignedUrlRequest req = new GeneratePresignedUrlRequest(bk[0], bk[1]);
        req.setExpiration(expiry);
        URL url = sign(req, Duration.ofSeconds(ttlSeconds));
        return forceHttps(url.toString());
    }

    private String forceHttps(String url) {
        if (url != null && url.regionMatches(true, 0, "http://", 0, "http://".length())) {
            return "https://" + url.substring("http://".length());
        }
        return url;
    }

    @Override
    public String presignPut(String bucket, String key, Duration ttl) {
        return presignPut(bucket, key, ttl, null);
    }

    @Override
    public String presignPut(String bucket, String key, Duration ttl, String contentType) {
        Date expiry = new Date(System.currentTimeMillis() + ttl.toMillis());
        GeneratePresignedUrlRequest req = new GeneratePresignedUrlRequest(bucket, key);
        req.setExpiration(expiry);
        req.setMethod(HttpMethod.PUT);
        if (contentType != null) req.setContentType(contentType);
        URL url = sign(req, ttl);
        return forceHttps(url.toString());
    }

    private URL sign(GeneratePresignedUrlRequest request, Duration ttl) {
        return stsPresigner == null ? publicClient.generatePresignedUrl(request) : stsPresigner.sign(request, ttl);
    }

    @Override public synchronized void close() {
        if (closed) return;
        closed = true;
        try { serviceClient.shutdown(); }
        finally {
            if (stsPresigner != null) stsPresigner.close();
            else if (publicClient != serviceClient) publicClient.shutdown();
        }
    }

    @Override
    public boolean exists(String ossRef) {
        String[] bk = StorageRefs.split(ossRef);
        return serviceClient.doesObjectExist(bk[0], bk[1]);
    }

    @Override
    public void delete(String ossRef) {
        String[] bk = StorageRefs.split(ossRef);
        try {
            serviceClient.deleteObject(bk[0], bk[1]);
        } catch (Exception e) {
            LOGGER.warn("oss delete failed ref={}", ossRef, e);
        }
    }
    @Override public boolean supportsListing() { return true; }
    @Override public ObjectPage listPage(String bucket,String prefix,String cursor,int limit) {
        if(limit<1 || limit>100) throw new IllegalArgumentException("invalid object page bound");
        var request=new com.aliyun.oss.model.ListObjectsV2Request(bucket);
        request.setPrefix(prefix);request.setContinuationToken(cursor);request.setMaxKeys(limit);
        var response=serviceClient.listObjectsV2(request);
        return new ObjectPage(response.getObjectSummaries().stream().map(com.aliyun.oss.model.OSSObjectSummary::getKey).toList(),response.isTruncated()?response.getNextContinuationToken():null);
    }
}
