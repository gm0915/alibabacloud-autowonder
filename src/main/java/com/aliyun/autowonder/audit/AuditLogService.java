package com.aliyun.autowonder.audit;

import com.aliyun.autowonder.json.JSON;
import com.aliyun.autowonder.json.JSONObject;
import com.aliyun.autowonder.agent.AgentDO;
import com.aliyun.autowonder.agent.AgentDao;
import com.aliyun.autowonder.audit.dto.AuditLogPageVO;
import com.aliyun.autowonder.audit.dto.AuditLogQuery;
import com.aliyun.autowonder.audit.dto.AuditLogVO;
import com.aliyun.autowonder.common.error.KeyedIllegalArgumentException;
import com.aliyun.autowonder.user.UserAccountStates;
import com.aliyun.autowonder.user.UserDO;
import com.aliyun.autowonder.user.UserDao;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Service
public class AuditLogService {

    private static final Logger log = LoggerFactory.getLogger(AuditLogService.class);
    private static final int MAX_DETAIL_JSON_CHARS = 4000;
    // audit_log.module / action / target_type are VARCHAR(64); longer values lose the whole row.
    private static final int MAX_COLUMN_CHARS = 64;
    private static final ZoneId AUDIT_WALL_CLOCK_ZONE = ZoneId.of("Asia/Shanghai");

    private final AuditLogDao auditLogDao;
    private final UserDao userDao;
    private final AgentDao agentDao;

    public AuditLogService(AuditLogDao auditLogDao, UserDao userDao, AgentDao agentDao) {
        this.auditLogDao = auditLogDao;
        this.userDao = userDao;
        this.agentDao = agentDao;
    }

    public void record(AuditLogRecord record) {
        AuditLogDO logDO = toLogDO(record);
        if (logDO == null) {
            return;
        }
        try {
            auditLogDao.insert(logDO);
        } catch (Exception e) {
            log.warn("audit log record skipped module={} action={} tenantId={}",
                    record.getModule(), record.getAction(), record.getTenantId(), e);
        }
    }

    public void recordRequired(AuditLogRecord record) {
        AuditLogDO logDO = toLogDO(record);
        if (logDO == null) {
            throw new IllegalStateException("Required audit record is invalid");
        }
        auditLogDao.insert(logDO);
    }

    /**
     * 列表分页：带 cursor 时走键集分页，否则保留 page/offset 语义以兼容旧客户端。
     * 无论哪种模式都多取一行判断 hasMore，列表页不再单独执行全量 COUNT。
     */
    public AuditLogPageVO searchPage(AuditLogQuery query, long tenantId, int page, int size, String cursor) {
        int sz = Math.min(Math.max(size, 1), 100);
        Cursor decoded = decodeCursor(cursor);
        LocalDateTime startTime = toShanghaiWallClock(query.getStartTime());
        LocalDateTime endTime = toShanghaiWallClock(query.getEndTime());
        List<AuditLogDO> fetched;
        if (decoded != null) {
            fetched = auditLogDao.searchByCursor(tenantId, query.getModule(), query.getAction(),
                    query.getRiskLevel(), query.getActorType(), query.getActorId(),
                    query.getTargetType(), query.getTargetId(),
                    startTime, endTime, query.getKeyword(),
                    decoded.createdAt(), decoded.id(), sz + 1);
        } else {
            int offset = (Math.max(page, 1) - 1) * sz;
            fetched = auditLogDao.search(tenantId, query.getModule(), query.getAction(),
                    query.getRiskLevel(), query.getActorType(), query.getActorId(),
                    query.getTargetType(), query.getTargetId(),
                    startTime, endTime, query.getKeyword(), offset, sz + 1);
        }
        boolean hasMore = fetched.size() > sz;
        List<AuditLogDO> pageRows = hasMore ? fetched.subList(0, sz) : fetched;
        List<AuditLogVO> result = new ArrayList<>(pageRows.size());
        for (AuditLogDO log : pageRows) {
            result.add(toVO(log));
        }
        AuditLogPageVO pageVO = new AuditLogPageVO();
        pageVO.setList(result);
        pageVO.setHasMore(hasMore);
        pageVO.setNextCursor(hasMore && !pageRows.isEmpty() ? nextCursorOf(pageRows.get(pageRows.size() - 1)) : null);
        return pageVO;
    }

    private String nextCursorOf(AuditLogDO last) {
        if (last.getGmtCreate() == null || last.getId() == null) {
            return null;
        }
        return last.getGmtCreate().getTime() + ":" + last.getId();
    }

    static Cursor decodeCursor(String cursor) {
        if (cursor == null || cursor.isBlank()) {
            return null;
        }
        try {
            String[] parts = cursor.split(":", -1);
            if (parts.length != 2) {
                throw new IllegalArgumentException("cursor must contain time and id");
            }
            long millis = Long.parseLong(parts[0]);
            long id = Long.parseLong(parts[1]);
            if (millis < 0 || id <= 0) {
                throw new IllegalArgumentException("cursor out of range");
            }
            return new Cursor(new Date(millis), id);
        } catch (RuntimeException e) {
            throw new KeyedIllegalArgumentException("audit.log.cursor_invalid", null, "invalid audit log cursor");
        }
    }

