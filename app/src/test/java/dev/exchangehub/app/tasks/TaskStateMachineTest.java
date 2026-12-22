package dev.exchangehub.app.tasks;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.exchangehub.app.audit.AuditRecord;
import dev.exchangehub.app.common.ApiException;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Spec §4.2: allowed transitions, optimistic version, audit and event in the same transaction. */
class TaskStateMachineTest {

    private TasksTestSupport s;
    private final List<TaskTransitioned> events = TasksTestSupport.EVENTS;

    @BeforeEach
    void setUp() {
        s = new TasksTestSupport();
    }

    @Test
    void creationStartsInPendingDispatchWithAuditAndAnEventForDispatch() {
        UUID id = s.newTask();

        Task t = s.task(id);
        assertThat(t.state()).isEqualTo(TaskState.PENDING_DISPATCH);
        assertThat(t.version()).isZero();
        assertThat(s.audit(id, "CREATED")).isEqualTo(1);
        assertThat(events).anySatisfy(e -> {
            assertThat(e.transition()).isEqualTo(TaskTransition.CREATED);
            assertThat(e.from()).isNull();
            assertThat(e.to()).isEqualTo(TaskState.PENDING_DISPATCH);
            assertThat(e.task().id()).isEqualTo(id);
        });
    }

    @Test
    void creationWithTheSameKeyDoesNothingTwice() {
        UUID id = s.newTask();
        Task t = s.task(id);

        var again = s.machine.create(new NewTask(UUID.randomUUID(), t.initiatorId(), "initiator1", t.idempotencyKey(), t.contentHash(),
                t.operationType(), t.reference(), t.amount(), t.comment()));

        assertThat(again).isEmpty();
        assertThat(s.system.appCount("select count(*) from tasks")).isEqualTo(1);
    }

    @Test
    void transitionBumpsVersionWritesAuditAndPublishesAnEvent() {
        UUID id = s.newTask();
        events.clear();

        Task t = s.machine.fire(id, TaskTransition.SUBMIT_ACCEPTED, TransitionRequest.by("system:dispatcher").expectedVersion(0L));

        assertThat(t.state()).isEqualTo(TaskState.ACCEPTED);
        assertThat(t.version()).isEqualTo(1);
        assertThat(s.system.appCount("select count(*) from audit_log where task_id = ? and action = 'SUBMIT_ACCEPTED' and actor = 'system:dispatcher' and from_state = 'PENDING_DISPATCH' and to_state = 'ACCEPTED'", id)).isEqualTo(1);
        assertThat(events).singleElement().satisfies(e -> {
            assertThat(e.transition()).isEqualTo(TaskTransition.SUBMIT_ACCEPTED);
            assertThat(e.to()).isEqualTo(TaskState.ACCEPTED);
        });
    }

