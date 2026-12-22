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

    void start(UUID attemptId, UUID taskId, UUID outboxId, OutboxRow.Kind kind, String trigger, Instant now) {
        jdbc.sql("""
                        insert into dispatch_attempt (id, task_id, outbox_id, kind, trigger, actor, started_at, outcome)
                        values (:id, :task, :outbox, :kind, :trigger, :actor, :now, 'IN_FLIGHT')""")
                .param("id", attemptId).param("task", taskId).param("outbox", outboxId).param("kind", kind.name())
                .param("trigger", trigger).param("actor", ACTOR).param("now", OutboxRepository.ts(now)).update();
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

    Optional<Instant> firstStartedAt(UUID taskId) {
        return jdbc.sql("select min(started_at) as first_at from dispatch_attempt where task_id = :t").param("t", taskId)
                .query((rs, i) -> Optional.ofNullable(OutboxRepository.instant(rs, "first_at"))).single();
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
