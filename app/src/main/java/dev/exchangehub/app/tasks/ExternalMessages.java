package dev.exchangehub.app.tasks;

import dev.exchangehub.app.tasks.internal.ResultOrderingPolicy;
import dev.exchangehub.app.tasks.internal.TaskRepository;
import java.time.Clock;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The single entry point for applying a message of the external system (ADR-0001, H06): push ({@code inbound}),
 * {@code latestResult} of a status request ({@code dispatch}) and reconciliation. Idempotent: a repeated
 * {@code messageId} gives {@code DUPLICATE}, a {@code sequence} not newer than {@code last_sequence} gives {@code STALE},
 * neither changes anything. Everything — the {@code processed_message} key, the transition, the audit entry — is one
 * transaction, so a failed application leaves the key free and the redelivery is processed again (B1).
 */
@Service
public class ExternalMessages {

    private final TaskRepository tasks;
    private final TaskStateMachine machine;
    private final JdbcClient jdbc;
    private final Clock clock;

    ExternalMessages(TaskRepository tasks, TaskStateMachine machine, JdbcClient jdbc, Clock clock) {
        this.tasks = tasks;
        this.machine = machine;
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

        // the dedup key is taken only together with the application; the row lock above serializes concurrent copies
        boolean first = jdbc.sql("""
                        insert into processed_message (message_id, inbound_id, decision, processed_at)
                        values (:id, :inbound, :decision, :now) on conflict (message_id) do nothing""")
                .param("id", m.messageId()).param("inbound", m.inboundId()).param("decision", d.outcome().name())
                .param("now", TaskRepository.ts(clock.instant()))
                .update() == 1;
        if (!first) {
            return ApplyOutcome.DUPLICATE;
        }
        if (d.transition() != null) {
            TransitionRequest rq = TransitionRequest.by(m.actor()).message(m.messageId(), m.sequence());
            if (m.kind() == MessageKind.RESULT) {
                rq.result(m.outcome(), m.resultCode(), m.message());
            }
            machine.fire(task.id(), d.transition(), rq);
        }
        return d.outcome();
    }
}
