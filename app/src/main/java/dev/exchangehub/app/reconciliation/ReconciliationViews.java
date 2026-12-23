package dev.exchangehub.app.reconciliation;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** JSON of {@code ReconciliationRun} and {@code ReconciliationItem} (contract). */
final class ReconciliationViews {

    private ReconciliationViews() { }

    record Item(UUID id, UUID taskId, String type, String ourState, String externalState, long taskVersion,
                Integer externalExecutionCount, List<String> suggestedActions, String resolvedAction, String resolvedBy,
                Instant resolvedAt) { }

    /** A run newer than the last completed one that did not complete (contract {@code ReconciliationAttempt}). */
    record Attempt(UUID id, String status, Instant startedAt, Instant finishedAt, String startedBy, String failure) { }

    /** Contract {@code ReconciliationState}: the screen is the last completed run, the attempt is shown beside it. */
    record State(Run lastCompleted, Attempt currentAttempt) { }

    record Run(UUID id, String status, String failure, Instant startedAt, Instant finishedAt, String startedBy, int checked, int matched, List<Item> items) { }
}
