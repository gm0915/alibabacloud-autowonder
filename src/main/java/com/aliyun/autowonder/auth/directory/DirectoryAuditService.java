package com.aliyun.autowonder.auth.directory;

import com.aliyun.autowonder.context.AutoWonderContext;

import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Map;

@Service
public class DirectoryAuditService {
    private static final ThreadLocal<Long> RUN = new ThreadLocal<>();
    private final DirectoryAuditDao dao;

    public DirectoryAuditService(DirectoryAuditDao dao) {
        this.dao = dao;
    }

    static void run(Long id) {
        if (id == null) RUN.remove();
        else RUN.set(id);
    }

    public void write(
            Long source,
            Long user,
            Long version,
            String event,
            String target,
            String before,
            String after,
            String category) {
        dao.insert(
                source,
                user,
                RUN.get(),
                version,
                event,
                target,
                mask(before),
                mask(after),
                category,
                AutoWonderContext.get().getUserId());
    }

    public List<Map<String, Object>> list(Long source) {
        return dao.list(source);
    }

    static String mask(String value) {
        if (value == null) return null;
        if (value.isEmpty()) return "";
        return value.substring(0, 1)
                + "***"
                + (value.length() > 5 ? value.substring(value.length() - 2) : "");
    }
}
