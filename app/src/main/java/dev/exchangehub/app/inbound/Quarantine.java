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
import org.springframework.transaction.annotation.Transactional;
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

    Quarantine(JdbcClient jdbc, AuditLog audit, Clock clock) {
        this.jdbc = jdbc;
        this.audit = audit;
        this.clock = clock;
    }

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

    @Transactional
    public Item resolve(UUID id, String actor, String comment) {
        if (comment == null || comment.strip().length() < 5 || comment.length() > 500) {
            throw new ApiException(org.springframework.http.HttpStatus.UNPROCESSABLE_ENTITY, "VALIDATION_FAILED", "Validation failed",
                    List.of(new ApiException.FieldError("comment", "must be 5 to 500 characters")));
        }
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
