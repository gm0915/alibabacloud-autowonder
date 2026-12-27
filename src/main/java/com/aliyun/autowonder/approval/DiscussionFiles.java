package com.aliyun.autowonder.approval;

import com.aliyun.autowonder.access.WorkspaceDomain;
import com.aliyun.autowonder.access.WorkspaceDomainGuard;
import com.aliyun.autowonder.artifact.ArtifactDO;
import com.aliyun.autowonder.artifact.ArtifactDao;
import com.aliyun.autowonder.artifact.RequirementDocumentService;
import com.aliyun.autowonder.common.error.BizException;
import com.aliyun.autowonder.common.error.ErrorCode;
import com.aliyun.autowonder.json.JSON;
import com.aliyun.autowonder.json.JSONException;
import com.aliyun.autowonder.storage.ObjectStorage;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.util.*;

/** A draft is a normal immutable discussion attachment. Only posted, non-revoked files are discoverable. */
@Service
public class DiscussionFiles {
    public record File(long id, String name, long size, boolean markdown, Long documentId, boolean synced) {}
    public record Edit(String content) {}
    public record Publish(Long documentId) {}
    private static final int MAX_MARKDOWN = 1024 * 1024;
    private final DiscussionService discussions;
    private final DiscussionDao dao;
    private final DiscussionAttachmentService attachments;
    private final ArtifactDao artifacts;
    private final ObjectStorage storage;
    private final RequirementDocumentService documents;
    private final WorkspaceDomainGuard guard;

    public DiscussionFiles(DiscussionService discussions, DiscussionDao dao, DiscussionAttachmentService attachments,
                           ArtifactDao artifacts, ObjectStorage storage, RequirementDocumentService documents,
                           WorkspaceDomainGuard guard) {
        this.discussions = discussions;
        this.dao = dao;
        this.attachments = attachments;
        this.artifacts = artifacts;
        this.storage = storage;
        this.documents = documents;
        this.guard = guard;
    }

    public List<File> list(long tenant, long user, String key) {
        return catalog(discussions.requireReadable(tenant, user, key), false);
    }

    private List<File> catalog(DiscussionDao.DiscussionRow row, boolean lock) {
        Set<Long> visible = new HashSet<>();
        for (String refs : dao.visibleAttachmentRefs(row.id(), lock)) {
            try {
                var entries = JSON.parseArray(refs);
                if (entries == null) continue;
                for (Object entry : entries) {
                    Object candidate = entry instanceof Map<?, ?> object ? object.get("id") : entry;
                    if (String.valueOf(candidate).matches("[1-9][0-9]{0,17}")) {
                        visible.add(Long.parseLong(candidate.toString()));
                    }
                }
            } catch (JSONException ignored) {
                // Legacy free-form attachment labels are not artifact IDs.
            }
        }
        if (visible.isEmpty()) return List.of();
        long tenant = row.tenantId(), workitem = row.workitemId();
        Map<String, ArtifactDO> published = new HashMap<>();
        for (var doc : artifacts.listByWorkitemAndType(tenant, workitem, RequirementDocumentService.TYPE)) {
            published.put(doc.getName(), doc);
        }
        Map<String, File> latest = new LinkedHashMap<>();
        var rows = lock ? artifacts.listDocumentsForUpdate(tenant, "WORKITEM", workitem, DiscussionAttachmentService.TYPE)
                : artifacts.listByWorkitemAndType(tenant, workitem, DiscussionAttachmentService.TYPE);
        for (var item : rows.reversed()) {
            if (!visible.contains(item.getId()) || !belongsTo(row, item)) continue;
            var doc = published.get(RequirementDocumentService.PREFIX + item.getName());
            boolean synced = doc != null && ("discussion:" + item.getId()).equals(sourcePath(doc));
            latest.putIfAbsent(item.getName(), new File(item.getId(), item.getName(), item.getSize(),
                    markdown(item.getName()), doc == null ? null : doc.getId(), synced));
        }
        return List.copyOf(latest.values());
    }

    private static String sourcePath(ArtifactDO doc) {
        if (doc.getMetaJson() == null) return null;
        var meta = JSON.parseObject(doc.getMetaJson());
        return meta != null && "DISCUSSION".equals(meta.getString("source")) ? meta.getString("sourcePath") : null;
    }

    private static boolean belongsTo(DiscussionDao.DiscussionRow row, ArtifactDO item) {
        if (item == null || !Objects.equals(row.tenantId(), item.getTenantId())
                || !Objects.equals(row.workitemId(), item.getWorkitemId())
                || !"WORKITEM".equals(item.getSourceType())
                || !DiscussionAttachmentService.TYPE.equals(item.getType()) || item.getMetaJson() == null) return false;
        var meta = JSON.parseObject(item.getMetaJson());
        return meta != null && Objects.equals(row.id(), meta.getLong("discussionId"));
    }

