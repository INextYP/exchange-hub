package dev.exchangehub.app.tasks;

public enum TaskState {
    PENDING_DISPATCH, OUTCOME_UNKNOWN, ACCEPTED, COMPLETED, REJECTED, CLOSED_MANUALLY;

    /** COMPLETED and REJECTED never roll back (D04); CLOSED_MANUALLY only leaves through discrepancy resolution (T14). */
    public boolean isFinal() {
        return this == COMPLETED || this == REJECTED;
    }
}
