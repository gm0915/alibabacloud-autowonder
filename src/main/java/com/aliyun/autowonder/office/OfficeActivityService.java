package com.aliyun.autowonder.office;

import com.aliyun.autowonder.dispatch.DispatchStatus;
import com.aliyun.autowonder.executor.ExecutorDO;
import com.aliyun.autowonder.executor.ExecutorDao;
import com.aliyun.autowonder.executor.ExecutorDispatchSnapshot;
import com.aliyun.autowonder.executor.ExecutorRegistry;
import com.aliyun.autowonder.json.JSON;
import com.aliyun.autowonder.json.JSONObject;
import com.aliyun.autowonder.workitem.WorkitemDao;
import com.aliyun.autowonder.workitem.WorkitemDO;
import com.aliyun.autowonder.workitem.WorkitemEventDao;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Timestamp;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * Projects the office from durable business records. Redis is consulted only for current executor
 * presence/inventory; it is never the event source, so reconnects and multi-node delivery cannot
 * make a real assignment, handoff or delivery disappear.
 */
@Service
public class OfficeActivityService {
    private static final long HISTORY_MILLIS = Duration.ofHours(24).toMillis();
    private static final int HISTORY_LIMIT = 200;
    private static final int CONVERSATION_LOOKUP_BATCH_SIZE = 500;
    private static final Set<String> RUNNABLE = Set.of(
            DispatchStatus.ACKED, DispatchStatus.RUNNING, DispatchStatus.PAUSING, DispatchStatus.WAITING_FOR_PAUSE,
            DispatchStatus.PAUSE_FAILED);
    private static final Set<String> PREPARING = Set.of(
            DispatchStatus.PENDING, DispatchStatus.PACKAGING, DispatchStatus.DISPATCHED, DispatchStatus.ACKED);
    private final JdbcTemplate jdbc;
    private final ExecutorDao executors;
    private final ExecutorRegistry registry;
    private final WorkitemDao workitems;
    private final WorkitemEventDao workitemEvents;

    public OfficeActivityService(JdbcTemplate jdbc, ExecutorDao executors, ExecutorRegistry registry,
            WorkitemDao workitems, WorkitemEventDao workitemEvents) {
        this.jdbc = jdbc;
        this.executors = executors;
        this.registry = registry;
        this.workitems = workitems;
        this.workitemEvents = workitemEvents;
    }

    @Transactional(readOnly = true)
    public OfficeActivitySnapshotVO snapshot(long workspaceId) {
        long now = System.currentTimeMillis();
        Timestamp cutoff = new Timestamp(now - HISTORY_MILLIS);
        List<OfficeActivityEventVO> events = new ArrayList<>();
        events.addAll(workitemEvents(workspaceId, cutoff));
        events.addAll(dispatchEvents(workspaceId, cutoff));
        events.addAll(requestEvents(workspaceId, cutoff));
        events.sort(Comparator.comparingLong(OfficeActivityEventVO::occurredAt)
                .thenComparing(OfficeActivityEventVO::id));
        if (events.size() > HISTORY_LIMIT) {
            events = new ArrayList<>(events.subList(events.size() - HISTORY_LIMIT, events.size()));
        }
        List<WorkitemDO> decisions = workitems.listOfficeDecisionWorkitems(workspaceId);
        List<DecisionRequest> requests = pendingDecisionRequests(workspaceId);
        List<OfficeActivitySnapshotVO.DecisionItem> decisionItems = decisionItems(workspaceId, decisions, requests);
        return new OfficeActivitySnapshotVO(now, List.copyOf(events),
                agentStates(workspaceId, requests, decisionItems), decisionItems);
    }

