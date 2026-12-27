package com.aliyun.autowonder.approval;

import com.aliyun.autowonder.access.WorkspaceDomain;
import com.aliyun.autowonder.access.WorkspaceDomainGuard;
import com.aliyun.autowonder.artifact.ArtifactDO;
import com.aliyun.autowonder.artifact.ArtifactDao;
import com.aliyun.autowonder.artifact.ArtifactService;
import com.aliyun.autowonder.common.error.BizException;
import com.aliyun.autowonder.common.error.ErrorCode;
import com.aliyun.autowonder.json.JSON;
import com.aliyun.autowonder.storage.ObjectStorage;
import com.aliyun.autowonder.storage.OssProperties;
import com.aliyun.autowonder.storage.StoredObject;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Discussion attachments are workitem-scoped artifacts; links always re-check discussion access. */
@Service
public class DiscussionAttachmentService {

    public static final String TYPE = "DISCUSSION_ATTACHMENT";
    private static final int MAX_FILES = 5;
    private static final long MAX_FILE_BYTES = 10L * 1024L * 1024L;
    private static final long MAX_TOTAL_BYTES = 20L * 1024L * 1024L;

    public record AttachmentView(long id, String name, long size) {}

    private final DiscussionService discussions;
    private final ObjectStorage storage;
    private final ArtifactDao artifactDao;
    private final ArtifactService artifactService;
    private final String artifactBucket;
    private final WorkspaceDomainGuard domainGuard;

    public DiscussionAttachmentService(DiscussionService discussions, ObjectStorage storage,
            ArtifactDao artifactDao, ArtifactService artifactService, OssProperties ossProperties,
            WorkspaceDomainGuard domainGuard) {
        this.discussions = discussions;
        this.storage = storage;
        this.artifactDao = artifactDao;
        this.artifactService = artifactService;
        this.domainGuard = domainGuard;
        this.artifactBucket = ossProperties.getArtifactBucket() != null
                ? ossProperties.getArtifactBucket() : "autowonder-artifact-daily";
    }

    @Transactional
    public List<AttachmentView> upload(long tenantId, long userId, String discussionKey, MultipartFile[] files)
            throws IOException {
        domainGuard.requireWritableDomains(tenantId, userId, "上传讨论附件",
                "access.action.upload_discussion_attachment", WorkspaceDomain.ARTIFACT);
        DiscussionDao.DiscussionRow discussion = discussions.requireWritable(tenantId, userId, discussionKey);
        if (files == null || files.length == 0) {
            throw problem("discussion.error.attachment_invalid", "attachment files are required");
        }
        if (files.length > MAX_FILES) {
            throw problem("discussion.error.attachment_invalid", "too many attachment files");
        }
        List<byte[]> contents = new ArrayList<>(files.length);
        List<String> names = new ArrayList<>(files.length);
        long total = 0;
        for (MultipartFile file : files) {
            byte[] bytes = file == null ? null : file.getBytes();
            if (bytes == null || bytes.length == 0) {
                throw problem("discussion.error.attachment_invalid", "empty attachment file");
            }
            if (bytes.length > MAX_FILE_BYTES) {
                throw problem("discussion.error.attachment_invalid", "attachment file is too large");
            }
            total += bytes.length;
            if (total > MAX_TOTAL_BYTES) {
                throw problem("discussion.error.attachment_invalid", "attachments are too large");
            }
            contents.add(bytes);
            names.add(sanitize(file.getOriginalFilename()));
        }
        List<AttachmentView> views = new ArrayList<>(files.length);
        for (int i = 0; i < contents.size(); i++) {
            views.add(store(tenantId, userId, discussion, names.get(i), contents.get(i)));
        }
        return views;
    }

    public String downloadUrl(long tenantId, long userId, String discussionKey, long artifactId) {
        DiscussionDao.DiscussionRow discussion = discussions.requireReadable(tenantId, userId, discussionKey);
        ArtifactDO artifact = artifactDao.findById(artifactId);
        if (artifact == null || !Long.valueOf(tenantId).equals(artifact.getTenantId())
                || !Long.valueOf(discussion.workitemId()).equals(artifact.getWorkitemId())
                || !TYPE.equals(artifact.getType())) {
            throw new BizException(ErrorCode.ARTIFACT_NOT_FOUND);
        }
        return artifactService.getDownloadUrl(artifactId, tenantId);
    }

    AttachmentView store(long tenantId, long userId, DiscussionDao.DiscussionRow discussion,
            String filename, byte[] bytes) {
        String key = "t/" + tenantId + "/workitem/" + discussion.workitemId() + "/discussion/"
                + discussion.id() + "/" + UUID.randomUUID().toString().replace("-", "") + "-" + filename;
        StoredObject stored;
        try {
            stored = storage.put(artifactBucket, key, bytes);
        } catch (RuntimeException failure) {
            throw new BizException(ErrorCode.STORAGE_ERROR);
        }
        ArtifactDO artifact = new ArtifactDO();
        artifact.setTenantId(tenantId);
        artifact.setWorkitemId(discussion.workitemId());
        artifact.setName(filename);
        artifact.setType(TYPE);
        artifact.setOssRef(stored.getOssRef());
        artifact.setSize(stored.getSize());
        Map<String, Object> meta = new LinkedHashMap<>();
        meta.put("source", "DISCUSSION");
        meta.put("discussionId", discussion.id());
        meta.put("uploader", userId);
        artifact.setMetaJson(JSON.toJSONString(meta));
        try {
            artifactDao.insert(artifact);
        } catch (RuntimeException failure) {
            storage.delete(stored.getOssRef());
            throw failure;
        }
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override public void afterCompletion(int status) {
                    if (status == STATUS_ROLLED_BACK) storage.delete(stored.getOssRef());
                }
            });
        }
        return new AttachmentView(artifact.getId(), filename, stored.getSize());
    }

    private static String sanitize(String raw) {
        String name = raw == null ? "" : raw;
        name = name.replace('\\', '/');
        int slash = name.lastIndexOf('/');
        if (slash >= 0) {
            name = name.substring(slash + 1);
        }
        name = name.replaceAll("[\\p{Cntrl}]", "").trim();
        if (name.isEmpty() || ".".equals(name) || "..".equals(name)) {
            name = "attachment";
        }
        return name.length() > 180 ? name.substring(name.length() - 180) : name;
    }

    private static BizException problem(String key, String diagnostic) {
        return BizException.keyed(ErrorCode.CONFLICT, key, new Object[0], diagnostic);
    }
}
