package dev.exchangehub.app.reconciliation;

import static org.assertj.core.api.Assertions.assertThat;

import dev.exchangehub.app.dispatch.ExternalStatuses.Operation;
import dev.exchangehub.app.dispatch.ExternalStatuses.Operation.State;
import dev.exchangehub.app.reconciliation.DiscrepancyClassifier.Action;
import dev.exchangehub.app.reconciliation.DiscrepancyClassifier.Finding;
import dev.exchangehub.app.reconciliation.DiscrepancyClassifier.Type;
import dev.exchangehub.app.tasks.ExternalVerdict;
import dev.exchangehub.app.tasks.OperationType;
import dev.exchangehub.app.tasks.ResultOutcome;
import dev.exchangehub.app.tasks.Task;
import dev.exchangehub.app.tasks.TaskState;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** Spec §8 table: which pair (our state, external state) gives which discrepancy and which actions. */
class DiscrepancyClassifierTest {

    private static Task task(TaskState s, ResultOutcome result, ExternalVerdict verdict) {
        return new Task(UUID.randomUUID(), UUID.randomUUID(), "i", UUID.randomUUID(), "h", OperationType.ISSUE_CERTIFICATE, "R", null, null,
                s, 3, false, null, false, false, false, 0, null, null, null, result, null, null, null, null, null, null,
                verdict, null, null, null, false, Instant.EPOCH, Instant.EPOCH);
    }

    private static Task task(TaskState s) {
        return task(s, null, null);
    }

    private static Operation op(State s, int executions) {
        boolean done = s != State.RECEIVED;
        return new Operation(UUID.randomUUID(), s, executions, done ? UUID.randomUUID() : null, done ? 1 : null,
                done ? (s == State.COMPLETED ? ResultOutcome.SUCCEEDED : ResultOutcome.FAILED) : null, null, null);
    }

    private static void expect(List<Finding> f, Type type, Action... actions) {
        assertThat(f).hasSize(1);
        assertThat(f.getFirst().type()).isEqualTo(type);
        assertThat(f.getFirst().suggested()).containsExactly(actions);
    }

    @Test
    void agreeingSidesProduceNothing() {
        assertThat(DiscrepancyClassifier.classify(task(TaskState.ACCEPTED), op(State.RECEIVED, 0))).isEmpty();
        assertThat(DiscrepancyClassifier.classify(task(TaskState.COMPLETED, ResultOutcome.SUCCEEDED, null), op(State.COMPLETED, 1))).isEmpty();
        assertThat(DiscrepancyClassifier.classify(task(TaskState.REJECTED, ResultOutcome.FAILED, null), op(State.FAILED, 1))).isEmpty();
        assertThat(DiscrepancyClassifier.classify(task(TaskState.PENDING_DISPATCH), null)).isEmpty();
        assertThat(DiscrepancyClassifier.classify(task(TaskState.REJECTED), null)).as("refused at submission").isEmpty();
    }

    @Test
    void forgottenByExternalSystem() {
        expect(DiscrepancyClassifier.classify(task(TaskState.ACCEPTED), null), Type.MISSING_EXTERNALLY, Action.RETRY_SEND);
        expect(DiscrepancyClassifier.classify(task(TaskState.COMPLETED, ResultOutcome.SUCCEEDED, null), null), Type.MISSING_EXTERNALLY, Action.ACKNOWLEDGE);
    }

    @Test
    void resultOrAcceptanceNotReceived() {
        expect(DiscrepancyClassifier.classify(task(TaskState.ACCEPTED), op(State.COMPLETED, 1)), Type.RESULT_NOT_RECEIVED, Action.APPLY_EXTERNAL_STATE);
        expect(DiscrepancyClassifier.classify(task(TaskState.OUTCOME_UNKNOWN), op(State.FAILED, 1)), Type.RESULT_NOT_RECEIVED, Action.APPLY_EXTERNAL_STATE);
        expect(DiscrepancyClassifier.classify(task(TaskState.PENDING_DISPATCH), op(State.RECEIVED, 0)), Type.ACCEPTANCE_NOT_RECORDED, Action.APPLY_EXTERNAL_STATE);
    }