    private List<OfficeActivityEventVO> workitemEvents(long workspaceId, Timestamp cutoff) {
        String sql = "SELECT e.id,e.workitem_id,w.title,e.event_type,e.from_val,e.to_val,"
                + "e.actor_type,e.actor_ref,e.detail_json,e.gmt_create,sn.category target_category "
                + "FROM workitem_event e JOIN workitem w ON w.id=e.workitem_id AND w.tenant_id=e.tenant_id "
                + "LEFT JOIN status_node sn ON sn.tenant_id=e.tenant_id AND sn.template_id=w.template_id "
                + "AND sn.code=e.to_val WHERE e.tenant_id=? AND w.is_deleted=0 AND e.gmt_create>=? "
                + "AND e.event_type IN ('CREATE','ASSIGN','STATUS_CHANGE') ORDER BY e.id DESC LIMIT "
                + HISTORY_LIMIT;
        List<OfficeActivityEventVO> result = new ArrayList<>();
        for (Map<String, Object> row : jdbc.queryForList(sql, workspaceId, cutoff)) {
            long eventId = number(row.get("id")).longValue();
            long workitemId = number(row.get("workitem_id")).longValue();
            String eventType = string(row.get("event_type"));
            String actorType = string(row.get("actor_type"));
            Long actorRef = longOrNull(row.get("actor_ref"));
            long occurredAt = epoch(row.get("gmt_create"));
            String title = string(row.get("title"));
            if ("CREATE".equals(eventType)) {
                result.add(event("workitem-event:" + eventId, "WORKITEM_CREATED", workitemId, title,
                        null, null, null, actorType, actorRef, null, occurredAt));
                continue;
            }
            if ("ASSIGN".equals(eventType)) {
                JSONObject detail = parseObject(row.get("detail_json"));
                String fromType = detail == null ? null : detail.getString("fromType");
                String toType = detail == null ? null : detail.getString("toType");
                Long sourceAgentId = "AGENT".equals(fromType) ? parseLong(row.get("from_val")) : null;
                Long targetAgentId = "AGENT".equals(toType) ? parseLong(row.get("to_val")) : null;
                if (targetAgentId != null) {
                    boolean handoff = sourceAgentId != null && !Objects.equals(sourceAgentId, targetAgentId);
                    result.add(event("workitem-event:" + eventId,
                            handoff ? "AGENT_HANDOFF" : "AGENT_ASSIGNED", workitemId, title,
                            null, sourceAgentId, targetAgentId, actorType, actorRef, null, occurredAt));
                }
                continue;
            }
            if ("STATUS_CHANGE".equals(eventType)
                    && "DONE".equalsIgnoreCase(string(row.get("target_category")))) {
                result.add(event("workitem-event:" + eventId, "WORKITEM_DELIVERED", workitemId, title,
                        null, "AGENT".equals(actorType) ? actorRef : null, null,
                        actorType, actorRef, string(row.get("to_val")), occurredAt));
            }
        }
        return result;
    }

    private List<OfficeActivityEventVO> dispatchEvents(long workspaceId, Timestamp cutoff) {
        String sql = "SELECT d.id,d.workitem_id,w.title,d.agent_id,d.status,d.gmt_modified,"
                + "(SELECT MIN(COALESCE(re.event_time,re.gmt_create)) FROM dispatch_runtime_event re "
                + "WHERE re.tenant_id=d.tenant_id AND re.dispatch_id=d.id) started_at "
                + "FROM dispatch d JOIN workitem w ON w.id=d.workitem_id AND w.tenant_id=d.tenant_id "
                + "WHERE d.tenant_id=? AND d.is_deleted=0 AND (d.source_type='WORKITEM' OR d.source_type IS NULL) "
                + "AND d.gmt_modified>=? ORDER BY d.gmt_modified DESC LIMIT " + HISTORY_LIMIT;
        List<OfficeActivityEventVO> result = new ArrayList<>();
        for (Map<String, Object> row : jdbc.queryForList(sql, workspaceId, cutoff)) {
            long dispatchId = number(row.get("id")).longValue();
            long workitemId = number(row.get("workitem_id")).longValue();
            Long agentId = longOrNull(row.get("agent_id"));
            String status = string(row.get("status"));
            Object started = row.get("started_at");
            if (started != null || dispatchStarted(status)) {
                result.add(event("dispatch:" + dispatchId + ":started", "DISPATCH_STARTED",
                        workitemId, string(row.get("title")), dispatchId, null, agentId,
                        "AGENT", agentId, status, epoch(started != null ? started : row.get("gmt_modified"))));
            }
            if (DispatchStatus.SUCCEEDED.equals(status)) {
                result.add(event("dispatch:" + dispatchId + ":succeeded", "STEP_COMPLETED",
                        workitemId, string(row.get("title")), dispatchId, agentId, null,
                        "AGENT", agentId, status, epoch(row.get("gmt_modified"))));
            }
        }
        return result;
    }

