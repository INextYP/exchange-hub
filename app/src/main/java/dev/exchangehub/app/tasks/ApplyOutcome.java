package dev.exchangehub.app.tasks;

/** Decision of {@link ExternalMessages#apply}. {@code UNKNOWN_OPERATION}: no task with this operationKey (quarantine). */
public enum ApplyOutcome {
    APPLIED, DUPLICATE, STALE, IGNORED_FINAL, RECORDED_DISCREPANCY, UNKNOWN_OPERATION
}
