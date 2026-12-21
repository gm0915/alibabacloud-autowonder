package com.aliyun.autowonder.auth.directory;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Date;

@Service
public class DirectoryScheduleService {
    private final DirectoryScheduleDao dao;
    private final DirectoryWriteDao writes;

    public DirectoryScheduleService(DirectoryScheduleDao dao, DirectoryWriteDao writes) {
        this.dao = dao;
        this.writes = writes;
    }

    public boolean ready(Long source, int intervalMinutes, Date lastSuccess) {
        var state = dao.state(source);
        long now = System.currentTimeMillis();
        if (state != null && state.get("next_attempt_at") instanceof Date next)
            return !next.after(new Date(now));
        return lastSuccess == null || now - lastSuccess.getTime() >= intervalMinutes * 60000L;
    }

    public Date nextRetry(Long source) {
        var state = dao.state(source);
        return state != null
                        && "FAILED".equals(state.get("last_status"))
                        && state.get("next_attempt_at") instanceof Date next
                        && next.after(new Date())
                ? next
                : null;
    }

    @Transactional
    public void completed(Long source, String status, int intervalMinutes, long retryAfterSeconds) {
        writes.lockSource(source);
        var previous = dao.state(source);
        int failures =
                "FAILED".equals(status)
                        ? (previous != null
                                                && previous.get("consecutive_failures")
                                                        instanceof Number n
                                        ? n.intValue()
                                        : 0)
                                + 1
                        : 0;
        long delay =
                "FAILED".equals(status)
                        ? retryDelaySeconds(failures, retryAfterSeconds)
                        : intervalMinutes * 60L;
        dao.save(
                source,
                "PENDING_REVIEW".equals(status)
                        ? null
                        : new Date(System.currentTimeMillis() + delay * 1000L),
                failures,
                status);
    }

    static long retryDelaySeconds(int failures, long retryAfterSeconds) {
        return Math.max(
                Math.min(3600, 60L << Math.min(6, Math.max(0, failures - 1))),
                Math.max(0, retryAfterSeconds));
    }
}
