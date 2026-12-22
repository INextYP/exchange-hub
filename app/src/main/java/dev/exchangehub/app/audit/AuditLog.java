package dev.exchangehub.app.audit;

import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

/**
 * Append-only audit (spec §9). {@link #record} joins the caller's transaction, so the entry is committed or rolled back
 * together with the change it describes. The time comes from the injected {@link Clock}.
 */
@Service
public class AuditLog {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String COLUMNS = "id, at, actor, action, task_id, from_state, to_state, reason, attempt_id, message_id, details::text as details";

    private final JdbcClient jdbc;
    private final Clock clock;

    AuditLog(JdbcClient jdbc, Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
    }

    @Transactional
    public void record(AuditEntry e) {
        String details = e.details() == null || e.details().isEmpty() ? null : JSON.writeValueAsString(e.details());
        jdbc.sql("""
                        insert into audit_log (at, actor, action, task_id, from_state, to_state, reason, attempt_id, message_id, details)
                        values (:at, :actor, :action, :taskId, :from, :to, :reason, :attemptId, :messageId, cast(:details as jsonb))""")
                .param("at", OffsetDateTime.ofInstant(clock.instant(), ZoneOffset.UTC))
                .param("actor", e.actor())
                .param("action", e.action())
                .param("taskId", e.taskId())
                .param("from", e.fromState())
                .param("to", e.toState())
                .param("reason", e.reason())
                .param("attemptId", e.attemptId())
                .param("messageId", e.messageId())
                .param("details", details)
                .update();
    }

    /** Chronological audit trail of one task (task card, initiator timeline). */
    @Transactional(readOnly = true)
    public List<AuditRecord> forTask(UUID taskId) {
        return jdbc.sql("select " + COLUMNS + " from audit_log where task_id = :t order by id")
                .param("t", taskId)
                .query(AuditLog::map)
                .list();
    }

    @Transactional(readOnly = true)
    public AuditPageResult query(UUID taskId, String actor, Instant from, Instant to, int page, int size) {
        StringBuilder where = new StringBuilder(" where 1 = 1");
        Map<String, Object> p = new HashMap<>();
        if (taskId != null) {
            where.append(" and task_id = :taskId");
            p.put("taskId", taskId);
        }
        if (actor != null && !actor.isBlank()) {
            where.append(" and actor = :actor");
            p.put("actor", actor);
        }
        if (from != null) {
            where.append(" and at >= :from");
            p.put("from", OffsetDateTime.ofInstant(from, ZoneOffset.UTC));
        }
        if (to != null) {
            where.append(" and at <= :to");
            p.put("to", OffsetDateTime.ofInstant(to, ZoneOffset.UTC));
        }
        long total = jdbc.sql("select count(*) from audit_log" + where).params(p).query(Long.class).single();
        List<AuditRecord> items = new ArrayList<>(jdbc.sql("select " + COLUMNS + " from audit_log" + where
                        + " order by id desc limit :limit offset :offset")
                .params(p).param("limit", size).param("offset", (long) page * size)
                .query(AuditLog::map).list());
        return new AuditPageResult(items, page, size, total, (int) ((total + size - 1) / size));
    }

    private static AuditRecord map(java.sql.ResultSet rs, int i) throws java.sql.SQLException {
        return new AuditRecord(rs.getLong("id"), rs.getObject("at", OffsetDateTime.class).toInstant(), rs.getString("actor"),
                rs.getString("action"), rs.getObject("task_id", UUID.class), rs.getString("from_state"), rs.getString("to_state"),
                rs.getString("reason"), rs.getObject("attempt_id", UUID.class), rs.getObject("message_id", UUID.class),
                details(rs.getString("details")));
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> details(String json) {
        return json == null ? null : JSON.readValue(json, Map.class);
    }
}
