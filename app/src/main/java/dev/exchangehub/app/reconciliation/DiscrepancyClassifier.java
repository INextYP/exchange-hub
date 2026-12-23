package dev.exchangehub.app.reconciliation;

import dev.exchangehub.app.dispatch.ExternalStatuses.Operation;
import dev.exchangehub.app.tasks.ExternalVerdict;
import dev.exchangehub.app.tasks.Task;
import java.util.ArrayList;
import java.util.List;

/** Pure comparison of our task with the external operation (spec §8). Empty result means the two sides agree. */
final class DiscrepancyClassifier {

    enum Type { MISSING_EXTERNALLY, RESULT_NOT_RECEIVED, ACCEPTANCE_NOT_RECORDED, CLOSED_BUT_EXECUTED, OUTCOME_MISMATCH, MULTIPLE_EXECUTIONS }

    enum Action { APPLY_EXTERNAL_STATE, RETRY_SEND, OPEN_DISCREPANCY_RESOLUTION, ACKNOWLEDGE }

    record Finding(Type type, List<Action> suggested) {
        static Finding of(Type t, Action... a) {
            return new Finding(t, List.of(a));
        }
    }

    private DiscrepancyClassifier() { }

    /**
     * All findings for the task (spec §8). Each type is judged on its own, so a double execution never hides, say, a result
     * that was not received. {@code ACKNOWLEDGE} is offered only where the table offers it and T19 can follow: on COMPLETED
     * and REJECTED tasks.
     *
     * @param op the external operation, or null when the external system does not know the key (404)
     */
    static List<Finding> classify(Task t, Operation op) {
        List<Finding> out = new ArrayList<>();
        Finding base = base(t, op);
        if (base != null) {
            out.add(base);
        }
        if (op != null && op.executionCount() > 1) {
            out.add(t.state().isFinal() ? Finding.of(Type.MULTIPLE_EXECUTIONS, Action.ACKNOWLEDGE) : Finding.of(Type.MULTIPLE_EXECUTIONS));
        }
        return out;
    }

    private static Finding base(Task t, Operation op) {
        boolean executed = op != null && op.executed();
        return switch (t.state()) {
            case PENDING_DISPATCH, OUTCOME_UNKNOWN -> {
                if (op == null) {
                    yield null; // not sent yet, or sent and lost: the dispatcher's business
                }
                yield executed ? Finding.of(Type.RESULT_NOT_RECEIVED, Action.APPLY_EXTERNAL_STATE)
                        : Finding.of(Type.ACCEPTANCE_NOT_RECORDED, Action.APPLY_EXTERNAL_STATE);
            }
            case ACCEPTED -> {
                if (op == null) {
                    yield Finding.of(Type.MISSING_EXTERNALLY, Action.RETRY_SEND);
                }
                yield executed ? Finding.of(Type.RESULT_NOT_RECEIVED, Action.APPLY_EXTERNAL_STATE) : null;
            }
            case COMPLETED -> {
                if (op == null) {
                    yield Finding.of(Type.MISSING_EXTERNALLY, Action.ACKNOWLEDGE);
                }
                // we say done: the external side must say COMPLETED; FAILED and not-yet-executed RECEIVED both contradict it
                yield op.state() == Operation.State.COMPLETED ? null : Finding.of(Type.OUTCOME_MISMATCH, Action.ACKNOWLEDGE);
            }
            case REJECTED -> {
                if (t.resultOutcome() == null) {
                    // refused at submission: the external system rightly has nothing. If it has the operation after all, our
                    // "not done" contradicts its record; OUTCOME_MISMATCH is the closest type of the spec table.
                    yield op == null ? null : Finding.of(Type.OUTCOME_MISMATCH, Action.ACKNOWLEDGE);
                }
                if (op == null) {
                    yield Finding.of(Type.MISSING_EXTERNALLY, Action.ACKNOWLEDGE);
                }
                // we say failed: the external side must say FAILED
                yield op.state() == Operation.State.FAILED ? null : Finding.of(Type.OUTCOME_MISMATCH, Action.ACKNOWLEDGE);
            }
            case CLOSED_MANUALLY -> {
                if (!executed) {
                    yield null;
                }
                yield t.externalVerdict() == ExternalVerdict.RESULT_RECEIVED
                        ? Finding.of(Type.CLOSED_BUT_EXECUTED, Action.OPEN_DISCREPANCY_RESOLUTION)
                        : Finding.of(Type.CLOSED_BUT_EXECUTED, Action.APPLY_EXTERNAL_STATE);
            }
        };
    }

    /** The evidence of a finding. An acknowledged row hides only a finding with the same evidence on a later run. */
    static String fingerprint(String type, String ourState, String externalState, Integer externalExecutionCount) {
        return type + '|' + ourState + '|' + externalState + '|' + externalExecutionCount;
    }

}
