package dev.exchangehub.app.tasks.internal;

import dev.exchangehub.app.common.RowLocks;
import dev.exchangehub.app.tasks.ExternalVerdict;
import dev.exchangehub.app.tasks.NewTask;
import dev.exchangehub.app.tasks.OperationType;
import dev.exchangehub.app.tasks.ResultOutcome;
import dev.exchangehub.app.tasks.Task;
import dev.exchangehub.app.tasks.TaskState;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** SQL for the {@code tasks} table. State changes go through {@code TaskStateMachine}, which calls {@link #update}. */
@Repository
public class TaskRepository {

    static final String SELECT = """
            select t.*, u.username as initiator_name from tasks t join users u on u.id = t.initiator_id""";

    private final JdbcClient jdbc;
    private final RowLocks locks;

    TaskRepository(JdbcClient jdbc, RowLocks locks) {
        this.jdbc = jdbc;
        this.locks = locks;
    }

    public static OffsetDateTime ts(Instant i) {
        return i == null ? null : OffsetDateTime.ofInstant(i, ZoneOffset.UTC);
    }

    /** @return true when inserted, false when (initiator, idempotency key) already exists. */
    public boolean insertIfAbsent(NewTask n, Instant now) {
        return jdbc.sql("""
                        insert into tasks (id, initiator_id, idempotency_key, content_hash, operation_type, reference, amount, comment,
                                           state, version, created_at, updated_at, demo_scenario)
                        values (:id, :initiator, :key, :hash, :type, :ref, :amount, :comment, 'PENDING_DISPATCH', 0, :now, :now, :demo)
                        on conflict (initiator_id, idempotency_key) do nothing""")
                .param("id", n.id()).param("initiator", n.initiatorId()).param("key", n.idempotencyKey())
                .param("hash", n.contentHash()).param("type", n.operationType().name()).param("ref", n.reference())
                .param("amount", n.amount()).param("comment", n.comment()).param("now", ts(now)).param("demo", n.demoScenario())
                .update() == 1;
    }

    public Optional<Task> find(UUID id) {
        return jdbc.sql(SELECT + " where t.id = :id").param("id", id).query(TaskRepository::map).optional();
    }

    /** Row lock for the rest of the transaction (through {@link RowLocks}, the only place that locks), then the fresh row. */
    public Optional<Task> lock(UUID id) {
        return locks.lockTask(id) ? find(id) : Optional.empty();
    }

    /**
     * Tasks a reconciliation run compares (spec §8): not final, flagged with a discrepancy, closed by hand without an
     * external verdict, and final ones changed since {@code finalSince}. Deterministic order, at most {@code limit}.
     */
    public java.util.List<Task> reconciliationScope(Instant finalSince, int limit) {
        return jdbc.sql(SELECT + " " + """
                         where t.state in ('PENDING_DISPATCH', 'OUTCOME_UNKNOWN', 'ACCEPTED')
                            or t.discrepancy
                            or (t.state = 'CLOSED_MANUALLY' and t.external_verdict = 'UNKNOWN')
                            or (t.state in ('COMPLETED', 'REJECTED') and t.updated_at >= :since)
                         order by t.created_at, t.id limit :limit""")
                .param("since", ts(finalSince)).param("limit", limit).query(TaskRepository::map).list();
    }

    public Optional<Task> findByKey(UUID initiatorId, UUID idempotencyKey) {
        return jdbc.sql(SELECT + " where t.initiator_id = :i and t.idempotency_key = :k")
                .param("i", initiatorId).param("k", idempotencyKey).query(TaskRepository::map).optional();
    }

    /** Optimistic write: succeeds only if the row is still at {@code version}. Column names come from code, never from input. */
    public boolean update(UUID id, long version, boolean bump, Map<String, Object> columns) {
        Map<String, Object> params = new LinkedHashMap<>(columns);
        StringBuilder sql = new StringBuilder("update tasks set ");
        columns.keySet().forEach(c -> sql.append(c).append(" = :").append(c).append(", "));
        sql.append("version = version + ").append(bump ? 1 : 0).append(" where id = :_id and version = :_v");
        params.put("_id", id);
        params.put("_v", version);
        return jdbc.sql(sql.toString()).params(params).update() == 1;
    }

    public static Task map(ResultSet rs, int i) throws SQLException {
        return new Task(
                rs.getObject("id", UUID.class), rs.getObject("initiator_id", UUID.class), rs.getString("initiator_name"),
                rs.getObject("idempotency_key", UUID.class), rs.getString("content_hash"),
                OperationType.valueOf(rs.getString("operation_type")), rs.getString("reference"), rs.getBigDecimal("amount"),
                rs.getString("comment"), TaskState.valueOf(rs.getString("state")), rs.getLong("version"),
                rs.getBoolean("attention_required"), instant(rs, "attention_since"), rs.getBoolean("discrepancy"),
                rs.getBoolean("rejection_ack_by_initiator"), rs.getBoolean("rejection_ack_by_operator"),
                (Integer) rs.getObject("last_sequence"), instant(rs, "first_attempt_at"), instant(rs, "accepted_at"),
                instant(rs, "completed_at"), outcome(rs.getString("result_outcome")), rs.getString("result_code"),
                rs.getString("result_message"), rs.getString("rejection_reason"), rs.getString("close_reason"),
                rs.getString("closed_by"), instant(rs, "closed_at"),
                rs.getString("external_verdict") == null ? null : ExternalVerdict.valueOf(rs.getString("external_verdict")),
                outcome(rs.getString("external_result_outcome")), rs.getString("external_result_code"),
                instant(rs, "external_result_received_at"), rs.getBoolean("confirmed_after_manual_close"),
                instant(rs, "created_at"), instant(rs, "updated_at"), rs.getString("demo_scenario"));
    }

    private static ResultOutcome outcome(String s) {
        return s == null ? null : ResultOutcome.valueOf(s);
    }

    private static Instant instant(ResultSet rs, String col) throws SQLException {
        OffsetDateTime o = rs.getObject(col, OffsetDateTime.class);
        return o == null ? null : o.toInstant();
    }
}
