package dev.exchangehub.app.tasks;

import dev.exchangehub.app.audit.AuditEntry;
import dev.exchangehub.app.audit.AuditLog;
import dev.exchangehub.app.tasks.internal.ResultOrderingPolicy;
import dev.exchangehub.app.tasks.internal.TaskRepository;
import java.time.Clock;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The single entry point for applying a message of the external system (ADR-0001, H06): push ({@code inbound}),
 * {@code latestResult} of a status request ({@code dispatch}) and reconciliation. Idempotent: a repeated
 * {@code messageId} gives {@code DUPLICATE}, a {@code sequence} not newer than {@code last_sequence} gives {@code STALE}
 * (and an audit entry {@code MESSAGE_STALE}); neither changes the task. The {@code processed_message} key, the
 * transition and the audit entry are one transaction, so a failed application leaves the key free and the redelivery
 * is processed again (B1).
 *
 * <p><b>Transactions.</b> Expected outcomes (all values of {@link ApplyOutcome}, including an unknown operation) are
 * returned, never thrown. An exception therefore means a bug or a database failure, and it marks the surrounding
 * transaction rollback-only: do not catch it inside the same transaction and carry on. Callers that must record
 * something regardless of the result (raw inbound record, quarantine entry) do so in their own {@code REQUIRES_NEW}
 * transaction or outside the transaction that calls {@code apply}.
 */
@Service
public class ExternalMessages {

    private final TaskRepository tasks;
    private final TaskStateMachine machine;
    private final AuditLog audit;
    private final JdbcClient jdbc;
    private final Clock clock;

    ExternalMessages(TaskRepository tasks, TaskStateMachine machine, AuditLog audit, JdbcClient jdbc, Clock clock) {
        this.tasks = tasks;
        this.machine = machine;
        this.audit = audit;
        this.jdbc = jdbc;
        this.clock = clock;
    }

    @Transactional
    public ApplyOutcome apply(ExternalMessage m) {
        Optional<Task> locked = tasks.lock(m.operationKey());
        if (locked.isEmpty()) {
            return ApplyOutcome.UNKNOWN_OPERATION;
        }
        Task task = locked.get();
        ResultOrderingPolicy.Decision d = ResultOrderingPolicy.decide(task.state(), task.lastSequence(), m.sequence(), m.kind(), m.outcome());

        // the dedup key is taken only together with the application; the row lock above serializes concurrent copies.
        // No conflict target: a clash on message_id (same message) and on (operation_key, sequence) (another message
        // with a sequence we already processed) both end up here.
        boolean first = jdbc.sql("""
                        insert into processed_message (message_id, operation_key, sequence, source, inbound_id, decision, processed_at)
                        values (:id, :op, :seq, :source, :inbound, :decision, :now) on conflict do nothing""")
                .param("id", m.messageId()).param("op", m.operationKey()).param("seq", m.sequence())
                .param("source", m.source().name()).param("inbound", m.inboundId()).param("decision", d.outcome().name())
                .param("now", TaskRepository.ts(clock.instant()))
                .update() == 1;
        if (!first && jdbc.sql("select count(*) from processed_message where message_id = :id").param("id", m.messageId())
                .query(Long.class).single() > 0) {
            return ApplyOutcome.DUPLICATE;
        }
        if (d.outcome() == ApplyOutcome.STALE) {
            Map<String, Object> details = new LinkedHashMap<>();
            details.put("sequence", m.sequence());
            details.put("lastSequence", task.lastSequence());
            details.put("kind", m.kind().name());
            details.put("source", m.source().name());
            audit.record(AuditEntry.of(m.actor(), "MESSAGE_STALE").withTask(task.id())
                    .withStates(task.state().name(), task.state().name()).withMessage(m.messageId())
                    .withReason("ignored: stale").withDetails(details));
            return ApplyOutcome.STALE;
        }
        TransitionRequest rq = TransitionRequest.by(m.actor()).message(m.messageId(), m.sequence());
        if (m.kind() == MessageKind.RESULT) {
            rq.result(m.outcome(), m.resultCode(), m.message());
        }
        machine.fireForMessage(task.id(), d.transition(), rq);
        return d.outcome();
    }
}
