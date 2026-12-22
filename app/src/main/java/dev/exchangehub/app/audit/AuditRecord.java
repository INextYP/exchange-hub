package dev.exchangehub.app.audit;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

/** A stored audit row as exposed by {@code GET /api/audit} and the task card. */
public record AuditRecord(long id, Instant at, String actor, String action, UUID taskId, String fromState, String toState,
                          String reason, UUID attemptId, UUID messageId, Map<String, Object> details) { }
