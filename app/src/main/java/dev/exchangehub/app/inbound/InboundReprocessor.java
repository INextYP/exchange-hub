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

/**
 * Re-processes inbound messages stuck in RECEIVED (crash between raw save and apply, spec 7.5): rows older than
 * {@code reprocess-after} by {@link Clock}. The signature was checked on receipt (H14), so it is not checked again: a valid
 * result is never lost to the window after a long outage. Safe to run next to a redelivery or a second instance:
 * {@code processed_message} makes the application idempotent and the row update only touches a row still RECEIVED.
 */
@Component
public class InboundReprocessor {

    private static final Logger log = LoggerFactory.getLogger(InboundReprocessor.class);
    private static final int BATCH = 50;

    private record Stuck(UUID id, byte[] body) { }

    private final JdbcClient jdbc;
    private final Clock clock;
    private final InboundProperties props;
    private final InboundReceiver receiver;

    InboundReprocessor(JdbcClient jdbc, Clock clock, InboundProperties props, InboundReceiver receiver) {
        this.jdbc = jdbc;
        this.clock = clock;
        this.props = props;
        this.receiver = receiver;
    }

    /** @return number of messages re-processed */
    public int runOnce() {
        Instant threshold = clock.instant().minus(props.reprocessAfter());
        List<Stuck> rows = jdbc.sql("""
                        select id, raw_body from inbound_message
                        where status = 'RECEIVED' and received_at <= :threshold order by received_at, id limit :n""")
                .param("threshold", OffsetDateTime.ofInstant(threshold, ZoneOffset.UTC)).param("n", BATCH)
                .query((rs, i) -> new Stuck(rs.getObject("id", UUID.class), rs.getBytes("raw_body")))
                .list();
        int done = 0;
        for (Stuck row : rows) {
            try {
                receiver.process(row.id(), row.body());
                done++;
            } catch (RuntimeException e) {
                log.warn("reprocessing of inbound message {} failed, it stays RECEIVED", row.id(), e);
            }
        }
        return done;
    }

}