    static boolean markdown(String name) {
        return name != null && name.toLowerCase(Locale.ROOT).matches(".+\\.(md|markdown)");
    }

    private static File current(List<File> files, long id) {
        return files.stream().filter(f -> f.id() == id).findFirst().orElseThrow(DiscussionFiles::stale);
    }

    public Edit preview(long tenant, long user, String key, long id) {
        var row = discussions.requireReadable(tenant, user, key);
        return new Edit(readMarkdown(row, current(catalog(row, false), id)));
    }

    String readMarkdown(DiscussionDao.DiscussionRow row, File file) {
        if (!file.markdown() || file.size() > MAX_MARKDOWN) throw invalid();
        byte[] data = read(row, file);
        String content = new String(data, StandardCharsets.UTF_8);
        if (!Arrays.equals(data, content.getBytes(StandardCharsets.UTF_8)) || content.indexOf('\0') >= 0) throw invalid();
        return content;
    }

    private byte[] read(DiscussionDao.DiscussionRow row, File file) {
        var item = artifacts.findById(file.id());
        if (!belongsTo(row, item)) throw new BizException(ErrorCode.ARTIFACT_NOT_FOUND);
        var data = storage.get(item.getOssRef(), Math.toIntExact(file.size()));
        if (data == null || data.length != file.size()) throw new BizException(ErrorCode.ARTIFACT_NOT_FOUND);
        return data;
    }

    @Transactional
    public long edit(long tenant, long user, String key, long id, String content) {
        var row = discussions.requireWritable(tenant, user, key);
        var files = catalog(row, true);
        var file = current(files, id);
        long next = save(row, user, file.name(), content, id, files);
        discussions.post(tenant, user, key, new DiscussionService.PostCommand(null, "FILE", null, "[" + next + "]",
                UUID.randomUUID().toString()));
        return next;
    }

    /** Called inside the same transaction that appends the verified Chief/agent reply. */
    DiscussionService.MessageView attach(DiscussionDao.DiscussionRow row, long user, DiscussionService.MessageView reply,
                                         String name, String content, Long baseId) {
        if (reply.attachmentRefs() != null) return reply;
        long next = save(row, user, name, content, baseId, catalog(row, true));
        if (dao.attachReplyFile(row.id(), reply.id(), next) != 1) throw stale();
        return discussions.toView(dao.findMessageInDiscussion(row.id(), reply.id()));
    }

    private long save(DiscussionDao.DiscussionRow row, long user, String name, String content, Long baseId, List<File> files) {
        guard.requireWritableDomains(row.tenantId(), user, "上传讨论附件",
                "access.action.upload_discussion_attachment", WorkspaceDomain.ARTIFACT);
        if (!markdown(name) || !name.matches("[^/\\\\\\p{Cntrl}]{1,180}") || name.contains("..")
                || !name.equals(name.strip()) || content == null || content.isBlank() || content.indexOf('\0') >= 0) throw invalid();
        byte[] bytes = content.getBytes(StandardCharsets.UTF_8);
        if (bytes.length > MAX_MARKDOWN) throw invalid();
        Long latest = files.stream().filter(f -> f.name().equals(name)).map(File::id).findFirst().orElse(null);
        if (!Objects.equals(baseId, latest)) throw stale();
        return attachments.store(row.tenantId(), user, row, name, bytes).id();
    }

    @Transactional
    public String publish(long tenant, long user, String key, long id, Long expectedDocumentId) {
        guard.requireWritableDomains(tenant, user, "上传需求文档", "access.action.upload_requirement_documents",
                WorkspaceDomain.ARTIFACT, WorkspaceDomain.WORKITEM);
        var row = discussions.requireWritable(tenant, user, key);
        var file = current(catalog(row, true), id);
        if (file.synced()) return file.name();
        if (!Objects.equals(file.documentId(), expectedDocumentId)) throw stale();
        documents.syncDiscussionFile(row.workitemId(), tenant, user, id, file.name(), read(row, file), expectedDocumentId);
        return file.name();
    }

    static BizException stale() {
        return BizException.keyed(ErrorCode.CONFLICT, "discussion.error.file_stale", null, "discussion file changed");
    }

    static BizException invalid() {
        return BizException.keyed(ErrorCode.PARAM_INVALID, "discussion.error.file_invalid", null, "invalid Markdown draft");
    }
}
