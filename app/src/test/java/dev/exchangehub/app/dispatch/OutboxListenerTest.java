package dev.exchangehub.app.dispatch;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.exchangehub.app.tasks.ExternalMessage;
import dev.exchangehub.app.tasks.ExternalMessages;
import dev.exchangehub.app.tasks.MessageKind;
import dev.exchangehub.app.tasks.MessageSource;
import dev.exchangehub.app.tasks.ResultOutcome;
import dev.exchangehub.app.tasks.TaskState;
import dev.exchangehub.app.tasks.TaskTransition;
import dev.exchangehub.app.tasks.TransitionRequest;
import java.sql.Timestamp;
import java.time.Duration;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** D07, spec §4.2 "side effects": the outbox row appears and changes in the transaction of the transition, never after it. */
class OutboxListenerTest {

    private DispatchTestSupport s;

    @BeforeEach
    void setUp() {
        s = new DispatchTestSupport();
    }

    @Test
    void creatingATaskCreatesOneReadySubmitRecordInTheSameTransaction() {
        UUID id = s.createTask();

        assertThat(s.outbox("task_id = ? and kind = 'SUBMIT' and state = 'PENDING' and next_attempt_at = ?", id,
                Timestamp.from(s.system.clock.instant()))).isEqualTo(1);
        assertThat(s.outbox("task_id = ?", id)).isEqualTo(1);
    }

    @Test
    void rollbackOfTheTransitionLeavesNoOutboxRecord() {
        UUID id = UUID.randomUUID();

        s.tx.executeWithoutResult(status -> {
            s.machine.create(s.newTask(id)).orElseThrow();
            assertThat(s.system.app().getBean(org.springframework.jdbc.core.simple.JdbcClient.class)
                    .sql("select count(*) from dispatch_outbox where task_id = :t").param("t", id).query(Long.class).single())
                    .as("visible inside the transaction").isEqualTo(1);
            status.setRollbackOnly();
        });

        assertThat(s.system.appCount("select count(*) from tasks where id = ?", id)).isZero();
        assertThat(s.outbox("task_id = ?", id)).as("the outbox row was rolled back with the task").isZero();
    }

    @Test
    void anExceptionAfterTheTransitionRollsBackTaskAndOutboxTogether() {
        UUID id = UUID.randomUUID();

        assertThatThrownBy(() -> s.tx.executeWithoutResult(status -> {
            s.machine.create(s.newTask(id)).orElseThrow();
            throw new IllegalStateException("boom");
        })).isInstanceOf(IllegalStateException.class);

        assertThat(s.system.appCount("select count(*) from tasks")).isZero();
        assertThat(s.system.appCount("select count(*) from dispatch_outbox")).isZero();
    }

    @Test
    void acceptanceReplacesTheSubmitWithAStatusCheckDueAfterTheResultTimeout() {
        UUID id = s.createTask();

        s.machine.fire(id, TaskTransition.SUBMIT_ACCEPTED, TransitionRequest.by("system:dispatcher"));

        assertThat(s.outbox("task_id = ? and state in ('PENDING', 'IN_FLIGHT')", id)).as("one active record").isEqualTo(1);
        assertThat(s.outbox("task_id = ? and kind = 'STATUS_CHECK' and state = 'PENDING' and next_attempt_at = ?", id,
                Timestamp.from(s.system.clock.instant().plus(Duration.ofMinutes(10))))).isEqualTo(1);
        assertThat(s.outbox("task_id = ? and kind = 'SUBMIT' and state in ('DONE', 'CANCELLED')", id)).isEqualTo(1);
    }

    @Test
    void aResultCancelsTheActiveRecord() {
        UUID id = s.createTask();

        s.system.app().getBean(ExternalMessages.class).apply(new ExternalMessage(UUID.randomUUID(), id, 2, MessageKind.RESULT,
                ResultOutcome.SUCCEEDED, "OK", null, MessageSource.STATUS_CHECK, null, "system:dispatcher"));

        assertThat(s.task(id).state()).isEqualTo(TaskState.COMPLETED);
        assertThat(s.outbox("task_id = ? and state in ('PENDING', 'IN_FLIGHT')", id)).isZero();
        assertThat(s.outbox("task_id = ? and state = 'CANCELLED'", id)).isEqualTo(1);
    }

    @Test
    void manualCloseBeforeAnySendTurnsTheRecordIntoStatusChecksOnly() {
        UUID id = s.createTask();

        s.machine.fire(id, TaskTransition.CLOSED_BY_OPERATOR, TransitionRequest.by("operator1").reason("связь недоступна"));

        assertThat(s.outbox("task_id = ? and kind = 'SUBMIT' and state in ('PENDING', 'IN_FLIGHT')", id)).as("no more submits").isZero();
        assertThat(s.outbox("task_id = ? and kind = 'STATUS_CHECK' and state = 'PENDING'", id)).as("status checks go on (D06)").isEqualTo(1);
    }

    @Test
    void manualRetryMakesThePendingRecordDueNow() {
        UUID id = s.createTask();
        s.system.appExecute("update dispatch_outbox set next_attempt_at = next_attempt_at + interval '1 hour' where task_id = '" + id + "'");

        s.machine.fire(id, TaskTransition.MANUAL_RETRY, TransitionRequest.by("operator1"));

        assertThat(s.outbox("task_id = ? and state = 'PENDING' and trigger = 'MANUAL' and next_attempt_at = ?", id,
                Timestamp.from(s.system.clock.instant()))).isEqualTo(1);
    }

    @Test
    void closedTasksOfOtherTransitionsDoNotTouchTheOutbox() {
        UUID id = s.createTask();
        long before = s.outbox("task_id = ?", id);

        s.machine.fire(id, TaskTransition.ATTENTION_RAISED, TransitionRequest.by("system:dispatcher"));

        assertThat(s.outbox("task_id = ?", id)).isEqualTo(before);
        assertThat(s.outbox("task_id = ? and state = 'PENDING'", id)).isEqualTo(1);
    }

    @Test
    void aResubmitAfterNotFoundCarriesTheFailureCountSoTheTimeoutLoopBacksOff() {
        UUID id = s.createTask();
        s.machine.fire(id, TaskTransition.OUTCOME_BECAME_UNKNOWN, TransitionRequest.by("system:dispatcher"));
        s.system.appExecute("update dispatch_outbox set kind = 'STATUS_CHECK', consecutive_failures = 3 where task_id = '" + id + "'");

        s.machine.fire(id, TaskTransition.STATUS_NOT_FOUND_RESUBMIT, TransitionRequest.by("system:dispatcher"));

        assertThat(s.outbox("task_id = ? and kind = 'SUBMIT' and state = 'PENDING' and consecutive_failures = 3 and next_attempt_at = ?", id,
                Timestamp.from(s.system.clock.instant()))).as("sent now, but the pause counter is not reset").isEqualTo(1);
    }
}
