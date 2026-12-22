package dev.exchangehub.app.tasks;

import static dev.exchangehub.app.tasks.TaskState.ACCEPTED;
import static dev.exchangehub.app.tasks.TaskState.CLOSED_MANUALLY;
import static dev.exchangehub.app.tasks.TaskState.COMPLETED;
import static dev.exchangehub.app.tasks.TaskState.OUTCOME_UNKNOWN;
import static dev.exchangehub.app.tasks.TaskState.PENDING_DISPATCH;
import static dev.exchangehub.app.tasks.TaskState.REJECTED;

import java.util.EnumSet;
import java.util.Set;

/**
 * Every way a task row can change (spec §4.2). The table of allowed source states lives here; the effects live in
 * {@link TaskStateMachine}, the only class that writes the state. {@code to == null} means "the state is not changed"
 * (T14 computes its target from the stored external result).
 */
public enum TaskTransition {
    CREATED("T1", null, null, true),
    SUBMIT_ACCEPTED("T2", EnumSet.of(PENDING_DISPATCH), ACCEPTED, true),
    OUTCOME_BECAME_UNKNOWN("T4", EnumSet.of(PENDING_DISPATCH), OUTCOME_UNKNOWN, true),
    STATUS_NOT_FOUND_RESUBMIT("T5", EnumSet.of(OUTCOME_UNKNOWN), PENDING_DISPATCH, true),
    ACCEPTANCE_CONFIRMED("T6", EnumSet.of(OUTCOME_UNKNOWN, PENDING_DISPATCH), ACCEPTED, true),
    SUBMIT_REJECTED("T7", EnumSet.of(PENDING_DISPATCH), REJECTED, true),
    RESULT_SUCCEEDED("T8", EnumSet.of(PENDING_DISPATCH, OUTCOME_UNKNOWN, ACCEPTED), COMPLETED, true),
    RESULT_FAILED("T9", EnumSet.of(PENDING_DISPATCH, OUTCOME_UNKNOWN, ACCEPTED), REJECTED, true),
    PROGRESS_ACCEPTED("T10", EnumSet.of(PENDING_DISPATCH, OUTCOME_UNKNOWN), ACCEPTED, true),
    PROGRESS_REPEATED("T10a", EnumSet.of(ACCEPTED), ACCEPTED, false),
    RESULT_AFTER_CLOSE("T11", EnumSet.of(CLOSED_MANUALLY), CLOSED_MANUALLY, true),
    PROGRESS_AFTER_CLOSE("T11a", EnumSet.of(CLOSED_MANUALLY), CLOSED_MANUALLY, false),
    MANUAL_RETRY("T12", EnumSet.of(PENDING_DISPATCH, OUTCOME_UNKNOWN, ACCEPTED), null, true),
    CLOSED_BY_OPERATOR("T13", EnumSet.of(PENDING_DISPATCH, OUTCOME_UNKNOWN, ACCEPTED), CLOSED_MANUALLY, true),
    EXTERNAL_RESULT_ACCEPTED("T14", EnumSet.of(CLOSED_MANUALLY), null, true),
    KEPT_CLOSED("T15", EnumSet.of(CLOSED_MANUALLY), CLOSED_MANUALLY, true),
    EXTERNAL_FORGOT_OPERATION("T17", EnumSet.of(ACCEPTED), PENDING_DISPATCH, true),
    CLOSE_CONFIRMED_NOT_FOUND("T17a", EnumSet.of(CLOSED_MANUALLY), CLOSED_MANUALLY, true),
    REJECTION_ACKNOWLEDGED_BY_INITIATOR("T18", EnumSet.of(REJECTED), REJECTED, true),
    DISCREPANCY_RESOLVED("T19", EnumSet.of(COMPLETED, REJECTED), null, true),
    REJECTION_ACKNOWLEDGED_BY_OPERATOR("T20", EnumSet.of(REJECTED), REJECTED, true),
    /** A RESULT message that contradicts a final state: the task keeps its state, the result is stored, the flag is set. */
    RESULT_CONFLICTS_WITH_FINAL("—", EnumSet.of(COMPLETED, REJECTED), null, true),
    /** A reconciliation finding on a final task (no external result involved). */
    DISCREPANCY_FLAGGED("—", EnumSet.of(COMPLETED, REJECTED), null, true),
    /** Problem lasts longer than {@code attentionAfter} (spec §4.1 flags). */
    ATTENTION_RAISED("—", EnumSet.of(PENDING_DISPATCH, OUTCOME_UNKNOWN, ACCEPTED), null, true),
    /** A message that changes nothing but {@code last_sequence} (ignored for a final task). */
    SEQUENCE_RECORDED("—", EnumSet.allOf(TaskState.class), null, false);

    private final String specId;
    private final Set<TaskState> from;
    private final TaskState to;
    private final boolean bumpsVersion;

    TaskTransition(String specId, Set<TaskState> from, TaskState to, boolean bumpsVersion) {
        this.specId = specId;
        this.from = from;
        this.to = to;
        this.bumpsVersion = bumpsVersion;
    }

    /**
     * Transitions caused by an external message. They are fired only by {@link ExternalMessages}, which adds the
     * {@code processed_message} key and the sequence rule (ADR-0001, H06); the public {@code fire} refuses them.
     */
    public boolean messageDriven() {
        return switch (this) {
            case RESULT_SUCCEEDED, RESULT_FAILED, RESULT_AFTER_CLOSE, RESULT_CONFLICTS_WITH_FINAL,
                 PROGRESS_ACCEPTED, PROGRESS_REPEATED, PROGRESS_AFTER_CLOSE, SEQUENCE_RECORDED -> true;
            default -> false;
        };
    }

    public String specId() {
        return specId;
    }

    public Set<TaskState> allowedFrom() {
        return from;
    }

    public TaskState fixedTarget() {
        return to;
    }

    public boolean bumpsVersion() {
        return bumpsVersion;
    }
}
