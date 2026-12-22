package dev.exchangehub.app.reconciliation;

import dev.exchangehub.app.dispatch.ExternalStatuses.Operation;
import dev.exchangehub.app.tasks.ExternalVerdict;
import dev.exchangehub.app.tasks.Task;
import java.util.List;
import java.util.Optional;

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

    /** @param op the external operation, or null when the external system does not know the key (404) */
    static Optional<Finding> classify(Task t, Operation op) {
        if (op != null && op.executionCount() > 1) {
            return Optional.of(Finding.of(Type.MULTIPLE_EXECUTIONS, Action.ACKNOWLEDGE));
        }
        boolean executed = op != null && op.executed();
        return Optional.ofNullable(switch (t.state()) {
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
                yield op.state() == Operation.State.FAILED ? Finding.of(Type.OUTCOME_MISMATCH, Action.ACKNOWLEDGE) : null;
            }
            case REJECTED -> {
                if (t.resultOutcome() == null) {
                    yield null; // refused at submission: the external system rightly has nothing
                }
                if (op == null) {
                    yield Finding.of(Type.MISSING_EXTERNALLY, Action.ACKNOWLEDGE);
                }
                yield op.state() == Operation.State.COMPLETED ? Finding.of(Type.OUTCOME_MISMATCH, Action.ACKNOWLEDGE) : null;
            }
            case CLOSED_MANUALLY -> {
                if (!executed) {
                    yield null;
                }
                yield t.externalVerdict() == ExternalVerdict.RESULT_RECEIVED
                        ? Finding.of(Type.CLOSED_BUT_EXECUTED, Action.OPEN_DISCREPANCY_RESOLUTION)
                        : Finding.of(Type.CLOSED_BUT_EXECUTED, Action.APPLY_EXTERNAL_STATE);
            }
        });
    }

}
