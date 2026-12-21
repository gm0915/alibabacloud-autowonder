package com.aliyun.autowonder.workitem;

import com.aliyun.autowonder.dispatch.DispatchDO;
import com.aliyun.autowonder.dispatch.DispatchDao;
import com.aliyun.autowonder.dispatch.DispatchService;
import com.aliyun.autowonder.json.JSON;
import com.aliyun.autowonder.json.JSONObject;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * Backfills the formal dispatch id onto the ASSIGN event of a manual reassignment. The event and
 * the dispatch are written by different transactions (the dispatch is created after commit), so the
 * link is recorded once the dispatch exists. Only same-tenant, same-workitem formal dispatches are
 * accepted; a failed lookup leaves the event untouched instead of guessing a target.
 */
@Component
public class AssignDispatchLinkService {

    private static final Logger log = LoggerFactory.getLogger(AssignDispatchLinkService.class);

    private final WorkitemEventDao eventDao;
    private final DispatchDao dispatchDao;

    public AssignDispatchLinkService(WorkitemEventDao eventDao, DispatchDao dispatchDao) {
        this.eventDao = eventDao;
        this.dispatchDao = dispatchDao;
    }

    public void link(long tenantId, long workitemId, Long assignEventId, Long dispatchId) {
        if (assignEventId == null || dispatchId == null) {
            return;
        }
        try {
            WorkitemEventDO event = eventDao.findById(tenantId, assignEventId);
            linkEvent(tenantId, workitemId, event, dispatchId);
        } catch (RuntimeException failure) {
            log.warn("assign dispatch link skipped tenantId={} workitemId={} assignEventId={} dispatchId={}",
                    tenantId, workitemId, assignEventId, dispatchId, failure);
        }
    }

    /**
     * Backfill for paths whose dispatch is created long after the ASSIGN event (deferred start,
     * restart after commit). Only the latest matching assignment written before the dispatch is
     * considered, so a newer reassignment is never attributed to this dispatch.
     */
    public void linkLatest(long tenantId, long workitemId, Long agentId, Long dispatchId) {
        if (agentId == null || dispatchId == null) {
            return;
        }
        try {
            DispatchDO dispatch = dispatchDao.findById(dispatchId);
            WorkitemEventDO latest = null;
            for (WorkitemEventDO event : safeList(eventDao.listAssignEventsByWorkitemIds(
                    tenantId, List.of(workitemId)))) {
                if (event == null || event.getId() == null || event.getGmtCreate() == null
                        || event.getDetailJson() == null || event.getDetailJson().isBlank()
                        || !WorkitemEventType.ASSIGN.code().equals(event.getEventType())
                        || !String.valueOf(agentId).equals(event.getToVal())) {
                    continue;
                }
                if (dispatch != null && dispatch.getGmtCreate() != null
                        && event.getGmtCreate().after(dispatch.getGmtCreate())) {
                    continue;
                }
                JSONObject detail = parse(event.getDetailJson());
                if (!"AGENT".equals(detail.getString("toType")) || detail.containsKey("toDispatchId")) {
                    continue;
                }
                if (latest == null || event.getId() > latest.getId()) {
                    latest = event;
                }
            }
            linkEvent(tenantId, workitemId, latest, dispatchId);
        } catch (RuntimeException failure) {
            log.warn("latest assign dispatch link skipped tenantId={} workitemId={} agentId={} dispatchId={}",
                    tenantId, workitemId, agentId, dispatchId, failure);
        }
    }

    private void linkEvent(long tenantId, long workitemId, WorkitemEventDO event, Long dispatchId) {
        if (event == null || !Long.valueOf(tenantId).equals(event.getTenantId())
                || !Long.valueOf(workitemId).equals(event.getWorkitemId())
                || !WorkitemEventType.ASSIGN.code().equals(event.getEventType())) {
            return;
        }
        DispatchDO dispatch = dispatchDao.findById(dispatchId);
        if (dispatch == null || !Long.valueOf(tenantId).equals(dispatch.getTenantId())
                || !Long.valueOf(workitemId).equals(dispatch.getWorkitemId())
                || DispatchService.isInteractionDispatchValue(dispatch)) {
            return;
        }
        JSONObject detail = parse(event.getDetailJson());
        if (detail.containsKey("toDispatchId")) {
            return;
        }
        detail.put("toDispatchId", dispatchId);
        // The conditional UPDATE makes the first writer win: a concurrent dispatch that read the
        // same unlinked event can never overwrite the recorded target.
        if (eventDao.updateAssignDetailJson(tenantId, event.getId(), detail.toJSONString()) == 0) {
            log.debug("assign dispatch link lost the race tenantId={} workitemId={} eventId={} dispatchId={}",
                    tenantId, workitemId, event.getId(), dispatchId);
        }
    }

    private List<WorkitemEventDO> safeList(List<WorkitemEventDO> rows) {
        return rows == null ? List.of() : rows;
    }

    private JSONObject parse(String detailJson) {
        if (detailJson == null || detailJson.isBlank()) {
            return new JSONObject();
        }
        try {
            JSONObject parsed = JSON.parseObject(detailJson);
            return parsed == null ? new JSONObject() : parsed;
        } catch (RuntimeException ignored) {
            return new JSONObject();
        }
    }
}
