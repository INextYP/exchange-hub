package dev.exchangehub.app.tasks;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.exchangehub.app.common.ApiException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationListener;

/** Spec §4.2: allowed transitions, optimistic version, audit and event in the same transaction. */
class TaskStateMachineTest {

    private TasksTestSupport s;
    private final List<TaskTransitioned> events = new ArrayList<>();

    @BeforeEach
    void setUp() {
        s = new TasksTestSupport();
        ApplicationListener<org.springframework.context.PayloadApplicationEvent<?>> listener = e -> {
            if (e.getPayload() instanceof TaskTransitioned t) {
                events.add(t);
            }
        };
        s.system.app().addApplicationListener(listener);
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
}