    private List<OfficeActivityEventVO> requestEvents(long workspaceId, Timestamp cutoff) {
        String sql = "SELECT r.id,r.dispatch_id,r.status,r.gmt_create,r.gmt_modified,"
                + "d.workitem_id,d.agent_id,w.title FROM dispatch_request r "
                + "JOIN dispatch d ON d.id=r.dispatch_id AND d.tenant_id=r.tenant_id "
                + "JOIN workitem w ON w.id=d.workitem_id AND w.tenant_id=d.tenant_id "
                + "WHERE r.tenant_id=? AND r.kind IN ('INPUT','APPROVAL') AND d.is_deleted=0 "
                + "AND (r.gmt_create>=? OR r.gmt_modified>=?) ORDER BY r.id DESC LIMIT " + HISTORY_LIMIT;
        List<OfficeActivityEventVO> result = new ArrayList<>();
        for (Map<String, Object> row : jdbc.queryForList(sql, workspaceId, cutoff, cutoff)) {
            long requestId = number(row.get("id")).longValue();
            long dispatchId = number(row.get("dispatch_id")).longValue();
            long workitemId = number(row.get("workitem_id")).longValue();
            Long agentId = longOrNull(row.get("agent_id"));
            String status = string(row.get("status"));
            result.add(event("request:" + requestId + ":requested", "HITL_REQUESTED",
                    workitemId, string(row.get("title")), dispatchId, agentId, null,
                    "AGENT", agentId, "PENDING", epoch(row.get("gmt_create"))));
            if (!"PENDING".equals(status)) {
                result.add(event("request:" + requestId + ":" + status.toLowerCase(Locale.ROOT),
                        "HITL_RESOLVED", workitemId, string(row.get("title")), dispatchId,
                        agentId, null, "HUMAN", null, status, epoch(row.get("gmt_modified"))));
            }
        }
        return result;
    }

    private List<DecisionRequest> pendingDecisionRequests(long workspaceId) {
        String sql = "SELECT d.id AS dispatch_id,d.agent_id,d.workitem_id FROM dispatch_request r "
                + "JOIN dispatch d ON d.id=r.dispatch_id AND d.tenant_id=r.tenant_id "
                + "WHERE r.tenant_id=? AND r.kind IN ('INPUT','APPROVAL') AND r.status='PENDING' "
                + "AND (r.expires_at IS NULL OR r.expires_at>NOW()) AND d.is_deleted=0 "
                + "AND d.source_type='WORKITEM' AND d.status IN ('ACKED','RUNNING') ORDER BY r.id DESC";
        return jdbc.queryForList(sql, workspaceId).stream()
                .map(row -> new DecisionRequest(longOrNull(row.get("dispatch_id")),
                        longOrNull(row.get("workitem_id")), longOrNull(row.get("agent_id"))))
                .toList();
    }

