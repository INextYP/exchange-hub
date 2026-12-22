package dev.exchangehub.app.tasks;

import java.time.Instant;
import java.util.UUID;

/** Parameters of one transition. Fluent and mutable by design: build it, pass it to {@link TaskStateMachine#fire}. */
public final class TransitionRequest {

    final String actor;
    Long expectedVersion;
    String reason;
    UUID attemptId;
    UUID messageId;
    Integer sequence;
    ResultOutcome resultOutcome;
    String resultCode;
    String resultMessage;
    boolean discrepancy;
    Instant attentionSince;

    private TransitionRequest(String actor) {
        this.actor = actor;
    }

    /** @param actor username or {@code system:dispatcher} / {@code system:inbound} / {@code system:reconciliation} */
    public static TransitionRequest by(String actor) {
        return new TransitionRequest(actor);
    }

    /** Reject the transition with {@code STALE_VERSION} unless the task is still at this version. */
    public TransitionRequest expectedVersion(Long v) {
        this.expectedVersion = v;
        return this;
    }

    /** Operator comment, close reason, rejection reason. Required (non-blank) for T13, T14, T15, T19, T20. */
    public TransitionRequest reason(String r) {
        this.reason = r;
        return this;
    }

    public TransitionRequest attempt(UUID id) {
        this.attemptId = id;
        return this;
    }

    public TransitionRequest message(UUID id, int sequence) {
        this.messageId = id;
        this.sequence = sequence;
        return this;
    }

    public TransitionRequest result(ResultOutcome outcome, String code, String message) {
        this.resultOutcome = outcome;
        this.resultCode = code;
        this.resultMessage = message;
        return this;
    }

    /** Also set {@code discrepancy} (T7 after {@code 409} from the external system). */
    public TransitionRequest withDiscrepancy() {
        this.discrepancy = true;
        return this;
    }

    public TransitionRequest attentionSince(Instant at) {
        this.attentionSince = at;
        return this;
    }
}