    @Test
    void closedByHandButExecuted() {
        expect(DiscrepancyClassifier.classify(task(TaskState.CLOSED_MANUALLY, null, ExternalVerdict.UNKNOWN), op(State.COMPLETED, 1)),
                Type.CLOSED_BUT_EXECUTED, Action.APPLY_EXTERNAL_STATE);
        expect(DiscrepancyClassifier.classify(task(TaskState.CLOSED_MANUALLY, null, ExternalVerdict.RESULT_RECEIVED), op(State.COMPLETED, 1)),
                Type.CLOSED_BUT_EXECUTED, Action.OPEN_DISCREPANCY_RESOLUTION);
        assertThat(DiscrepancyClassifier.classify(task(TaskState.CLOSED_MANUALLY, null, ExternalVerdict.UNKNOWN), null)).isEmpty();
    }

    @Test
    void contradictingOutcomesAndDoubleExecution() {
        expect(DiscrepancyClassifier.classify(task(TaskState.COMPLETED, ResultOutcome.SUCCEEDED, null), op(State.FAILED, 1)), Type.OUTCOME_MISMATCH, Action.ACKNOWLEDGE);
        expect(DiscrepancyClassifier.classify(task(TaskState.REJECTED, ResultOutcome.FAILED, null), op(State.COMPLETED, 1)), Type.OUTCOME_MISMATCH, Action.ACKNOWLEDGE);
        expect(DiscrepancyClassifier.classify(task(TaskState.COMPLETED, ResultOutcome.SUCCEEDED, null), op(State.COMPLETED, 2)), Type.MULTIPLE_EXECUTIONS, Action.ACKNOWLEDGE);
    }

    private static List<Type> types(List<Finding> f) {
        return f.stream().map(Finding::type).toList();
    }

    @Test
    void aDoubleExecutionDoesNotHideTheOtherFinding() {
        List<Finding> f = DiscrepancyClassifier.classify(task(TaskState.ACCEPTED), op(State.COMPLETED, 2));
        assertThat(types(f)).containsExactlyInAnyOrder(Type.RESULT_NOT_RECEIVED, Type.MULTIPLE_EXECUTIONS);
        assertThat(f).filteredOn(x -> x.type() == Type.MULTIPLE_EXECUTIONS).singleElement()
                .satisfies(x -> assertThat(x.suggested()).as("T19 is impossible on a task that is not final").isEmpty());
        assertThat(types(DiscrepancyClassifier.classify(task(TaskState.COMPLETED, ResultOutcome.SUCCEEDED, null), op(State.FAILED, 2))))
                .containsExactlyInAnyOrder(Type.OUTCOME_MISMATCH, Type.MULTIPLE_EXECUTIONS);
    }

    @Test
    void rejectedAtSubmissionMatchesOnlyAnAbsentExternalOperation() {
        Task refused = task(TaskState.REJECTED);
        assertThat(DiscrepancyClassifier.classify(refused, null)).isEmpty();
        expect(DiscrepancyClassifier.classify(refused, op(State.COMPLETED, 1)), Type.OUTCOME_MISMATCH, Action.ACKNOWLEDGE);
        expect(DiscrepancyClassifier.classify(refused, op(State.FAILED, 1)), Type.OUTCOME_MISMATCH, Action.ACKNOWLEDGE);
        expect(DiscrepancyClassifier.classify(refused, op(State.RECEIVED, 0)), Type.OUTCOME_MISMATCH, Action.ACKNOWLEDGE);
    }

    @Test
    void aFinalTaskAgainstAnOperationThatWasNotExecutedIsAMismatch() {
        expect(DiscrepancyClassifier.classify(task(TaskState.COMPLETED, ResultOutcome.SUCCEEDED, null), op(State.RECEIVED, 0)),
                Type.OUTCOME_MISMATCH, Action.ACKNOWLEDGE);
        expect(DiscrepancyClassifier.classify(task(TaskState.REJECTED, ResultOutcome.FAILED, null), op(State.RECEIVED, 0)),
                Type.OUTCOME_MISMATCH, Action.ACKNOWLEDGE);
    }

    @Test
    void fingerprintCoversTypeStatesAndExecutionCount() {
        String base = DiscrepancyClassifier.fingerprint("MULTIPLE_EXECUTIONS", "COMPLETED", "COMPLETED", 2);
        assertThat(DiscrepancyClassifier.fingerprint("MULTIPLE_EXECUTIONS", "COMPLETED", "COMPLETED", 3)).isNotEqualTo(base);
        assertThat(DiscrepancyClassifier.fingerprint("OUTCOME_MISMATCH", "COMPLETED", "COMPLETED", 2)).isNotEqualTo(base);
        assertThat(DiscrepancyClassifier.fingerprint("MULTIPLE_EXECUTIONS", "COMPLETED", "FAILED", 2)).isNotEqualTo(base);
    }
}