    record Cursor(Date createdAt, long id) {
    }

    public int count(AuditLogQuery query, long tenantId) {
        return auditLogDao.countSearch(tenantId, query.getModule(), query.getAction(),
                query.getRiskLevel(), query.getActorType(), query.getActorId(),
                query.getTargetType(), query.getTargetId(),
                toShanghaiWallClock(query.getStartTime()), toShanghaiWallClock(query.getEndTime()),
                query.getKeyword());
    }

    // 入参是 ISO instant，而 gmt_create 存上海墙钟 DATETIME；直接比较会让 MySQL 丢弃 Z/偏移并整体偏移。
    static LocalDateTime toShanghaiWallClock(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return OffsetDateTime.parse(value).atZoneSameInstant(AUDIT_WALL_CLOCK_ZONE).toLocalDateTime();
        } catch (DateTimeParseException offsetFailure) {
            try {
                return LocalDateTime.parse(value);
            } catch (DateTimeParseException invalid) {
                log.warn("audit log time filter ignored, unparseable value={}", value);
                return null;
            }
        }
    }

    private AuditLogDO toLogDO(AuditLogRecord record) {
        if (record == null || record.getTenantId() <= 0
                || isBlank(record.getModule()) || isBlank(record.getAction())) {
            return null;
        }
        AuditLogDO logDO = new AuditLogDO();
        logDO.setTenantId(record.getTenantId());
        logDO.setActorId(record.getActorId());
        logDO.setModule(clampColumn(record.getModule()));
        logDO.setAction(clampColumn(record.getAction()));
        logDO.setTargetType(clampColumn(record.getTargetType()));
        logDO.setTargetId(record.getTargetId());
        logDO.setDetailJson(buildDetail(record));
        return logDO;
    }

    private String buildDetail(AuditLogRecord record) {
        Map<String, Object> detail = new LinkedHashMap<>();
        put(detail, "actorType", record.getActorType());
        put(detail, "triggerType", record.getTriggerType());
        put(detail, "triggerSource", record.getTriggerSource());
        put(detail, "eventType", record.getEventType());
        if (record.getDetail() != null) {
            record.getDetail().forEach((key, value) -> put(detail, key, sanitize(value)));
        }
        String json = JSON.toJSONString(detail);
        if (json.length() <= MAX_DETAIL_JSON_CHARS) {
            return json;
        }
        JSONObject truncated = new JSONObject();
        truncated.put("actorType", record.getActorType());
        truncated.put("triggerType", record.getTriggerType());
        truncated.put("triggerSource", record.getTriggerSource());
        truncated.put("eventType", record.getEventType());
        truncated.put("truncated", true);
        truncated.put("originalLength", json.length());
        return truncated.toJSONString();
    }

    private void put(Map<String, Object> detail, String key, Object value) {
        if (value != null && !(value instanceof String text && text.isBlank())) {
            detail.put(key, value);
        }
    }

    private Object sanitize(Object value) {
        if (value instanceof String text) {
            return text.length() > 512 ? text.substring(0, 512) : text;
        }
        return value;
    }

    private boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    private String clampColumn(String value) {
        if (value == null || value.length() <= MAX_COLUMN_CHARS) {
            return value;
        }
        return value.substring(0, MAX_COLUMN_CHARS);
    }

    private AuditLogVO toVO(AuditLogDO log) {
        AuditLogVO vo = new AuditLogVO();
        vo.setId(log.getId());
        vo.setActorId(log.getActorId());
        String actorType = actorTypeOf(log.getDetailJson());
        vo.setActorType(actorType);
        vo.setActorName(resolveActorName(actorType, log.getActorId()));
        vo.setModule(log.getModule());
        vo.setAction(log.getAction());
        vo.setRiskLevel(log.getRiskLevel());
        vo.setTargetType(log.getTargetType());
        vo.setTargetId(log.getTargetId());
        vo.setDetailJson(log.getDetailJson());
        vo.setGmtCreate(log.getGmtCreate());
        return vo;
    }

    private String actorTypeOf(String detailJson) {
        if (detailJson == null || detailJson.isBlank()) {
            return null;
        }
        try {
            return JSON.parseObject(detailJson).getString("actorType");
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    private String resolveActorName(String actorType, Long actorId) {
        if (actorId == null || actorType == null) {
            return null;
        }
        try {
            if ("AGENT".equals(actorType)) {
                AgentDO agent = agentDao.findById(actorId);
                return agent == null ? null : agent.getName();
            }
            if ("HUMAN".equals(actorType)) {
                return UserAccountStates.displayName(userDao.findByIdIncludingDeleted(actorId));
            }
        } catch (Exception e) {
            log.warn("audit actor name resolve skipped actorType={} actorId={}", actorType, actorId, e);
        }
        return null;
    }
}
