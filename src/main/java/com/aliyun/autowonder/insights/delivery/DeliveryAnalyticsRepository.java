package com.aliyun.autowonder.insights.delivery;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;
import javax.sql.DataSource;
import java.math.BigDecimal;
import java.sql.*;
import java.time.*;
import java.util.*;
import static com.aliyun.autowonder.insights.delivery.DeliveryAnalyticsData.*;

/** Bounded metadata reads: at most 200k rows/90s per build; never truncate a successful report. */
@Repository
public class DeliveryAnalyticsRepository {
    static final int MAX_ROWS=200_000, BATCH=100;
    private final DataSource source;
    public DeliveryAnalyticsRepository(DataSource source){this.source=source;}
    private static final String FORMAL="""
        d.source_type='WORKITEM'
        AND COALESCE(d.resume_mode,'') NOT IN ('COMMENT_INTERACTION','SIDE_INTERACTION','CANONICAL_INTERACTION')
        AND NOT EXISTS (SELECT 1 FROM agent ag WHERE ag.id=d.agent_id AND ag.tenant_id=d.tenant_id AND ag.kind='PLATFORM')
        """;
    // Missing mappings record the normalized source name, deferred applications the local node name.
    // Community has no source mapping table. A missing mapping has no reliable category.
    // Never project today's mutable link status back onto a historical completion.
    private static final String EVENT_SELECT="""
        SELECT /*+ MAX_EXECUTION_TIME(10000) */ e.id,e.workitem_id,e.event_type,e.actor_type,e.gmt_create,
          JSON_UNQUOTE(JSON_EXTRACT(e.detail_json,'$.source')) source,
          CASE WHEN e.event_type='ASSIGN' THEN JSON_UNQUOTE(JSON_EXTRACT(e.detail_json,'$.fromType'))
            WHEN e.event_type IN ('COMMENT','AONE_IMPORT','EXTERNAL_IMPORT') THEN NULL
            ELSE (SELECT n.category FROM status_node n WHERE n.tenant_id=e.tenant_id AND n.template_id=w.template_id
                 AND (n.code=e.from_val OR n.name=e.from_val) ORDER BY (n.code=e.from_val) DESC LIMIT 1) END from_category,
          CASE WHEN e.event_type='ASSIGN' THEN JSON_UNQUOTE(JSON_EXTRACT(e.detail_json,'$.toType'))
            WHEN e.event_type IN ('COMMENT','AONE_IMPORT','EXTERNAL_IMPORT') THEN NULL
            WHEN e.event_type='EXTERNAL_STATUS_MAPPING_MISSING' THEN NULL
            ELSE (SELECT n.category FROM status_node n WHERE n.tenant_id=e.tenant_id AND n.template_id=w.template_id
                 AND (n.code=e.to_val OR n.name=e.to_val) ORDER BY (n.code=e.to_val) DESC LIMIT 1) END to_category
        FROM workitem_event e JOIN workitem w ON w.id=e.workitem_id AND w.tenant_id=e.tenant_id
        WHERE e.tenant_id=?
        """;
    // Aone imports have no local COMMENT event. Keep the original comment timestamp and
    // count a local comment only once, even if several sync links point to it.
    // Use the staff and contractor forms recognized by AoneWorkitemProvider.
    // WORKER_ / V00_ accounts and unresolved-comment placeholders are not people.
    private static final String AONE_COMMENTS = """
        SELECT /*+ MAX_EXECUTION_TIME(10000) */ DISTINCT c.id,c.workitem_id,c.gmt_create
        FROM workitem_comment c FORCE INDEX (idx_comment_source)
        STRAIGHT_JOIN external_comment_link cl FORCE INDEX (idx_local_comment)
          ON cl.tenant_id=c.tenant_id AND cl.workitem_comment_id=c.id
        STRAIGHT_JOIN external_principal p ON p.id=c.author_ref
        STRAIGHT_JOIN external_project_binding b ON b.tenant_id=c.tenant_id AND b.id=cl.binding_id
        WHERE c.tenant_id=? AND c.workitem_id IN (%s) AND c.gmt_create<?
          AND c.source_type='WORKITEM' AND c.author_type='EXTERNAL' AND c.author_ref>0
          AND cl.provider='AONE' AND p.provider='AONE' AND b.provider='AONE'
          AND cl.direction='INBOUND' AND cl.source_status='ACTIVE'
          AND UPPER(TRIM(p.subject_id)) REGEXP '^([0-9]+|WB[0-9A-Z]+)$' AND TRIM(p.subject_id)<>'0'
          AND (b.writeback_staff_id IS NULL OR
               CAST(UPPER(TRIM(b.writeback_staff_id)) AS BINARY)<>CAST(UPPER(TRIM(p.subject_id)) AS BINARY))
        """;
    private static final String DISPATCH_SELECT="SELECT /*+ MAX_EXECUTION_TIME(10000) */ d.id,d.workitem_id,d.gmt_create,d.status FROM dispatch d WHERE d.tenant_id=? AND "+FORMAL;
    static RowMapper<Event> eventMapper(ZoneId zone){return (r,i)->new Event(r.getLong("id"),r.getLong("workitem_id"),r.getString("event_type"),
        r.getString("actor_type"),r.getString("from_category"),r.getString("to_category"),r.getString("source"),date(r,"gmt_create",zone));}
    static RowMapper<Edge> edgeMapper(ZoneId zone){return (r,i)->new Edge(r.getLong("id"),r.getLong("dispatch_id"),r.getLong("workitem_id"),
        r.getString("event_type"),date(r,"at_time",zone),r.getString("session_id"));}
    static RowMapper<Event> aoneCommentMapper(ZoneId zone){return (r,i)->new Event(r.getLong("id"),r.getLong("workitem_id"),
        "AONE_COMMENT","HUMAN",null,null,null,date(r,"gmt_create",zone));}
    static RowMapper<Dispatch> dispatchMapper(ZoneId zone){return (r,i)->new Dispatch(r.getLong("id"),r.getLong("workitem_id"),
        date(r,"gmt_create",zone),r.getString("status"));}

