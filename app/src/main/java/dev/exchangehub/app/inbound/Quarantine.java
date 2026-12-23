package dev.exchangehub.app.inbound;

import dev.exchangehub.app.audit.AuditEntry;
import dev.exchangehub.app.audit.AuditLog;
import dev.exchangehub.app.common.ApiException;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/** Operator review of quarantined inbound messages (spec 7.5): list with the raw body, mark as reviewed (audited). */
@Service
public class Quarantine {

    public record Item(UUID id, Instant receivedAt, String reason, String detail, String rawBody, Map<String, String> headers,
                       boolean resolved, String resolvedBy, Instant resolvedAt, String resolutionComment) { }

    public record Page(List<Item> items, int page, int size, long totalElements) { }

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String COLUMNS = """
            id, received_at, quarantine_reason, quarantine_detail, raw_body, headers::text as headers, resolved_by, resolved_at, resolution_comment""";

    private final JdbcClient jdbc;
    private final AuditLog audit;
    private final Clock clock;
    private final InboundReceiver receiver;
    private final TransactionTemplate tx;

    Quarantine(JdbcClient jdbc, AuditLog audit, Clock clock, InboundReceiver receiver, PlatformTransactionManager tm) {
        this.jdbc = jdbc;
        this.audit = audit;
        this.clock = clock;
        this.receiver = receiver;
        this.tx = new TransactionTemplate(tm);
    }

    /** What happened to the message on this attempt: an {@code ApplyOutcome} name, {@code QUARANTINED} or {@code RECEIVED} (failed again, retried in the background). */
    public record Reprocessed(String status) { }

    @Transactional(readOnly = true)
    public Page page(boolean resolved, int page, int size) {
        String cond = "status = 'QUARANTINED' and resolved_at is " + (resolved ? "not null" : "null");
        long total = jdbc.sql("select count(*) from inbound_message where " + cond).query(Long.class).single();
        List<Item> items = jdbc.sql("select " + COLUMNS + " from inbound_message where " + cond + " order by received_at desc, id limit :n offset :o")
                .param("n", size).param("o", (long) page * size).query((rs, i) -> map(rs)).list();
        return new Page(items, page, size, total);
    }

    /** Quarantined messages nobody has reviewed yet (the counter of the problem queue). */
    @Transactional(readOnly = true)
    public long openCount() {
        return jdbc.sql("select count(*) from inbound_message where status = 'QUARANTINED' and resolved_at is null").query(Long.class).single();
    }

    private static void requireComment(String comment) {
        if (comment == null || comment.strip().length() < 5 || comment.length() > 500) {
            throw new ApiException(org.springframework.http.HttpStatus.UNPROCESSABLE_ENTITY, "VALIDATION_FAILED", "Validation failed",
                    List.of(new ApiException.FieldError("comment", "must be 5 to 500 characters")));
        }
    }

    /**
     * H16: a result stuck in {@code PROCESSING_FAILED} is processed again after the defect was fixed. The raw message goes back
     * to RECEIVED and is claimed in the same update, the way the background reprocessor claims a row: attempt 1 counted and
     * {@code next_process_at} a backoff ahead, so the reprocessor cannot take it while the operator's processing runs. The audit
     * entry is written in the same transaction; then the message is processed at once through the usual path ({@code ExternalMessages.apply}: dedup by messageId, order by sequence). That runs
     * outside the first transaction, so a failing apply cannot roll the reset and the audit back. If it fails again the message
     * stays RECEIVED, is retried in the background and returns to quarantine after the attempt limit.
     *
     * @throws ApiException 422 (comment), 404, 409 {@code REPROCESS_NOT_ALLOWED} (not PROCESSING_FAILED, or not in quarantine),
     *                      409 {@code ALREADY_RESOLVED}
     */
    public Reprocessed reprocess(UUID id, String actor, String comment) {
        requireComment(comment);
        byte[] body = tx.execute(s -> {
            Instant now = clock.instant();
            var reset = jdbc.sql("""
                            update inbound_message set status = 'RECEIVED', process_attempts = 1, next_process_at = :lease, decision = null,
                                processed_at = null, quarantine_reason = null, quarantine_detail = null
                            where id = :id and status = 'QUARANTINED' and quarantine_reason = 'PROCESSING_FAILED' and resolved_at is null
                            returning raw_body""")
                    .param("id", id).param("lease", OffsetDateTime.ofInstant(now.plus(InboundReprocessor.backoff(1)), ZoneOffset.UTC))
                    .query((rs, i) -> rs.getBytes("raw_body")).optional();
            if (reset.isEmpty()) {
                Item item = jdbc.sql("select " + COLUMNS + " from inbound_message where id = :id and status = 'QUARANTINED'").param("id", id)
                        .query((rs, i) -> map(rs)).optional().orElse(null);
                boolean exists = item != null || jdbc.sql("select count(*) from inbound_message where id = :id").param("id", id).query(Long.class).single() > 0;
                if (!exists) {
                    throw ApiException.notFound("Quarantined message not found");
                }
                if (item != null && item.resolved()) {
                    throw ApiException.conflict("ALREADY_RESOLVED", "Already reviewed");
                }
                throw ApiException.conflict("REPROCESS_NOT_ALLOWED", "Only an unresolved PROCESSING_FAILED message can be processed again");
            }
            Map<String, Object> details = new LinkedHashMap<>();
            details.put("inboundId", id);
            details.put("reason", "PROCESSING_FAILED");
            audit.record(AuditEntry.of(actor, "QUARANTINE_REPROCESSED").withReason(comment.strip()).withDetails(details));
            return reset.get();
        });
        return new Reprocessed(receiver.process(id, body, 1, true).status());
    }

    @Transactional
    public Item resolve(UUID id, String actor, String comment) {
        requireComment(comment);
        Item item = jdbc.sql("select " + COLUMNS + " from inbound_message where id = :id and status = 'QUARANTINED'").param("id", id)
                .query((rs, i) -> map(rs)).optional().orElseThrow(() -> ApiException.notFound("Quarantined message not found"));
        Instant now = clock.instant();
        int n = jdbc.sql("update inbound_message set resolved_by = :by, resolved_at = :at, resolution_comment = :c where id = :id and resolved_at is null")
                .param("by", actor).param("at", OffsetDateTime.ofInstant(now, ZoneOffset.UTC)).param("c", comment.strip()).param("id", id).update();
        if (n == 0) {
            throw ApiException.conflict("ALREADY_RESOLVED", "Already reviewed");
        }
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("inboundId", id);
        details.put("reason", item.reason());
        audit.record(AuditEntry.of(actor, "QUARANTINE_RESOLVED").withReason(comment.strip()).withDetails(details));
        return new Item(item.id(), item.receivedAt(), item.reason(), item.detail(), item.rawBody(), item.headers(), true, actor, now, comment.strip());
    }

    private static Item map(java.sql.ResultSet rs) throws java.sql.SQLException {
        Map<String, String> headers = JSON.readValue(rs.getString("headers"), new TypeReference<Map<String, String>>() { });
        OffsetDateTime resolvedAt = rs.getObject("resolved_at", OffsetDateTime.class);
        return new Item(rs.getObject("id", UUID.class), rs.getObject("received_at", OffsetDateTime.class).toInstant(), rs.getString("quarantine_reason"),
                rs.getString("quarantine_detail"), new String(rs.getBytes("raw_body"), StandardCharsets.UTF_8), headers,
                resolvedAt != null, rs.getString("resolved_by"), resolvedAt == null ? null : resolvedAt.toInstant(), rs.getString("resolution_comment"));
    }
}
