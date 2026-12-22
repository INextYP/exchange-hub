package dev.exchangehub.app.inbound;

import dev.exchangehub.app.common.ApiException;
import dev.exchangehub.app.tasks.ApplyOutcome;
import dev.exchangehub.app.tasks.ExternalMessage;
import dev.exchangehub.app.tasks.ExternalMessages;
import dev.exchangehub.app.tasks.MessageSource;
import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

/**
 * The receiving pipeline (spec 7.5, H07, H13). Order: signature and window (no database, no parsing) → the raw message is
 * stored in its own transaction (invalid signature: straight into quarantine, answer 401, nothing else happens) →
 * parse → schema → one transaction that applies the message through {@link ExternalMessages#apply} and records the
 * decision on the raw row. Every stored message gets a 2xx except a bad signature or timestamp.
 *
 * <p>A failure after the raw save leaves the row RECEIVED (the apply transaction rolls back as a whole); the redelivery
 * or {@link InboundReprocessor} processes it again, and {@code processed_message} makes that idempotent.
 */
@Component
class InboundReceiver {

    static final String ACTOR = "system:inbound";
    private static final JsonMapper JSON = JsonMapper.builder().build();

    /** What the sender is told. */
    record Receipt(String status) { }

    private final InboundProperties props;
    private final SignatureVerifier verifier;
    private final InboundFaultInjector faults;
    private final ExternalMessages messages;
    private final JdbcClient jdbc;
    private final Clock clock;
    private final TransactionTemplate own;
    private final TransactionTemplate joined;

    InboundReceiver(InboundProperties props, SignatureVerifier verifier, InboundFaultInjector faults, ExternalMessages messages,
                    JdbcClient jdbc, Clock clock, PlatformTransactionManager tm) {
        this.props = props;
        this.verifier = verifier;
        this.faults = faults;
        this.messages = messages;
        this.jdbc = jdbc;
        this.clock = clock;
        this.own = new TransactionTemplate(tm);
        this.own.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.joined = new TransactionTemplate(tm);
    }

    private static OffsetDateTime ts(Instant i) {
        return OffsetDateTime.ofInstant(i, ZoneOffset.UTC);
    }

    Receipt receive(byte[] body, String contentType, String timestamp, String signature) {
        Instant now = clock.instant();
        Map<String, String> headers = new LinkedHashMap<>();
        putIfPresent(headers, "X-Timestamp", timestamp);
        putIfPresent(headers, "X-Signature", signature);
        putIfPresent(headers, "Content-Type", contentType);

        SignatureVerifier.Result check = verifier.verify(body, timestamp, signature, now);
        if (!check.valid()) {
            own.executeWithoutResult(s -> insert(UUID.randomUUID(), now, body, headers, "QUARANTINED", false, "INVALID_SIGNATURE", check.name()));
            throw new ApiException(HttpStatus.UNAUTHORIZED, "INVALID_SIGNATURE", "Signature or timestamp is invalid");
        }
        if (body.length > props.maxBodyBytes()) {
            own.executeWithoutResult(s -> insert(UUID.randomUUID(), now, body, headers, "QUARANTINED", true, "PAYLOAD_TOO_LARGE",
                    body.length + " bytes, stored the first " + props.maxBodyBytes()));
            return new Receipt("QUARANTINED");
        }
        UUID id = UUID.randomUUID();
        own.executeWithoutResult(s -> insert(id, now, body, headers, "RECEIVED", true, null, null));
        faults.at(InboundFaultInjector.Point.AFTER_RAW_SAVE);
        return process(id, body);
    }

