package dev.exchangehub.app.dispatch;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** SQL of {@code dispatch_attempt}: one row per HTTP attempt, with its own {@code attemptId} (D04). */
@Repository
class AttemptRepository {

    static final String ACTOR = "system:dispatcher";

    private final JdbcClient jdbc;

    AttemptRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    void start(UUID attemptId, UUID taskId, UUID outboxId, OutboxRow.Kind kind, String trigger, String actor, Instant now) {
        jdbc.sql("""
                        insert into dispatch_attempt (id, task_id, outbox_id, kind, trigger, actor, started_at, outcome)
                        values (:id, :task, :outbox, :kind, :trigger, :actor, :now, 'IN_FLIGHT')""")
                .param("id", attemptId).param("task", taskId).param("outbox", outboxId).param("kind", kind.name())
                .param("trigger", trigger).param("actor", actor).param("now", OutboxRepository.ts(now)).update();
    }

    /** The latest attempt of the record that never got an outcome: its worker is gone. @return its id */
    Optional<UUID> expireInFlight(UUID outboxId, Instant now) {
        return jdbc.sql("""
                        update dispatch_attempt set outcome = 'LEASE_EXPIRED', finished_at = :now,
                               duration_ms = (extract(epoch from (:now - started_at)) * 1000)::bigint
                        where outbox_id = :o and outcome = 'IN_FLIGHT' returning id""")
                .param("o", outboxId).param("now", OutboxRepository.ts(now)).query(UUID.class).optional();
    }

    /** Writes the outcome. A late outcome of a worker that lost its lease may overwrite LEASE_EXPIRED with LEASE_LOST. */
    void finish(UUID attemptId, Instant now, String outcome, Integer httpStatus, String errorClass, String errorDetail, Instant nextAttemptAt) {
        jdbc.sql("""
                        update dispatch_attempt set outcome = :outcome, finished_at = :now,
                               duration_ms = (extract(epoch from (:now - started_at)) * 1000)::bigint,
                               http_status = :http, error_class = :cls, error_detail = :detail, next_attempt_at = :next
                        where id = :id and outcome in ('IN_FLIGHT', 'LEASE_EXPIRED')""")
                .param("id", attemptId).param("outcome", outcome).param("now", OutboxRepository.ts(now)).param("http", httpStatus)
                .param("cls", errorClass).param("detail", truncate(errorDetail)).param("next", OutboxRepository.ts(nextAttemptAt)).update();
    }

    /** Whether the task's latest attempt was refused for our own credentials (H11): no per-task alarm in that case. */
    boolean lastIsConfigurationError(UUID taskId) {
        return jdbc.sql("select error_class from dispatch_attempt where task_id = :t order by started_at desc, id desc limit 1")
                .param("t", taskId).query(String.class).optional().filter("CONFIGURATION"::equals).isPresent();
    }

    /**
     * Tasks that have been in trouble for longer than the attention threshold and are not flagged yet (spec §4.1): sending
     * or unknown outcome counted from the first attempt, accepted counted from {@code acceptedAt + resultTimeout}.
     * Read-only query on {@code tasks}; the flag itself is set through the state machine. Tasks whose last attempt was a
     * configuration error are left out (H11).
     */
    List<UUID> pastAttentionThreshold(Instant sendingCutoff, Instant acceptedCutoff) {
        return jdbc.sql("""
                        select t.id from tasks t
                        where not t.attention_required
                          and ((t.state in ('PENDING_DISPATCH', 'OUTCOME_UNKNOWN')
                                and (select min(a.started_at) from dispatch_attempt a where a.task_id = t.id) <= :sending)
                            or (t.state = 'ACCEPTED' and t.accepted_at <= :accepted))
                          and coalesce((select a.error_class from dispatch_attempt a where a.task_id = t.id
                                        order by a.started_at desc, a.id desc limit 1), '') <> 'CONFIGURATION'
                        order by t.created_at limit 100""")
                .param("sending", OutboxRepository.ts(sendingCutoff)).param("accepted", OutboxRepository.ts(acceptedCutoff))
                .query(UUID.class).list();
    }

    Optional<Instant> firstStartedAt(UUID taskId) {
        return jdbc.sql("select min(started_at) as first_at from dispatch_attempt where task_id = :t").param("t", taskId)
                .query((rs, i) -> Optional.ofNullable(OutboxRepository.instant(rs, "first_at"))).single();
    }

    /** Attempt count and the last error of each given task in one query; tasks without attempts are absent. */
    java.util.Map<UUID, AttemptSummary> summaries(java.util.Collection<UUID> taskIds) {
        java.util.Map<UUID, AttemptSummary> out = new java.util.HashMap<>();
        if (taskIds.isEmpty()) {
            return out;
        }
        jdbc.sql("""
                        select task_id, count(*) as n, (array_agg(error_detail order by started_at desc, id desc))[1] as last_error
                        from dispatch_attempt where task_id = any(:ids) group by task_id""")
                .param("ids", taskIds.toArray(UUID[]::new))
                .query((rs, i) -> out.put(rs.getObject("task_id", UUID.class), new AttemptSummary(rs.getInt("n"), rs.getString("last_error"))))
                .list();
        return out;
    }

    List<AttemptRecord> forTask(UUID taskId) {
        return jdbc.sql("select * from dispatch_attempt where task_id = :t order by started_at, id").param("t", taskId)
                .query((rs, i) -> new AttemptRecord(rs.getObject("id", UUID.class), rs.getString("kind"), rs.getString("trigger"),
                        rs.getString("actor"), OutboxRepository.instant(rs, "started_at"), OutboxRepository.instant(rs, "finished_at"),
                        (Long) rs.getObject("duration_ms"), (Integer) rs.getObject("http_status"), rs.getString("outcome"),
                        rs.getString("error_class"), rs.getString("error_detail"), OutboxRepository.instant(rs, "next_attempt_at")))
                .list();
    }

    private static String truncate(String s) {
        return s == null || s.length() <= 500 ? s : s.substring(0, 500);
    }
}
