package com.aliyun.autowonder.insights;

import com.aliyun.autowonder.common.error.BizException;
import com.aliyun.autowonder.common.error.ErrorCode;
import com.fasterxml.jackson.annotation.JsonInclude;
import lombok.Getter;
import lombok.Setter;
import org.springframework.stereotype.Service;
import java.time.*;
import java.util.*;

@Service
public class SquadDeliveryService {
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    private final SquadDeliveryDao dao;
    public SquadDeliveryService(SquadDeliveryDao dao) { this.dao = dao; }

    @Getter @Setter public static class Counts {
        private long created, total, completed, inProgress, notStarted, pendingDecision, requirements;
        void add(Counts c) {
            created += c.created; total += c.total; completed += c.completed; inProgress += c.inProgress;
            notStarted += c.notStarted; pendingDecision += c.pendingDecision; requirements += c.requirements;
        }
    }
    @Getter @Setter public static class Squad extends Counts {
        private Long squadId;
        private String squadName;
        @JsonInclude(JsonInclude.Include.NON_NULL)
        private String squadNameKind;
    }
    /** squadId 为 null 表示未归属任何启用小队的工单计数。 */
    @Getter @Setter public static class SquadCount extends Counts {
        private Long squadId;
    }
    public record Report(String startDate, String endDate, String timezone, List<Squad> squads) {}

    public Report get(long tenantId, String from, String to) {
        LocalDate today = LocalDate.now(ZONE);
        LocalDate start, end;
        try {
            start = from == null ? today.minusDays(29) : LocalDate.parse(from);
            end = to == null ? today : LocalDate.parse(to);
        } catch (RuntimeException e) { throw new BizException(ErrorCode.PARAM_INVALID); }
        if (start.isAfter(end) || end.isAfter(today) || start.isBefore(today.minusDays(180)))
            throw new BizException(ErrorCode.PARAM_INVALID);
        Map<Long, Squad> squads = new LinkedHashMap<>();
        for (Squad squad : dao.squads(tenantId)) squads.put(squad.getSquadId(), squad);
        List<Squad> rows = new ArrayList<>(squads.values());
        Squad unassigned = null;
        for (SquadCount counts : dao.counts(tenantId,
                Date.from(start.atStartOfDay(ZONE).toInstant()),
                Date.from(end.plusDays(1).atStartOfDay(ZONE).toInstant()))) {
            Squad row;
            if (counts.getSquadId() == null) {
                if (unassigned == null) {
                    unassigned = new Squad();
                    unassigned.setSquadId(null);
                    unassigned.setSquadName("未归属小队");
                    rows.add(unassigned);
                }
                row = unassigned;
            } else {
                // 归属 join 已限定启用小队；此处兜底仅覆盖两次查询间小队被停用的极窄竞态。
                row = squads.computeIfAbsent(counts.getSquadId(), id -> {
                    Squad s = new Squad(); s.setSquadId(id); s.setSquadName("历史小队 #" + id);
                    s.setSquadNameKind("HISTORICAL_SQUAD_FALLBACK");
                    rows.add(s);
                    return s;
                });
            }
            row.add(counts);
        }
        return new Report(start.toString(), end.toString(), ZONE.getId(), rows);
    }
}