    /** Parse, check and apply a stored RECEIVED row. Used by the request path and by {@link InboundReprocessor}. */
    Receipt process(UUID inboundId, byte[] body) {
        MessageParser.Result parsed = MessageParser.parse(body);
        if (parsed.parsed() == null) {
            quarantine(inboundId, parsed.reason(), parsed.detail());
            return new Receipt("QUARANTINED");
        }
        MessageParser.Parsed m = parsed.parsed();
        return joined.execute(s -> {
            ApplyOutcome outcome = messages.apply(new ExternalMessage(m.messageId(), m.operationKey(), m.sequence(), m.kind(), m.outcome(),
                    m.resultCode(), m.message(), MessageSource.CALLBACK, inboundId, ACTOR));
            if (outcome == ApplyOutcome.UNKNOWN_OPERATION) {
                jdbc.sql("""
                                update inbound_message set status = 'QUARANTINED', decision = 'QUARANTINED', quarantine_reason = 'UNKNOWN_OPERATION',
                                    quarantine_detail = 'no task with this operationKey', message_id = :mid, operation_key = :op, sequence = :seq,
                                    kind = :kind, outcome = :outcome, processed_at = :now
                                where id = :id and status = 'RECEIVED'""")
                        .param("mid", m.messageId()).param("op", m.operationKey()).param("seq", m.sequence()).param("kind", m.kind().name())
                        .param("outcome", m.outcome() == null ? null : m.outcome().name()).param("now", ts(clock.instant())).param("id", inboundId)
                        .update();
                return new Receipt("QUARANTINED");
            }
            jdbc.sql("""
                            update inbound_message set status = 'PROCESSED', decision = :decision, decision_note = :note, message_id = :mid,
                                operation_key = :op, task_id = :op, sequence = :seq, kind = :kind, outcome = :outcome, processed_at = :now
                            where id = :id and status = 'RECEIVED'""")
                    .param("decision", outcome.name()).param("note", note(outcome)).param("mid", m.messageId()).param("op", m.operationKey())
                    .param("seq", m.sequence()).param("kind", m.kind().name()).param("outcome", m.outcome() == null ? null : m.outcome().name())
                    .param("now", ts(clock.instant())).param("id", inboundId).update();
            return new Receipt(outcome.name());
        });
    }

    void quarantine(UUID inboundId, String reason, String detail) {
        own.executeWithoutResult(s -> jdbc.sql("""
                        update inbound_message set status = 'QUARANTINED', decision = :decision, quarantine_reason = :reason, quarantine_detail = :detail,
                            signature_valid = :sig, processed_at = :now where id = :id and status = 'RECEIVED'""")
                .param("decision", "INVALID_SIGNATURE".equals(reason) ? "INVALID_SIGNATURE" : "QUARANTINED").param("reason", reason)
                .param("detail", detail).param("sig", !"INVALID_SIGNATURE".equals(reason)).param("now", ts(clock.instant())).param("id", inboundId)
                .update());
    }

    static String note(ApplyOutcome outcome) {
        return switch (outcome) {
            case DUPLICATE -> "проигнорировано: дубль";
            case STALE -> "проигнорировано: устарело";
            case IGNORED_FINAL -> "проигнорировано: задание уже в конечном состоянии";
            case RECORDED_DISCREPANCY -> "результат после ручного закрытия: записано расхождение";
            default -> null;
        };
    }

    private void insert(UUID id, Instant at, byte[] body, Map<String, String> headers, String status, boolean signatureValid, String reason, String detail) {
        byte[] stored = body.length > props.maxBodyBytes() ? Arrays.copyOf(body, props.maxBodyBytes()) : body;
        boolean quarantined = "QUARANTINED".equals(status);
        jdbc.sql("""
                        insert into inbound_message (id, received_at, raw_body, content_type, headers, status, signature_valid, decision,
                            quarantine_reason, quarantine_detail, processed_at)
                        values (:id, :at, :body, :ct, cast(:headers as jsonb), :status, :sig, :decision, :reason, :detail, :processedAt)""")
                .param("id", id).param("at", ts(at)).param("body", stored).param("ct", headers.get("Content-Type"))
                .param("headers", JSON.writeValueAsString(headers)).param("status", status).param("sig", signatureValid)
                .param("decision", !quarantined ? null : "INVALID_SIGNATURE".equals(reason) ? "INVALID_SIGNATURE" : "QUARANTINED")
                .param("reason", reason).param("detail", detail).param("processedAt", quarantined ? ts(at) : null)
                .update();
    }

    private static void putIfPresent(Map<String, String> m, String k, String v) {
        if (v != null) {
            m.put(k, v);
        }
    }
}