    private List<OfficeActivitySnapshotVO.DecisionItem> decisionItems(long workspaceId, List<WorkitemDO> decisions,
            List<DecisionRequest> requests) {
        Map<Long, Long> assignees = new LinkedHashMap<>();
        for (WorkitemDO item : decisions) {
            if ("HUMAN".equals(item.getAssigneeType())) assignees.put(item.getId(), item.getAssigneeRef());
        }
        Map<Long, Long> handoffs = new LinkedHashMap<>();
        if (!assignees.isEmpty()) {
            for (var event : workitemEvents.listAssignEventsByWorkitemIds(workspaceId, List.copyOf(assignees.keySet()))) {
                JSONObject detail = parseObject(event.getDetailJson());
                Long assignee = assignees.get(event.getWorkitemId());
                if (detail == null || !"HUMAN".equals(detail.getString("toType")) || assignee == null
                        || !assignee.equals(parseLong(event.getToVal()))) continue;
                Long agentId = "AGENT".equals(event.getActorType()) ? event.getActorRef() : null;
                if (agentId == null && "AGENT".equals(detail.getString("fromType"))) {
                    agentId = parseLong(event.getFromVal());
                }
                handoffs.put(event.getWorkitemId(), agentId);
            }
        }
        Map<Long, Long> requestAgents = new LinkedHashMap<>();
        for (DecisionRequest request : requests) {
            if (request.agentId() != null) requestAgents.putIfAbsent(request.workitemId(), request.agentId());
        }
        return decisions.stream().map(item -> new OfficeActivitySnapshotVO.DecisionItem(item.getId(), item.getTitle(),
                handoffs.get(item.getId()) != null ? handoffs.get(item.getId()) : requestAgents.get(item.getId()))).toList();
    }

    private List<OfficeAgentStateVO> agentStates(long workspaceId, List<DecisionRequest> requests,
            List<OfficeActivitySnapshotVO.DecisionItem> decisionItems) {
        Map<Long, AgentFacts> facts = new LinkedHashMap<>();
        Map<Long, ExecutorActivity> runningByExecutor = new LinkedHashMap<>();
        for (ExecutorDO executor : executors.listAll(workspaceId, null)) {
            if (executor.getAgentId() == null || executor.getId() == null) continue;
            AgentFacts agent = facts.computeIfAbsent(executor.getAgentId(), ignored -> new AgentFacts());
            Optional<ExecutorDispatchSnapshot> snapshot = registry.currentDispatchSnapshot(executor.getId());
            boolean online = registry.isOnline(executor.getId()) && snapshot.isPresent();
            agent.online |= online;
            if (!online) continue;
            ExecutorDispatchSnapshot inventory = snapshot.orElseThrow();
            boolean ready = inventory.authoritativeInventory() && inventory.inventoryReady()
                    && inventory.inventoryError() == null;
            agent.inventoryKnown |= ready;
            agent.inventoryUnknown |= !ready;
            Set<Long> computingTurns = inventory.computingConversationTurnIds();
            if (inventory.inventoryError() == null) {
                runningByExecutor.put(executor.getId(), new ExecutorActivity(executor.getAgentId(),
                        inventory.runningDispatchIds(), ready && computingTurns != null ? computingTurns : Set.of()));
            }
            agent.unmatchedRunning.addAll(inventory.runningDispatchIds());
            agent.unmatchedOwned.addAll(inventory.ownedDispatchIds());
            if (inventory.inventoryError() == null && computingTurns != null) {
                agent.conversationRunning |= !computingTurns.isEmpty();
            } else {
                agent.conversationUnconfirmed |= !inventory.runningConversationTurnIds().isEmpty();
            }
        }
        confirmWorkitemConversations(workspaceId, runningByExecutor, facts);

        Set<Long> waitingDispatches = new LinkedHashSet<>();
        for (DecisionRequest request : requests) waitingDispatches.add(request.dispatchId());
        for (var item : decisionItems) {
            if (item.agentId() != null) facts.computeIfAbsent(item.agentId(), ignored -> new AgentFacts()).waiting = true;
        }

        String activeSql = "SELECT d.id,d.agent_id,d.executor_id,d.status,d.source_type,"
                + "w.id AS visible_workitem_id,w.assignee_type,w.assignee_ref FROM dispatch d "
                + "LEFT JOIN workitem w ON w.id=d.workitem_id AND w.tenant_id=d.tenant_id AND w.is_deleted=0 "
                + "LEFT JOIN status_node sn ON sn.id=w.status_node_id AND sn.tenant_id=w.tenant_id "
                + "WHERE d.tenant_id=? AND d.is_deleted=0 "
                + "AND (w.id IS NULL OR UPPER(COALESCE(sn.category,'')) NOT IN ('DONE','CANCELED') "
                + "OR d.source_type='SCHEDULED_TASK_RUN') "
                + "AND d.status IN ('PENDING','PACKAGING','DISPATCHED','ACKED','RUNNING','PAUSING',"
                + "'WAITING_FOR_PAUSE','PAUSED','PAUSE_FAILED')";
        for (Map<String, Object> row : jdbc.queryForList(activeSql, workspaceId)) {
            Long agentId = longOrNull(row.get("agent_id"));
            if (agentId == null) continue;
            AgentFacts agent = facts.computeIfAbsent(agentId, ignored -> new AgentFacts());
            String status = string(row.get("status"));
            Long dispatchId = longOrNull(row.get("id"));
            Long executorId = longOrNull(row.get("executor_id"));
            String source = string(row.get("source_type"));
            Long workitemId = longOrNull(row.get("visible_workitem_id"));
            ExecutorActivity execution = runningByExecutor.get(executorId);
            boolean running = execution != null && execution.agentId() == agentId && execution.runningIds().contains(dispatchId);
            if ("SCHEDULED_TASK_RUN".equals(source) && running && RUNNABLE.contains(status)) {
                agent.scheduledTaskRunning = true;
                agent.confirm(dispatchId);
            }
            if (workitemId == null || (source != null && !"WORKITEM".equals(source))) continue;
            if (DispatchStatus.PAUSED.equals(status)) agent.paused = true;
            if (waitingDispatches.contains(dispatchId)) {
                if (running) agent.confirm(dispatchId);
                continue;
            }
            if ("HUMAN".equals(row.get("assignee_type")) && row.get("assignee_ref") != null) continue;
            if (running && RUNNABLE.contains(status)) {
                agent.runningWorkitems.add(workitemId);
                agent.confirm(dispatchId);
            } else if (PREPARING.contains(status)) {
                agent.preparing = true;
            } else if (RUNNABLE.contains(status)) {
                agent.executionUnconfirmed = true;
            }
        }

        return facts.entrySet().stream().map(entry -> {
            AgentFacts agent = entry.getValue();
            boolean busyUnconfirmed = !agent.unmatchedRunning.isEmpty() || !agent.unmatchedOwned.isEmpty()
                    || agent.conversationUnconfirmed;
            return new OfficeAgentStateVO(entry.getKey(), agent.state(busyUnconfirmed), agent.online,
                    agent.runningWorkitems.size(), List.copyOf(agent.runningWorkitems), agent.conversationRunning,
                    agent.scheduledTaskRunning, busyUnconfirmed, agent.workitemConversationRunning);
        }).sorted(Comparator.comparingLong(OfficeAgentStateVO::agentId)).toList();
    }

