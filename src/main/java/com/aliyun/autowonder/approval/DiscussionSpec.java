package com.aliyun.autowonder.approval;

import com.aliyun.autowonder.artifact.RequirementDocumentService;
import com.aliyun.autowonder.clarification.ClarificationDao;
import com.aliyun.autowonder.json.JSON;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Requirement documents are immutable. Recheck their IDs and the editable clarification before publishing. */
@Service
class DiscussionSpec {
    private final ClarificationDao clarifications;
    private final RequirementDocumentService documents;

    DiscussionSpec(ClarificationDao clarifications, RequirementDocumentService documents) {
        this.clarifications = clarifications;
        this.documents = documents;
    }

    record Document(long id, String name, Long size) {}
    record Snapshot(String clarification, List<Document> documents) {}

    Snapshot snapshot(DiscussionDao.DiscussionRow row) {
        var clarification = clarifications.findByWorkitem(row.workitemId());
        String text = clarification != null && Long.valueOf(row.tenantId()).equals(clarification.getTenantId())
                ? clarification.getContentMd() : null;
        var specs = documents.list(row.workitemId(), row.tenantId()).stream()
                .filter(doc -> isSpec(doc.getName()))
                .map(doc -> new Document(doc.getId(), doc.getName(), doc.getSize()))
                .sorted(Comparator.comparingLong(Document::id).reversed()).toList();
        return new Snapshot(text, specs);
    }

    private static boolean isSpec(String name) {
        if (name == null) return false;
        String file = name.substring(name.lastIndexOf('/') + 1).toLowerCase(Locale.ROOT);
        return (file.endsWith(".md") || file.endsWith(".txt") || file.endsWith(".markdown"))
                && (file.contains("spec") || file.contains("clarification") || file.contains("澄清")
                    || file.contains("需求规格") || file.contains("需求说明"));
    }

    String render(DiscussionDao.DiscussionRow row, Snapshot snapshot) {
        StringBuilder out = new StringBuilder();
        if (snapshot.clarification() != null && !snapshot.clarification().isBlank()) {
            out.append(JSON.toJSONString(Map.of("clarification", excerpt(snapshot.clarification(), 6000)))).append('\n');
        }
        int budget = 12000;
        for (Document doc : snapshot.documents()) {
            if (budget <= 0 || doc.size() == null || doc.size() > 1024 * 1024) {
                out.append(JSON.toJSONString(Map.of("notRead", doc.name()))).append('\n');
                continue;
            }
            var content = documents.readDocument(row.workitemId(), doc.id(), row.tenantId());
            String text = excerpt(new String(content.bytes(), StandardCharsets.UTF_8), budget);
            out.append(JSON.toJSONString(Map.of("file", doc.name(), "text", text))).append('\n');
            budget -= text.length();
        }
        return out.toString();
    }

    private static String excerpt(String value, int limit) {
        return value.codePointCount(0, value.length()) <= limit ? value
                : value.substring(0, value.offsetByCodePoints(0, limit)) + "…";
    }
}
