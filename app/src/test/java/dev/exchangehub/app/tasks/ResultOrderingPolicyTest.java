package dev.exchangehub.app.tasks;

import static dev.exchangehub.app.tasks.ApplyOutcome.APPLIED;
import static dev.exchangehub.app.tasks.ApplyOutcome.IGNORED_FINAL;
import static dev.exchangehub.app.tasks.ApplyOutcome.RECORDED_DISCREPANCY;
import static dev.exchangehub.app.tasks.ApplyOutcome.STALE;
import static dev.exchangehub.app.tasks.MessageKind.PROGRESS;
import static dev.exchangehub.app.tasks.MessageKind.RESULT;
import static dev.exchangehub.app.tasks.ResultOutcome.FAILED;
import static dev.exchangehub.app.tasks.ResultOutcome.SUCCEEDED;
import static dev.exchangehub.app.tasks.TaskState.ACCEPTED;
import static dev.exchangehub.app.tasks.TaskState.CLOSED_MANUALLY;
import static dev.exchangehub.app.tasks.TaskState.COMPLETED;
import static dev.exchangehub.app.tasks.TaskState.OUTCOME_UNKNOWN;
import static dev.exchangehub.app.tasks.TaskState.PENDING_DISPATCH;
import static dev.exchangehub.app.tasks.TaskState.REJECTED;
import static org.assertj.core.api.Assertions.assertThat;

import dev.exchangehub.app.tasks.internal.ResultOrderingPolicy;
import dev.exchangehub.app.tasks.internal.ResultOrderingPolicy.Decision;
import org.junit.jupiter.api.Test;

/** ADR-0003: the ordering rule is a pure function. */
class ResultOrderingPolicyTest {

    private static Decision decide(TaskState s, Integer last, int seq, MessageKind k, ResultOutcome o) {
        return ResultOrderingPolicy.decide(s, last, seq, k, o);
    }

    @Test
    void sequenceNotNewerThanLastIsStaleWhateverTheState() {
        for (TaskState s : TaskState.values()) {
            assertThat(decide(s, 2, 2, RESULT, SUCCEEDED).outcome()).isEqualTo(STALE);
            assertThat(decide(s, 2, 1, PROGRESS, null).outcome()).isEqualTo(STALE);
            assertThat(decide(s, 2, 1, PROGRESS, null).transition()).isNull();
        }
    }

    @Test
    void progressMovesDispatchStatesToAcceptedAndAcceptedStays() {
        assertThat(decide(PENDING_DISPATCH, null, 1, PROGRESS, null).transition()).isEqualTo(TaskTransition.PROGRESS_ACCEPTED);
        assertThat(decide(OUTCOME_UNKNOWN, null, 1, PROGRESS, null).transition()).isEqualTo(TaskTransition.PROGRESS_ACCEPTED);
        assertThat(decide(ACCEPTED, 1, 2, PROGRESS, null).transition()).isEqualTo(TaskTransition.PROGRESS_REPEATED);
    }

    @Test
    void resultMapsToCompletedOrRejected() {
        for (TaskState s : new TaskState[] {PENDING_DISPATCH, OUTCOME_UNKNOWN, ACCEPTED}) {
            assertThat(decide(s, null, 2, RESULT, SUCCEEDED)).isEqualTo(new Decision(APPLIED, TaskTransition.RESULT_SUCCEEDED));
            assertThat(decide(s, null, 2, RESULT, FAILED)).isEqualTo(new Decision(APPLIED, TaskTransition.RESULT_FAILED));
        }
    }

    @Test
    void finalStateIsNeverRolledBackAndOnlyADifferentOutcomeFlagsADiscrepancy() {
        assertThat(decide(COMPLETED, 2, 3, RESULT, SUCCEEDED)).isEqualTo(new Decision(IGNORED_FINAL, TaskTransition.SEQUENCE_RECORDED));
        assertThat(decide(COMPLETED, 2, 3, RESULT, FAILED)).isEqualTo(new Decision(IGNORED_FINAL, TaskTransition.DISCREPANCY_FLAGGED));
        assertThat(decide(REJECTED, 2, 3, RESULT, SUCCEEDED)).isEqualTo(new Decision(IGNORED_FINAL, TaskTransition.DISCREPANCY_FLAGGED));
        assertThat(decide(REJECTED, 2, 3, RESULT, FAILED)).isEqualTo(new Decision(IGNORED_FINAL, TaskTransition.SEQUENCE_RECORDED));
        assertThat(decide(COMPLETED, 2, 3, PROGRESS, null)).isEqualTo(new Decision(IGNORED_FINAL, TaskTransition.SEQUENCE_RECORDED));
    }

    @Test
    void afterManualCloseResultIsADiscrepancyAndProgressIsHistoryOnly() {
        assertThat(decide(CLOSED_MANUALLY, null, 2, RESULT, SUCCEEDED)).isEqualTo(new Decision(RECORDED_DISCREPANCY, TaskTransition.RESULT_AFTER_CLOSE));
        assertThat(decide(CLOSED_MANUALLY, null, 1, PROGRESS, null)).isEqualTo(new Decision(APPLIED, TaskTransition.PROGRESS_AFTER_CLOSE));
    }
}