    @Test
    void staleExpectedVersionIsRejectedWithoutChanges() {
        UUID id = s.newTask();

        assertThatThrownBy(() -> s.machine.fire(id, TaskTransition.MANUAL_RETRY, TransitionRequest.by("operator1").expectedVersion(5L)))
                .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.code()).isEqualTo("STALE_VERSION"));
        assertThat(s.task(id).version()).isZero();
    }

    @Test
    void transitionNotAllowedFromTheCurrentStateIsRejected() {
        UUID id = s.newTask();
        s.messages.apply(s.result(id, 2, ResultOutcome.SUCCEEDED));

        assertThatThrownBy(() -> s.close(id))
                .isInstanceOfSatisfying(ApiException.class, e -> {
                    assertThat(e.code()).isEqualTo("INVALID_TRANSITION");
                    assertThat(e.status().value()).isEqualTo(409);
                });
        assertThat(s.task(id).state()).isEqualTo(TaskState.COMPLETED);
    }

    @Test
    void manualCloseNeedsAReason() {
        UUID id = s.newTask();

        assertThatThrownBy(() -> s.machine.fire(id, TaskTransition.CLOSED_BY_OPERATOR, TransitionRequest.by("operator1").reason("  ")))
                .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.code()).isEqualTo("VALIDATION_FAILED"));
        assertThat(s.task(id).state()).isEqualTo(TaskState.PENDING_DISPATCH);
    }

    @Test
    void resolvingADiscrepancyFollowsD06() {
        UUID id = s.newTask();
        s.close(id);
        s.messages.apply(s.result(id, 2, ResultOutcome.SUCCEEDED));

        assertThatThrownBy(() -> s.machine.fire(id, TaskTransition.KEPT_CLOSED, TransitionRequest.by("operator1").reason("оставить")))
                .isInstanceOfSatisfying(ApiException.class, e -> {
                    assertThat(e.code()).isEqualTo("KEEP_CLOSED_NOT_ALLOWED");
                    assertThat(e.status().value()).isEqualTo(422);
                });

        Task t = s.machine.fire(id, TaskTransition.EXTERNAL_RESULT_ACCEPTED, TransitionRequest.by("operator1").reason("исполнено фактически"));
        assertThat(t.state()).isEqualTo(TaskState.COMPLETED);
        assertThat(t.discrepancy()).isFalse();
        assertThat(t.confirmedAfterManualClose()).isTrue();
        assertThat(t.completedAt()).isNotNull();
    }

    @Test
    void keepClosedIsAllowedForAFailedExternalResult() {
        UUID id = s.newTask();
        s.close(id);
        s.messages.apply(s.result(id, 2, ResultOutcome.FAILED));

        Task t = s.machine.fire(id, TaskTransition.KEPT_CLOSED, TransitionRequest.by("operator1").reason("подтверждаю закрытие"));

        assertThat(t.state()).isEqualTo(TaskState.CLOSED_MANUALLY);
        assertThat(t.discrepancy()).isFalse();
    }

    @Test
    void initiatorAcknowledgementOnlyForRejected() {
        UUID id = s.newTask();
        assertThatThrownBy(() -> s.machine.fire(id, TaskTransition.REJECTION_ACKNOWLEDGED_BY_INITIATOR, TransitionRequest.by("initiator1")))
                .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.code()).isEqualTo("INVALID_TRANSITION"));

        s.messages.apply(s.result(id, 2, ResultOutcome.FAILED));
        Task t = s.machine.fire(id, TaskTransition.REJECTION_ACKNOWLEDGED_BY_INITIATOR, TransitionRequest.by("initiator1"));

        assertThat(t.rejectionAckByInitiator()).isTrue();
        assertThat(t.state()).isEqualTo(TaskState.REJECTED);
    }

    @Test
    void attentionFlagIsClearedByAFinalState() {
        UUID id = s.newTask();
        s.machine.fire(id, TaskTransition.ATTENTION_RAISED, TransitionRequest.by("system:dispatcher"));
        assertThat(s.task(id).attentionRequired()).isTrue();
        assertThat(s.task(id).attentionSince()).isNotNull();

        s.messages.apply(s.result(id, 2, ResultOutcome.SUCCEEDED));

        assertThat(s.task(id).attentionRequired()).isFalse();
    }

    @Test
    void messageDrivenTransitionsCannotBeFiredAroundTheSingleEntryPoint() {
        UUID id = s.newTask();

        for (TaskTransition t : TaskTransition.values()) {
            if (t.messageDriven()) {
                assertThatThrownBy(() -> s.machine.fire(id, t, TransitionRequest.by("system:dispatcher")
                        .message(UUID.randomUUID(), 9).result(ResultOutcome.SUCCEEDED, "X", null)))
                        .as("%s", t).isInstanceOf(IllegalArgumentException.class);
            }
        }
        assertThat(s.task(id).state()).isEqualTo(TaskState.PENDING_DISPATCH);
        assertThat(s.system.appCount("select count(*) from processed_message")).isZero();
    }

    @Test
    void failedAuditWriteRollsBackTheStateChange() {
        UUID id = s.newTask();
        long audits = s.system.appCount("select count(*) from audit_log where task_id = ?", id);

        // a null actor violates audit_log.actor not null: the audit insert fails after the task row was updated
        assertThatThrownBy(() -> s.machine.fire(id, TaskTransition.SUBMIT_ACCEPTED, TransitionRequest.by(null)))
                .isInstanceOf(org.springframework.dao.DataAccessException.class);

        Task t = s.task(id);
        assertThat(t.state()).isEqualTo(TaskState.PENDING_DISPATCH);
        assertThat(t.version()).isZero();
        assertThat(t.acceptedAt()).isNull();
        assertThat(s.system.appCount("select count(*) from audit_log where task_id = ?", id)).isEqualTo(audits);
    }

    @Test
    void twoOperatorsWithTheSameExpectedVersionExactlyOneWins() throws Exception {
        UUID id = s.newTask();
        java.util.concurrent.CyclicBarrier start = new java.util.concurrent.CyclicBarrier(2);
        List<java.util.concurrent.Callable<String>> calls = new java.util.ArrayList<>();
        for (String who : new String[] {"operator1", "operator2"}) {
            calls.add(() -> {
                start.await();
                try {
                    s.machine.fire(id, TaskTransition.MANUAL_RETRY, TransitionRequest.by(who).expectedVersion(0L));
                    return "OK";
                } catch (ApiException e) {
                    return e.status().value() + " " + e.code();
                }
            });
        }

        List<String> results = new java.util.ArrayList<>();
        try (var pool = java.util.concurrent.Executors.newFixedThreadPool(2)) {
            for (var f : pool.invokeAll(calls)) {
                results.add(f.get());
            }
        }

        assertThat(results).containsExactlyInAnyOrder("OK", "409 STALE_VERSION");
        assertThat(s.task(id).version()).isEqualTo(1);
        assertThat(s.audit(id, "MANUAL_RETRY")).isEqualTo(1);
    }

    @Test
    void acceptingAFailedExternalResultAfterManualCloseRejectsTheTask() {
        UUID id = s.newTask();
        s.close(id);
        s.messages.apply(s.result(id, 2, ResultOutcome.FAILED));

        Task t = s.machine.fire(id, TaskTransition.EXTERNAL_RESULT_ACCEPTED, TransitionRequest.by("operator1").reason("факт: отказ"));

        assertThat(t.state()).isEqualTo(TaskState.REJECTED);
        assertThat(t.resultOutcome()).isEqualTo(ResultOutcome.FAILED);
        assertThat(t.rejectionReason()).isEqualTo("CODE-2");
        assertThat(t.discrepancy()).isFalse();
        assertThat(t.confirmedAfterManualClose()).isTrue();
        assertThat(t.completedAt()).isNull();
    }

    @Test
    void discrepancyFromForgottenOperationThenManualCloseIsResolvedWhenAResultArrives() {
        UUID id = s.newTask();
        s.machine.fire(id, TaskTransition.SUBMIT_ACCEPTED, TransitionRequest.by("system:dispatcher"));
        s.machine.fire(id, TaskTransition.EXTERNAL_FORGOT_OPERATION, TransitionRequest.by("system:dispatcher").reason("404 for an accepted operation"));
        assertThat(s.task(id).discrepancy()).isTrue();
        s.close(id);
        // T14/T15 need a stored external result; none exists yet
        assertThatThrownBy(() -> s.machine.fire(id, TaskTransition.KEPT_CLOSED, TransitionRequest.by("operator1").reason("x")))
                .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.code()).isEqualTo("INVALID_TRANSITION"));

        // status checks continue after the close (spec §7.6): a result is recorded (T11) and then T15 resolves the flag
        assertThat(s.messages.apply(s.result(id, 2, ResultOutcome.FAILED))).isEqualTo(ApplyOutcome.RECORDED_DISCREPANCY);
        Task t = s.machine.fire(id, TaskTransition.KEPT_CLOSED, TransitionRequest.by("operator1").reason("подтверждаю закрытие"));

        assertThat(t.state()).isEqualTo(TaskState.CLOSED_MANUALLY);
        assertThat(t.discrepancy()).isFalse();
    }

    @Test
    void manualCloseClearsTheDiscrepancyFlagAndAuditsWhyItWasRaised() {
        // H09: T17 (404 for an accepted operation) raises the flag; T13 clears it, but not without a trace
        UUID id = s.newTask();
        s.machine.fire(id, TaskTransition.SUBMIT_ACCEPTED, TransitionRequest.by("system:dispatcher"));
        s.machine.fire(id, TaskTransition.EXTERNAL_FORGOT_OPERATION,
                TransitionRequest.by("system:reconciliation").reason("внешняя система ответила 404"));
        assertThat(s.task(id).discrepancy()).isTrue();

        s.close(id);

        assertThat(s.task(id).discrepancy()).as("closing with a reason is the operator's decision").isFalse();
        AuditRecord close = s.auditLog.forTask(id).stream()
                .filter(r -> r.action().equals("CLOSED_BY_OPERATOR")).findFirst().orElseThrow();
        assertThat(close.details()).containsKey("discrepancyCleared");
        @SuppressWarnings("unchecked")
        Map<String, Object> cleared = (Map<String, Object>) close.details().get("discrepancyCleared");
        assertThat(cleared).containsEntry("action", "EXTERNAL_FORGOT_OPERATION")
                .containsEntry("actor", "system:reconciliation")
                .containsEntry("reason", "внешняя система ответила 404")
                .containsKeys("auditId", "at");
    }

    @Test
    void aRealResultAfterTheClearingCloseRaisesTheFlagAgain() {
        // D06: a result after a manual close is a discrepancy, even if the close cleared an earlier flag
        UUID id = s.newTask();
        s.machine.fire(id, TaskTransition.SUBMIT_ACCEPTED, TransitionRequest.by("system:dispatcher"));
        s.machine.fire(id, TaskTransition.EXTERNAL_FORGOT_OPERATION,
                TransitionRequest.by("system:reconciliation").reason("внешняя система ответила 404"));
        s.close(id);
        assertThat(s.task(id).discrepancy()).isFalse();

        assertThat(s.messages.apply(s.result(id, 2, ResultOutcome.SUCCEEDED))).isEqualTo(ApplyOutcome.RECORDED_DISCREPANCY);

        Task t = s.task(id);
        assertThat(t.state()).isEqualTo(TaskState.CLOSED_MANUALLY);
        assertThat(t.discrepancy()).as("raised again by the real result").isTrue();
        assertThat(t.externalResultOutcome()).isEqualTo(ResultOutcome.SUCCEEDED);
    }

    @Test
    void manualCloseWithoutAFlagRecordsNoClearing() {
        UUID id = s.newTask();
        s.close(id);
        AuditRecord close = s.auditLog.forTask(id).stream()
                .filter(r -> r.action().equals("CLOSED_BY_OPERATOR")).findFirst().orElseThrow();
        assertThat(close.details()).doesNotContainKey("discrepancyCleared");
    }
}
