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
        assertThat(decide(COMPLETED, 2, 3, RESULT, FAILED)).isEqualTo(new Decision(IGNORED_FINAL, TaskTransition.RESULT_CONFLICTS_WITH_FINAL));
        assertThat(decide(REJECTED, 2, 3, RESULT, SUCCEEDED)).isEqualTo(new Decision(IGNORED_FINAL, TaskTransition.RESULT_CONFLICTS_WITH_FINAL));
        assertThat(decide(REJECTED, 2, 3, RESULT, FAILED)).isEqualTo(new Decision(IGNORED_FINAL, TaskTransition.SEQUENCE_RECORDED));
        assertThat(decide(COMPLETED, 2, 3, PROGRESS, null)).isEqualTo(new Decision(IGNORED_FINAL, TaskTransition.SEQUENCE_RECORDED));
    }

    @Test
    void afterManualCloseResultIsADiscrepancyAndProgressIsHistoryOnly() {
        assertThat(decide(CLOSED_MANUALLY, null, 2, RESULT, SUCCEEDED)).isEqualTo(new Decision(RECORDED_DISCREPANCY, TaskTransition.RESULT_AFTER_CLOSE));
        assertThat(decide(CLOSED_MANUALLY, null, 1, PROGRESS, null)).isEqualTo(new Decision(APPLIED, TaskTransition.PROGRESS_AFTER_CLOSE));
    }

    /**
     * Review PR3 #5012572038: the policy and the table of allowed source states must agree, otherwise the state machine
     * would throw inside the callers' transaction. Every state x kind x outcome x sequence position is covered.
     */
    @Test
    void everyDecisionIsAllowedFromTheStateItWasMadeFor() {
        Integer[] lastSequences = {null, 0, 5};
        int[] sequences = {1, 5, 6};
        int checked = 0;
        for (TaskState state : TaskState.values()) {
            for (Integer last : lastSequences) {
                for (int seq : sequences) {
                    for (MessageKind kind : MessageKind.values()) {
                        for (ResultOutcome outcome : kind == RESULT ? new ResultOutcome[] {SUCCEEDED, FAILED} : new ResultOutcome[] {null}) {
                            Decision d = decide(state, last, seq, kind, outcome);
                            checked++;
                            if (d.transition() == null) {
                                assertThat(d.outcome()).isEqualTo(STALE);
                                continue;
                            }
                            assertThat(d.transition().allowedFrom())
                                    .as("%s / last=%s / seq=%d / %s %s -> %s", state, last, seq, kind, outcome, d.transition())
                                    .contains(state);
                            assertThat(d.transition().messageDriven()).as("%s must be message-driven", d.transition()).isTrue();
                        }
                    }
                }
            }
        }
        assertThat(checked).isEqualTo(TaskState.values().length * lastSequences.length * sequences.length * 3);
    }

    @Test
    void everyMessageDrivenTransitionIsReachableFromSomeDecision() {
        java.util.Set<TaskTransition> reached = java.util.EnumSet.noneOf(TaskTransition.class);
        for (TaskState state : TaskState.values()) {
            for (MessageKind kind : MessageKind.values()) {
                for (ResultOutcome outcome : kind == RESULT ? new ResultOutcome[] {SUCCEEDED, FAILED} : new ResultOutcome[] {null}) {
                    Decision d = decide(state, null, 1, kind, outcome);
                    if (d.transition() != null) {
                        reached.add(d.transition());
                    }
                }
            }
        }
        for (TaskTransition t : TaskTransition.values()) {
            if (t.messageDriven()) {
                assertThat(reached).as("%s", t).contains(t);
            }
        }
    }
}
