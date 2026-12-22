package dev.exchangehub.app.tasks.internal;

import dev.exchangehub.app.tasks.ApplyOutcome;
import dev.exchangehub.app.tasks.MessageKind;
import dev.exchangehub.app.tasks.ResultOutcome;
import dev.exchangehub.app.tasks.TaskState;
import dev.exchangehub.app.tasks.TaskTransition;

/**
 * Pure function: how an external message affects a task (ADR-0003, spec §7.5 step 5). Duplicate detection by
 * {@code messageId} comes before this and is done against {@code processed_message}.
 */
public final class ResultOrderingPolicy {

    /** {@code transition} is null when nothing may be written (STALE). */
    public record Decision(ApplyOutcome outcome, TaskTransition transition) { }

    private ResultOrderingPolicy() { }

    public static Decision decide(TaskState state, Integer lastSequence, int sequence, MessageKind kind, ResultOutcome outcome) {
        if (lastSequence != null && sequence <= lastSequence) {
            return new Decision(ApplyOutcome.STALE, null);
        }
        if (state.isFinal()) {
            ResultOutcome current = state == TaskState.COMPLETED ? ResultOutcome.SUCCEEDED : ResultOutcome.FAILED;
            boolean differs = kind == MessageKind.RESULT && outcome != current;
            return new Decision(ApplyOutcome.IGNORED_FINAL, differs ? TaskTransition.RESULT_CONFLICTS_WITH_FINAL : TaskTransition.SEQUENCE_RECORDED);
        }
        if (state == TaskState.CLOSED_MANUALLY) {
            return kind == MessageKind.RESULT
                    ? new Decision(ApplyOutcome.RECORDED_DISCREPANCY, TaskTransition.RESULT_AFTER_CLOSE)
                    : new Decision(ApplyOutcome.APPLIED, TaskTransition.PROGRESS_AFTER_CLOSE);
        }
        if (kind == MessageKind.PROGRESS) {
            return new Decision(ApplyOutcome.APPLIED,
                    state == TaskState.ACCEPTED ? TaskTransition.PROGRESS_REPEATED : TaskTransition.PROGRESS_ACCEPTED);
        }
        return new Decision(ApplyOutcome.APPLIED,
                outcome == ResultOutcome.SUCCEEDED ? TaskTransition.RESULT_SUCCEEDED : TaskTransition.RESULT_FAILED);
    }
}