    private void confirmWorkitemConversations(long workspaceId, Map<Long, ExecutorActivity> runningByExecutor,
            Map<Long, AgentFacts> facts) {
        List<Long> computingTurnIds = runningByExecutor.values().stream()
                .flatMap(executor -> executor.computingTurnIds().stream()).distinct().toList();
        for (int offset = 0; offset < computingTurnIds.size(); offset += CONVERSATION_LOOKUP_BATCH_SIZE) {
            List<Long> batch = computingTurnIds.subList(offset,
                    Math.min(offset + CONVERSATION_LOOKUP_BATCH_SIZE, computingTurnIds.size()));
            String placeholders = String.join(",", Collections.nCopies(batch.size(), "?"));
            String sql = """
                    SELECT t.id, c.agent_id, c.executor_id
                    FROM agent_conversation_turn t
                    JOIN agent_conversation c ON c.id=t.conversation_id AND c.tenant_id=t.tenant_id
                    JOIN workitem w ON w.id=c.biz_ref_id AND w.tenant_id=c.tenant_id AND w.is_deleted=0
                    WHERE t.tenant_id=? AND t.direction='IN' AND t.status='PROCESSING'
                      AND c.biz_ref_type='WORKITEM' AND c.deleted_at IS NULL
                      AND c.channel IN ('WORKITEM_PRD','WORKITEM_CLARIFICATION')
                      AND t.id IN (%s)
                      AND NOT EXISTS (
                        SELECT 1 FROM agent_conversation_elicitation e
                        WHERE e.tenant_id=t.tenant_id AND e.turn_id=t.id AND e.status='PENDING'
                      )
                    """.formatted(placeholders);
            List<Object> args = new ArrayList<>(batch.size() + 1);
            args.add(workspaceId);
            args.addAll(batch);
            for (Map<String, Object> row : jdbc.queryForList(sql, args.toArray())) {
                Long agentId = longOrNull(row.get("agent_id"));
                ExecutorActivity executor = runningByExecutor.get(longOrNull(row.get("executor_id")));
                if (agentId != null && executor != null && executor.agentId() == agentId
                        && executor.computingTurnIds().contains(longOrNull(row.get("id")))) {
                    facts.get(agentId).workitemConversationRunning = true;
                }
            }
        }
    }

