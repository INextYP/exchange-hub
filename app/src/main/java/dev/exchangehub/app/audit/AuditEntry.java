package dev.exchangehub.app.audit;

import java.util.Map;
import java.util.UUID;

/** One audit record to be written in the caller's transaction (spec §9). Immutable; use the {@code with*} methods. */
public record AuditEntry(String actor, String action, UUID taskId, String fromState, String toState, String reason,
                         UUID attemptId, UUID messageId, Map<String, Object> details) {

    public static AuditEntry of(String actor, String action) {
        return new AuditEntry(actor, action, null, null, null, null, null, null, null);
    }

    public AuditEntry withTask(UUID taskId) {
        return new AuditEntry(actor, action, taskId, fromState, toState, reason, attemptId, messageId, details);
    }

    public AuditEntry withStates(String from, String to) {
        return new AuditEntry(actor, action, taskId, from, to, reason, attemptId, messageId, details);
    }

    public AuditEntry withReason(String reason) {
        return new AuditEntry(actor, action, taskId, fromState, toState, reason, attemptId, messageId, details);
    }

    public AuditEntry withAttempt(UUID attemptId) {
        return new AuditEntry(actor, action, taskId, fromState, toState, reason, attemptId, messageId, details);
    }

    public AuditEntry withMessage(UUID messageId) {
        return new AuditEntry(actor, action, taskId, fromState, toState, reason, attemptId, messageId, details);
    }

    public AuditEntry withDetails(Map<String, Object> details) {
        return new AuditEntry(actor, action, taskId, fromState, toState, reason, attemptId, messageId, details);
    }
}
