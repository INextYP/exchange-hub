package dev.exchangehub.app.inbound;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** The journal of inbound messages of one task, for the operator card ({@code TaskDetails.inboundMessages}). */
@Service
public class InboundMessages {

    public record Entry(UUID id, UUID messageId, Instant receivedAt, String rawBody, boolean signatureValid, Integer sequence, String kind,
                        String outcome, String decision, String decisionNote) { }

    private final JdbcClient jdbc;

    InboundMessages(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** Messages that were decided for this task (applied, ignored, duplicate, stale), oldest first. */
    @Transactional(readOnly = true)
    public List<Entry> forTask(UUID taskId) {
        return jdbc.sql("""
                        select id, message_id, received_at, raw_body, signature_valid, sequence, kind, outcome, decision, decision_note
                        from inbound_message where task_id = :t and decision is not null order by received_at, id""")
                .param("t", taskId)
                .query((rs, i) -> new Entry(rs.getObject("id", UUID.class), rs.getObject("message_id", UUID.class),
                        rs.getObject("received_at", OffsetDateTime.class).toInstant(), new String(rs.getBytes("raw_body"), StandardCharsets.UTF_8),
                        rs.getBoolean("signature_valid"), rs.getObject("sequence", Integer.class), rs.getString("kind"), rs.getString("outcome"),
                        rs.getString("decision"), rs.getString("decision_note")))
                .list();
    }
}
