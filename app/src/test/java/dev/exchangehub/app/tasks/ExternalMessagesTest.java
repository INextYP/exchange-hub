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

        ExternalMessage stale = s.progress(id, 1);
        assertThat(s.messages.apply(stale)).isEqualTo(ApplyOutcome.STALE);
        assertThat(s.task(id).lastSequence()).isEqualTo(1);
        assertThat(s.task(id).state()).isEqualTo(TaskState.ACCEPTED);
        // D04: the ignored message leaves a trace in the history, without a state change
        assertThat(s.system.appCount("select count(*) from audit_log where task_id = ? and action = 'MESSAGE_STALE' and message_id = ? and from_state = to_state and (details ->> 'sequence')::int = 1",
                id, stale.messageId())).isEqualTo(1);
    }

    @Test
    void aRedeliveredStaleMessageIsADuplicateAndLeavesOnlyOneTrace() {
        UUID id = s.newTask();
        s.messages.apply(s.result(id, 3, ResultOutcome.SUCCEEDED));
        ExternalMessage stale = s.progress(id, 2);

        assertThat(s.messages.apply(stale)).isEqualTo(ApplyOutcome.STALE);
        assertThat(s.messages.apply(stale)).isEqualTo(ApplyOutcome.DUPLICATE);

        assertThat(s.audit(id, "MESSAGE_STALE")).isEqualTo(1);
        assertThat(s.task(id).lastSequence()).isEqualTo(3);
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
        assertThat(t.rejectionReason()).isEqualTo("msg-2");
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
        // the operator must see what the external system actually said
        assertThat(t.externalResultOutcome()).isEqualTo(ResultOutcome.FAILED);
        assertThat(t.externalResultCode()).isEqualTo("CODE-4");
        assertThat(t.externalResultReceivedAt()).isNotNull();
        assertThat(s.system.appCount("select count(*) from audit_log where task_id = ? and action = 'RESULT_CONFLICTS_WITH_FINAL' and details ->> 'resultCode' = 'CODE-4'", id)).isEqualTo(1);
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
    void callbackKeepsItsInboundReferenceAndStatusCheckHasNone() {
        UUID id = s.newTask();
        UUID inbound = s.insertInbound(id);
        ExternalMessage callback = new ExternalMessage(UUID.randomUUID(), id, 1, MessageKind.PROGRESS, null, null, null,
                MessageSource.CALLBACK, inbound, "system:inbound");

        assertThat(s.messages.apply(callback)).isEqualTo(ApplyOutcome.APPLIED);
        assertThat(s.messages.apply(s.result(id, 2, ResultOutcome.SUCCEEDED))).isEqualTo(ApplyOutcome.APPLIED);

        assertThat(s.system.appCount("select count(*) from processed_message where source = 'CALLBACK' and inbound_id = ? and operation_key = ? and sequence = 1", inbound, id)).isEqualTo(1);
        assertThat(s.system.appCount("select count(*) from processed_message where source = 'STATUS_CHECK' and inbound_id is null and sequence = 2")).isEqualTo(1);
    }

    @Test
    void theApiRefusesACallbackWithoutAnInboundRecord() {
        assertThatThrownBy(() -> new ExternalMessage(UUID.randomUUID(), UUID.randomUUID(), 1, MessageKind.PROGRESS, null, null, null,
                MessageSource.CALLBACK, null, "system:inbound")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ExternalMessage(UUID.randomUUID(), UUID.randomUUID(), 1, MessageKind.PROGRESS, null, null, null,
                MessageSource.STATUS_CHECK, UUID.randomUUID(), "system:dispatcher")).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void theDatabaseRefusesACallbackWithoutAnInboundRecordAndAStatusCheckWithOne() {
        UUID id = s.newTask();
        UUID inbound = s.insertInbound(id);
        String insert = "insert into processed_message (message_id, operation_key, sequence, source, inbound_id, decision, processed_at) values ('%s', '%s', 1, '%s', %s, 'APPLIED', now())";

        assertThatThrownBy(() -> s.system.appExecute(insert.formatted(UUID.randomUUID(), id, "CALLBACK", "null")))
                .hasMessageContaining("ck_processed_source_inbound");
        assertThatThrownBy(() -> s.system.appExecute(insert.formatted(UUID.randomUUID(), id, "STATUS_CHECK", "'" + inbound + "'")))
                .hasMessageContaining("ck_processed_source_inbound");
        assertThatThrownBy(() -> s.system.appExecute(insert.formatted(UUID.randomUUID(), id, "WHATEVER", "null")))
                .hasMessageContaining("source");
        assertThat(s.system.appCount("select count(*) from processed_message")).isZero();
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