    // Elapsed days from local midnight match calendar days only without an offset change,
    // and a skipped local midnight shifts every day bucket forward.
    static boolean canGroupTurnsByDay(LocalDateTime start,LocalDateTime now,ZoneId zone) {
        if(!start.toLocalTime().equals(LocalTime.MIDNIGHT))return false;
        var startZoned=start.atZone(zone);
        if(!startZoned.toLocalDateTime().equals(start))return false;
        var next=zone.getRules().nextTransition(startZoned.toInstant());
        return next==null||!next.getInstant().isBefore(now.atZone(zone).toInstant());
    }

    public DeliveryAnalyticsData load(long tenant,LocalDateTime now) {
        return load(tenant,now,ZoneId.of("Asia/Shanghai"));
    }
    public DeliveryAnalyticsData load(long tenant,LocalDateTime now,ZoneId zone) {
        var read=new Read(source,zone);var start=now.minusDays(89).toLocalDate().atStartOfDay();
        var eventRowMapper=eventMapper(zone);var edgeRowMapper=edgeMapper(zone);
        var dispatchRowMapper=dispatchMapper(zone);var commentRowMapper=aoneCommentMapper(zone);
        var recent=read.query(EVENT_SELECT+"""
            AND e.event_type='STATUS_CHANGE' AND e.gmt_create>=? AND e.gmt_create<?
            AND COALESCE(JSON_UNQUOTE(JSON_EXTRACT(e.detail_json,'$.source')),'')<>'MIGRATION'
            """,eventRowMapper,tenant,start,now);
        var ids=recent.stream().filter(e->"DONE".equals(e.to())&&!"DONE".equals(e.from())).map(Event::workitemId).distinct().toList();
        // Keep recent status rows already read for the cohort. Re-reading the same status and
        // dispatch histories spends the shared row budget twice before we reach runtime data.
        var completed=Set.copyOf(ids);
        List<Event> history=new ArrayList<>(recent.stream().filter(e->e.to()==null||completed.contains(e.workitemId())).toList());
        Map<Long,Dispatch> dispatches=new HashMap<>();
        for(var batch:batches(ids)) {
            var args=args(tenant,batch,now);
            var historical=Arrays.copyOf(args,args.length+1);
            historical[args.length]=start;
            history.addAll(read.query(EVENT_SELECT+" AND e.workitem_id IN ("+marks(batch.size())+") AND e.gmt_create<?"
                +" AND (e.event_type IN ('ASSIGN','AONE_IMPORT','EXTERNAL_IMPORT') OR (e.event_type='STATUS_CHANGE' AND e.gmt_create<?)"
                +" OR (e.event_type='COMMENT' AND e.actor_type='HUMAN')"
                +" OR (e.event_type IN ('EXTERNAL_STATUS_MAPPING_MISSING','EXTERNAL_STATUS_APPLY_DEFERRED')"
                +" AND EXISTS (SELECT 1 FROM workitem_event origin WHERE origin.tenant_id=e.tenant_id"
                +" AND origin.workitem_id=e.workitem_id AND origin.event_type='AONE_IMPORT')))",eventRowMapper,historical));
            history.addAll(read.query(AONE_COMMENTS.formatted(marks(batch.size())),commentRowMapper,args));
            // All formal dispatches modified since start are fetched below for runtime.
            for(var d:read.query(DISPATCH_SELECT+" AND d.workitem_id IN ("+marks(batch.size())+") AND d.gmt_create<?"
                    +" AND d.gmt_modified<?",dispatchRowMapper,historical))dispatches.put(d.id(),d);
        }
        var entries=read.query("""
            SELECT /*+ MAX_EXECUTION_TIME(10000) */ e.workitem_id,MIN(e.gmt_create) entered
            FROM workitem_event e WHERE e.tenant_id=? AND e.event_type IN ('CREATE','AONE_IMPORT','EXTERNAL_IMPORT')
            AND e.gmt_create>=? AND e.gmt_create<?
            AND NOT EXISTS (SELECT 1 FROM workitem_event p WHERE p.tenant_id=e.tenant_id AND p.workitem_id=e.workitem_id
                AND p.event_type IN ('CREATE','AONE_IMPORT','EXTERNAL_IMPORT') AND p.gmt_create<e.gmt_create)
            GROUP BY e.workitem_id
            """,(r,i)->new Entry(r.getLong("workitem_id"),date(r,"entered",zone)),tenant,start,now);
        // Modified window includes executions begun before the display window.
        var active=read.query(DISPATCH_SELECT+" AND d.gmt_modified>=? AND d.gmt_create<?",dispatchRowMapper,tenant,start,now);
        active.forEach(d->dispatches.put(d.id(),d));
        List<Edge> edges=new ArrayList<>();List<Wait> waits=new ArrayList<>();
        boolean groupByDay=canGroupTurnsByDay(start,now,zone);
        // All histories for each selected dispatch ensure an opening edge before the window is retained.
        for(var batch:batches(active.stream().map(Dispatch::id).toList())){
            var args=args(tenant,batch,now);
            edges.addAll(read.query("""
                SELECT /*+ MAX_EXECUTION_TIME(10000) */ id,dispatch_id,workitem_id,event_type,COALESCE(event_time,gmt_create) at_time,JSON_UNQUOTE(JSON_EXTRACT(detail_json,'$.sessionId')) session_id
                FROM dispatch_runtime_event FORCE INDEX (idx_dispatch_event_type) WHERE tenant_id=?
                AND dispatch_id IN ("""+marks(batch.size())+"""
                ) AND gmt_create<? AND event_type IN ('agent.started','session.started','session.resumed','session.forked',
                'session.completed','session.failed','session.interrupted','session.cancelled',
                'dispatch.completed','dispatch.failed','dispatch.cancelled')
                """,edgeRowMapper,args));
            // Turns only prove activity. Keep one day/night sample per local date when possible,
            // otherwise keep hourly samples so an offset change cannot shift the night boundary.
            var activityArgs=new ArrayList<>(Arrays.asList(args));
            activityArgs.add(start);activityArgs.add(now);activityArgs.add(start);
            if(groupByDay)activityArgs.add(start);
            edges.addAll(read.query("""
                SELECT /*+ MAX_EXECUTION_TIME(10000) */ MIN(id) id,dispatch_id,workitem_id,'turn.started' event_type,
                  MIN(COALESCE(event_time,gmt_create)) at_time,NULL session_id
                FROM dispatch_runtime_event FORCE INDEX (idx_dispatch_event_type) WHERE tenant_id=?
                AND dispatch_id IN ("""+marks(batch.size())+"""
                ) AND gmt_create<? AND event_type='turn.started'
                AND COALESCE(event_time,gmt_create)>=? AND COALESCE(event_time,gmt_create)<?
                GROUP BY dispatch_id,workitem_id,
                """+(groupByDay ? """
                    TIMESTAMPDIFF(DAY,?,COALESCE(event_time,gmt_create)),
                    (MOD(TIMESTAMPDIFF(HOUR,?,COALESCE(event_time,gmt_create)),24) BETWEEN 9 AND 17)
                    """ : "TIMESTAMPDIFF(HOUR,?,COALESCE(event_time,gmt_create))"),edgeRowMapper,activityArgs.toArray()));
            waits.addAll(read.query("SELECT /*+ MAX_EXECUTION_TIME(10000) */ dispatch_id,gmt_create,gmt_modified,status,expires_at FROM dispatch_request WHERE tenant_id=?"+
                " AND dispatch_id IN ("+marks(batch.size())+") AND gmt_create<? AND kind IN ('INPUT','APPROVAL')",
                waitMapper(now,zone),args));
        }
        var skills=read.query("SELECT /*+ MAX_EXECUTION_TIME(10000) */ type,is_deleted,version,gmt_create,gmt_modified FROM skill WHERE tenant_id=? AND gmt_create<?",
            (r,i)->new Skill(r.getString("type"),r.getBoolean("is_deleted"),r.getInt("version"),date(r,"gmt_create",zone),date(r,"gmt_modified",zone)),tenant,now);
        return new DeliveryAnalyticsData(history,List.copyOf(dispatches.values()),edges,waits,entries,skills);
    }
    private static final String CREDIT_UNION="""
        SELECT credits,workitem_id,usage_at FROM dispatch_ai_usage
        WHERE tenant_id=? AND usage_at>=? AND usage_at<?
        UNION ALL
        SELECT credits,workitem_id,usage_at FROM agent_conversation_usage
        WHERE tenant_id=? AND usage_at>=? AND usage_at<?
        """;
    record CreditRow(Instant usageAt,BigDecimal credits,Long workitemId) {}
    private static final class WeekTotals {
        BigDecimal credits=BigDecimal.ZERO;
        final Set<Long> workitems=new HashSet<>();
    }
    /** Weekly credits use the same tables and filters as InsightsDao.countTotalCredits, bounded by the window. */
    public DeliveryAnalyticsCredits loadCredits(long tenant,LocalDateTime start,LocalDateTime end) {
        return loadCredits(tenant,start,end,ZoneId.of("Asia/Shanghai"));
    }
    public DeliveryAnalyticsCredits loadCredits(long tenant,LocalDateTime start,LocalDateTime end,ZoneId zone) {
        var read=new Read(source,zone);
        Object[] args={tenant,start,end,tenant,start,end};
        var rows=read.query("SELECT /*+ MAX_EXECUTION_TIME(10000) */ usage_at,credits,workitem_id FROM ("
            +CREDIT_UNION+") merged ORDER BY usage_at",
            (r,i)->new CreditRow(r.getTimestamp("usage_at").toInstant(),r.getBigDecimal("credits"),
                nullableLong(r,"workitem_id")),args);
        return aggregateCredits(rows,zone);
    }
    /**
     * Credits are bucketed by the tenant-local ISO week so non-Shanghai tenants (including DST changes)
     * match the calculator week anchors; weekly and window totals are derived from the same rows.
     */
    static DeliveryAnalyticsCredits aggregateCredits(List<CreditRow> rows,ZoneId zone) {
        Map<LocalDate,WeekTotals> byWeek=new TreeMap<>();
        BigDecimal windowCredits=BigDecimal.ZERO;
        Set<Long> windowWorkitems=new HashSet<>();
        for(var row:rows) {
            BigDecimal credits=row.credits()==null?BigDecimal.ZERO:row.credits();
            LocalDate weekStart=row.usageAt().atZone(zone).toLocalDate().with(DayOfWeek.MONDAY);
            WeekTotals totals=byWeek.computeIfAbsent(weekStart,key->new WeekTotals());
            totals.credits=totals.credits.add(credits);
            windowCredits=windowCredits.add(credits);
            if(row.workitemId()!=null) {
                totals.workitems.add(row.workitemId());
                windowWorkitems.add(row.workitemId());
            }
        }
        List<DeliveryAnalyticsCredits.CreditWeek> weeks=new ArrayList<>();
        for(var entry:byWeek.entrySet()) {
            weeks.add(new DeliveryAnalyticsCredits.CreditWeek(entry.getKey(),entry.getValue().credits,
                entry.getValue().workitems.size()));
        }
        return new DeliveryAnalyticsCredits(List.copyOf(weeks),windowCredits,windowWorkitems.size());
    }
    static Long nullableLong(ResultSet r,String col)throws SQLException {
        long value=r.getLong(col);
        return r.wasNull()?null:value;
    }
    static RowMapper<Wait> waitMapper(LocalDateTime now) {
        return waitMapper(now,ZoneId.of("Asia/Shanghai"));
    }
    static RowMapper<Wait> waitMapper(LocalDateTime now,ZoneId zone) {
        return (r,i)->{
            var modified=date(r,"gmt_modified",zone);var expires=date(r,"expires_at",zone);var status=r.getString("status");
            var end="PENDING".equals(status)?now:modified;
            if("EXPIRED".equals(status)&&expires!=null&&expires.isBefore(end))end=expires;
            return new Wait(r.getLong("dispatch_id"),date(r,"gmt_create",zone),end);
        };
    }
    static LocalDateTime date(ResultSet r,String col)throws SQLException {return date(r,col,ZoneId.of("Asia/Shanghai"));}
    static LocalDateTime date(ResultSet r,String col,ZoneId zone)throws SQLException {var t=r.getTimestamp(col);return t==null?null:t.toInstant().atZone(zone).toLocalDateTime();}
    static String marks(int n){return String.join(",",Collections.nCopies(n,"?"));}
    static Object[] args(long tenant,List<Long> ids,LocalDateTime now){var p=new ArrayList<Object>();p.add(tenant);p.addAll(ids);p.add(now);return p.toArray();}
    static List<List<Long>> batches(List<Long> ids){List<List<Long>> b=new ArrayList<>();for(int i=0;i<ids.size();i+=BATCH)b.add(ids.subList(i,Math.min(ids.size(),i+BATCH)));return b;}
    static class Read {
        final JdbcTemplate jdbc;final ZoneId zone;final long deadline=System.nanoTime()+Duration.ofSeconds(90).toNanos();int remaining=MAX_ROWS;
        Read(DataSource source,ZoneId zone){this.zone=zone;jdbc=new JdbcTemplate(source);jdbc.setQueryTimeout(10);jdbc.setFetchSize(500);}
        <T> List<T> query(String sql,RowMapper<T> mapper,Object... args){
            if(System.nanoTime()>deadline||Thread.currentThread().isInterrupted())throw new IllegalStateException("BUILD_TIMEOUT");
            jdbc.setMaxRows(remaining+1);
            // Match existing Date-based DAOs regardless of the application JVM timezone.
            Object[] bound=Arrays.stream(args).map(value->value instanceof LocalDateTime time
                ?Timestamp.from(time.atZone(zone).toInstant()):value).toArray();
            var rows=jdbc.query(sql,mapper,bound);
            remaining-=rows.size();
            if(remaining<0)throw new IllegalStateException("ROW_LIMIT");
            return rows;
        }
    }
}
