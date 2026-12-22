package dev.exchangehub.app.tasks;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * ADR-0001/0003, spec §7.5: the single entry point for external messages — idempotent, ordered by sequence, one
 * transaction with processed_message and audit. Real PostgreSQL, real beans.
 */
class ExternalMessagesTest {

    private TasksTestSupport s;

    @BeforeEach
    void setUp() {
        s = new TasksTestSupport();
    }

    @Test
    void progressMovesToAcceptedAndWritesDedupKeyAndAuditInOneStep() {
        UUID id = s.newTask();
        ExternalMessage m = s.progress(id, 1);

        assertThat(s.messages.apply(m)).isEqualTo(ApplyOutcome.APPLIED);

        Task t = s.task(id);
        assertThat(t.state()).isEqualTo(TaskState.ACCEPTED);
        assertThat(t.lastSequence()).isEqualTo(1);
        assertThat(t.acceptedAt()).isEqualTo(dev.exchangehub.app.support.TestSystem.START);
        assertThat(s.system.appCount("select count(*) from processed_message where message_id = ?", m.messageId())).isEqualTo(1);
        assertThat(s.system.appCount("select count(*) from audit_log where task_id = ? and action = 'PROGRESS_ACCEPTED' and message_id = ? and from_state = 'PENDING_DISPATCH' and to_state = 'ACCEPTED'",
                id, m.messageId())).isEqualTo(1);
    }

    @Test
    void sameMessageIdTwiceIsADuplicateAndChangesNothing() {
        UUID id = s.newTask();
        ExternalMessage m = s.result(id, 2, ResultOutcome.SUCCEEDED);
        assertThat(s.messages.apply(m)).isEqualTo(ApplyOutcome.APPLIED);
        long version = s.task(id).version();
        long audits = s.system.appCount("select count(*) from audit_log where task_id = ?", id);

        assertThat(s.messages.apply(m)).isEqualTo(ApplyOutcome.DUPLICATE);

        assertThat(s.task(id).version()).isEqualTo(version);
        assertThat(s.system.appCount("select count(*) from audit_log where task_id = ?", id)).isEqualTo(audits);
        assertThat(s.system.appCount("select count(*) from processed_message")).isEqualTo(1);
    }

    @Test
    void anotherMessageWithTheSameOrAnOlderSequenceIsStale() {
        UUID id = s.newTask();
        assertThat(s.messages.apply(s.progress(id, 1))).isEqualTo(ApplyOutcome.APPLIED);

        assertThat(s.messages.apply(s.progress(id, 1))).isEqualTo(ApplyOutcome.STALE);
        assertThat(s.task(id).lastSequence()).isEqualTo(1);
        assertThat(s.task(id).state()).isEqualTo(TaskState.ACCEPTED);
    }

    @Test
    void progressArrivingAfterResultCannotRollBackCompleted() {
        UUID id = s.newTask();
        assertThat(s.messages.apply(s.result(id, 2, ResultOutcome.SUCCEEDED))).isEqualTo(ApplyOutcome.APPLIED);
        assertThat(s.task(id).state()).isEqualTo(TaskState.COMPLETED);

        assertThat(s.messages.apply(s.progress(id, 1))).isEqualTo(ApplyOutcome.STALE);

        Task t = s.task(id);
        assertThat(t.state()).isEqualTo(TaskState.COMPLETED);
        assertThat(t.completedAt()).isNotNull();
        assertThat(t.resultOutcome()).isEqualTo(ResultOutcome.SUCCEEDED);
        assertThat(t.lastSequence()).isEqualTo(2);
    }

    @Test
    void resultFailedRejectsWithReason() {
        UUID id = s.newTask();

        assertThat(s.messages.apply(s.result(id, 2, ResultOutcome.FAILED))).isEqualTo(ApplyOutcome.APPLIED);

        Task t = s.task(id);
        assertThat(t.state()).isEqualTo(TaskState.REJECTED);
        assertThat(t.rejectionReason()).isEqualTo("CODE-2");
        assertThat(t.completedAt()).isNull();
    }

