package dev.exchangehub.app.tasks;

import java.time.Duration;
import java.time.Instant;

/**
 * Why a task is in the operator's problem queue (spec §10.1). The SQL condition and the Java check live side by side, so the
 * filter, the list and the labels of one item cannot drift apart. {@code since} is the SQL expression of the moment the problem began.
 */
public enum ProblemKind {
    ATTENTION_REQUIRED("t.attention_required", "coalesce(t.attention_since, t.updated_at)"),
    OUTCOME_UNKNOWN("t.state = 'OUTCOME_UNKNOWN'", "t.updated_at"),
    REJECTED("t.state = 'REJECTED' and not t.rejection_ack_by_operator", "t.updated_at"),
    DISCREPANCY("t.discrepancy", "t.updated_at"),
    RESULT_OVERDUE("t.state = 'ACCEPTED' and t.accepted_at + make_interval(secs => :timeoutSecs) <= :now",
            "t.accepted_at + make_interval(secs => :timeoutSecs)"),
    CLOSED_UNVERIFIED("t.state = 'CLOSED_MANUALLY' and t.external_verdict = 'UNKNOWN'", "coalesce(t.closed_at, t.updated_at)");

    private final String condition;
    private final String since;

    ProblemKind(String condition, String since) {
        this.condition = condition;
        this.since = since;
    }

    String condition() {
        return condition;
    }

    String since() {
        return since;
    }

    public boolean matches(Task t, Instant now, Duration resultTimeout) {
        return switch (this) {
            case ATTENTION_REQUIRED -> t.attentionRequired();
            case OUTCOME_UNKNOWN -> t.state() == TaskState.OUTCOME_UNKNOWN;
            case REJECTED -> t.state() == TaskState.REJECTED && !t.rejectionAckByOperator();
            case DISCREPANCY -> t.discrepancy();
            case RESULT_OVERDUE -> t.state() == TaskState.ACCEPTED && t.acceptedAt() != null
                    && !t.acceptedAt().plus(resultTimeout).isAfter(now);
            case CLOSED_UNVERIFIED -> t.state() == TaskState.CLOSED_MANUALLY && t.externalVerdict() == ExternalVerdict.UNKNOWN;
        };
    }
}
