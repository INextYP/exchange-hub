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

    record Run(UUID id, String status, String failure, Instant startedAt, Instant finishedAt, String startedBy, int checked, int matched, List<Item> items) { }
}
