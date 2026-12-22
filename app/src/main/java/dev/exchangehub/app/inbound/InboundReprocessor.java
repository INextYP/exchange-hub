package dev.exchangehub.app.inbound;

import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Re-processes inbound messages stuck in RECEIVED (crash between raw save and apply, spec 7.5): rows older than
 * {@code reprocess-after} by {@link Clock}. The signature window is judged against the row's {@code received_at}, not the
 * current time, so a valid result is not lost to a long outage. Safe to run next to a redelivery or a second instance:
 * {@code processed_message} makes the application idempotent and the row update only touches a row still RECEIVED.
 */
@Component
public class InboundReprocessor {

    private static final Logger log = LoggerFactory.getLogger(InboundReprocessor.class);
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final int BATCH = 50;

    private record Stuck(UUID id, Instant receivedAt, byte[] body, String headers) { }

    private final JdbcClient jdbc;
    private final Clock clock;
    private final InboundProperties props;
    private final SignatureVerifier verifier;
    private final InboundReceiver receiver;

    InboundReprocessor(JdbcClient jdbc, Clock clock, InboundProperties props, SignatureVerifier verifier, InboundReceiver receiver) {
        this.jdbc = jdbc;
        this.clock = clock;
        this.props = props;
        this.verifier = verifier;
        this.receiver = receiver;
    }

    /** @return number of messages re-processed */
    public int runOnce() {
        Instant threshold = clock.instant().minus(props.reprocessAfter());
        List<Stuck> rows = jdbc.sql("""
                        select id, received_at, raw_body, headers::text as headers from inbound_message
                        where status = 'RECEIVED' and received_at <= :threshold order by received_at, id limit :n""")
                .param("threshold", OffsetDateTime.ofInstant(threshold, ZoneOffset.UTC)).param("n", BATCH)
                .query((rs, i) -> new Stuck(rs.getObject("id", UUID.class), rs.getObject("received_at", OffsetDateTime.class).toInstant(),
                        rs.getBytes("raw_body"), rs.getString("headers")))
                .list();
        int done = 0;
        for (Stuck row : rows) {
            try {
                JsonNode h = JSON.readTree(row.headers());
                SignatureVerifier.Result check = verifier.verify(row.body(), text(h, "X-Timestamp"), text(h, "X-Signature"), row.receivedAt());
                if (!check.valid()) {
                    receiver.quarantine(row.id(), "INVALID_SIGNATURE", check.name());
                } else {
                    receiver.process(row.id(), row.body());
                }
                done++;
            } catch (RuntimeException e) {
                log.warn("reprocessing of inbound message {} failed, it stays RECEIVED", row.id(), e);
            }
        }
        return done;
    }

    private static String text(JsonNode h, String name) {
        return h.path(name).isString() ? h.path(name).asString() : null;
    }
}