    @Test
    void newerMessageAfterAFinalStateIsIgnoredAndOnlyADifferentOutcomeFlagsADiscrepancy() {
        UUID id = s.newTask();
        s.messages.apply(s.result(id, 2, ResultOutcome.SUCCEEDED));

        assertThat(s.messages.apply(s.result(id, 3, ResultOutcome.SUCCEEDED))).isEqualTo(ApplyOutcome.IGNORED_FINAL);
        assertThat(s.task(id).discrepancy()).isFalse();
        assertThat(s.messages.apply(s.result(id, 4, ResultOutcome.FAILED))).isEqualTo(ApplyOutcome.IGNORED_FINAL);

        Task t = s.task(id);
        assertThat(t.state()).isEqualTo(TaskState.COMPLETED);
        assertThat(t.discrepancy()).isTrue();
        assertThat(t.lastSequence()).isEqualTo(4);
    }

    @Test
    void resultAfterManualCloseIsRecordedAsDiscrepancyAndTheTaskStaysClosed() {
        UUID id = s.newTask();
        s.close(id);

        assertThat(s.messages.apply(s.result(id, 2, ResultOutcome.SUCCEEDED))).isEqualTo(ApplyOutcome.RECORDED_DISCREPANCY);

        Task t = s.task(id);
        assertThat(t.state()).isEqualTo(TaskState.CLOSED_MANUALLY);
        assertThat(t.discrepancy()).isTrue();
        assertThat(t.externalVerdict()).isEqualTo(ExternalVerdict.RESULT_RECEIVED);
        assertThat(t.externalResultOutcome()).isEqualTo(ResultOutcome.SUCCEEDED);
        assertThat(t.completedAt()).as("completed means a result was applied, not recorded (D06)").isNull();
    }

    @Test
    void progressAfterManualCloseOnlyAdvancesTheSequence() {
        UUID id = s.newTask();
        s.close(id);
        long version = s.task(id).version();

        assertThat(s.messages.apply(s.progress(id, 1))).isEqualTo(ApplyOutcome.APPLIED);

        Task t = s.task(id);
        assertThat(t.state()).isEqualTo(TaskState.CLOSED_MANUALLY);
        assertThat(t.discrepancy()).isFalse();
        assertThat(t.version()).as("T11a does not change the version").isEqualTo(version);
        assertThat(t.lastSequence()).isEqualTo(1);
    }

    @Test
    void unknownOperationStoresNothing() {
        ExternalMessage m = s.progress(UUID.randomUUID(), 1);

        assertThat(s.messages.apply(m)).isEqualTo(ApplyOutcome.UNKNOWN_OPERATION);

        assertThat(s.system.appCount("select count(*) from processed_message")).isZero();
    }

    @Test
    void failedApplicationLeavesTheDedupKeyFree() {
        UUID id = s.newTask();
        ExternalMessage m = s.progress(id, 1);

        assertThatThrownBy(() -> s.tx.executeWithoutResult(status -> {
            s.messages.apply(m);
            throw new IllegalStateException("crash after apply, before commit");
        })).isInstanceOf(IllegalStateException.class);

        assertThat(s.system.appCount("select count(*) from processed_message")).isZero();
        assertThat(s.task(id).state()).isEqualTo(TaskState.PENDING_DISPATCH);
        assertThat(s.audit(id, "PROGRESS_ACCEPTED")).isZero();
        assertThat(s.messages.apply(m)).as("the redelivery is processed from scratch").isEqualTo(ApplyOutcome.APPLIED);
    }

    @Test
    void parallelCopiesOfOneMessageApplyExactlyOnce() throws Exception {
        UUID id = s.newTask();
        ExternalMessage m = s.result(id, 2, ResultOutcome.SUCCEEDED);
        CyclicBarrier start = new CyclicBarrier(8);
        List<Callable<ApplyOutcome>> calls = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            calls.add(() -> {
                start.await();
                return s.messages.apply(m);
            });
        }

        List<ApplyOutcome> outcomes = new ArrayList<>();
        try (var pool = Executors.newFixedThreadPool(8)) {
            for (Future<ApplyOutcome> f : pool.invokeAll(calls)) {
                outcomes.add(f.get());
            }
        }

        assertThat(outcomes).filteredOn(o -> o == ApplyOutcome.APPLIED).hasSize(1);
        assertThat(outcomes).filteredOn(o -> o == ApplyOutcome.DUPLICATE).hasSize(7);
        assertThat(s.audit(id, "RESULT_SUCCEEDED")).isEqualTo(1);
    }
}