    private record DecisionRequest(Long dispatchId, Long workitemId, Long agentId) {}
    private record ExecutorActivity(long agentId, Set<Long> runningIds, Set<Long> computingTurnIds) {}

    private static boolean dispatchStarted(String status) {
        return status != null && !DispatchStatus.PENDING.equals(status)
                && !DispatchStatus.PACKAGING.equals(status) && !DispatchStatus.DISPATCHED.equals(status)
                && !DispatchStatus.ACKED.equals(status);
    }

    private static OfficeActivityEventVO event(String id, String type, long workitemId, String title,
            Long dispatchId, Long sourceAgentId, Long targetAgentId, String actorType, Long actorRef,
            String status, long occurredAt) {
        return new OfficeActivityEventVO(id, type, workitemId, title, dispatchId, sourceAgentId,
                targetAgentId, actorType, actorRef, status, occurredAt);
    }

    private static JSONObject parseObject(Object value) {
        if (value == null) return null;
        try { return JSON.parseObject(String.valueOf(value)); }
        catch (RuntimeException ignored) { return null; }
    }

    private static Long parseLong(Object value) {
        if (value == null) return null;
        try { return Long.parseLong(String.valueOf(value)); }
        catch (RuntimeException ignored) { return null; }
    }

    private static Number number(Object value) {
        if (value instanceof Number number) return number;
        return Long.parseLong(String.valueOf(value));
    }

    private static Long longOrNull(Object value) {
        return value == null ? null : number(value).longValue();
    }

    private static String string(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    private static long epoch(Object value) {
        if (value instanceof Date date) return date.getTime();
        if (value instanceof Number number) return number.longValue();
        return 0L;
    }

    private static final class AgentFacts {
        private boolean online;
        private boolean inventoryKnown;
        private boolean inventoryUnknown;
        private boolean waiting;
        private boolean preparing;
        private boolean paused;
        private boolean executionUnconfirmed;
        private boolean conversationRunning;
        private boolean workitemConversationRunning;
        private boolean conversationUnconfirmed;
        private boolean scheduledTaskRunning;
        private final Set<Long> runningWorkitems = new LinkedHashSet<>();
        private final Set<Long> unmatchedRunning = new LinkedHashSet<>();
        private final Set<Long> unmatchedOwned = new LinkedHashSet<>();

        private void confirm(Long dispatchId) {
            unmatchedRunning.remove(dispatchId);
            unmatchedOwned.remove(dispatchId);
        }

        private String state(boolean busyUnconfirmed) {
            if (!runningWorkitems.isEmpty()) return "WORKING";
            if (waiting) return "WAITING";
            if (preparing) return "PREPARING";
            if (paused) return "PAUSED";
            if (busyUnconfirmed || executionUnconfirmed) return "UNKNOWN";
            if (online && inventoryKnown && !inventoryUnknown) return "IDLE";
            return "UNKNOWN";
        }
    }
}
