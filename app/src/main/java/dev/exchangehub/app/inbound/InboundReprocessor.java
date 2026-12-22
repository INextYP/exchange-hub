package dev.exchangehub.app.inbound;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * Re-processes inbound messages stuck in RECEIVED (crash between raw save and apply, spec 7.5). A row is due when
 * {@code coalesce(next_process_at, received_at + reprocess-after)} has passed by {@link Clock}. The signature was checked on
 * receipt (H14), so it is not checked again: a valid result is never lost to the window after a long outage.
 *
 * <p>Each row is claimed with an optimistic conditional update ({@code process_attempts = process_attempts + 1,
 * next_process_at = now + backoff ... where status = 'RECEIVED' and process_attempts = ?}, no row lock, ADR-0009): only the
 * instance whose update hits one row processes it, so two instances do not duplicate the work. A failing row is pushed back
 * with a growing backoff (capped), so it neither starves newer rows nor floods the log. Anyway {@code processed_message}
 * keeps the application itself idempotent, next to a redelivery of the same message.
 */
@Component
public class InboundReprocessor {

    private static final Logger log = LoggerFactory.getLogger(InboundReprocessor.class);
    private static final int BATCH = 50;
    private static final Duration FIRST_BACKOFF = Duration.ofSeconds(30);
    private static final Duration MAX_BACKOFF = Duration.ofMinutes(10);

    private record Stuck(UUID id, byte[] body, int attempts) { }

    private final JdbcClient jdbc;
    private final Clock clock;
    private final InboundProperties props;
    private final InboundReceiver receiver;
    private final int batch;

    @Autowired
    InboundReprocessor(JdbcClient jdbc, Clock clock, InboundProperties props, InboundReceiver receiver) {
        this(jdbc, clock, props, receiver, BATCH);
    }

    InboundReprocessor(JdbcClient jdbc, Clock clock, InboundProperties props, InboundReceiver receiver, int batch) {
        this.jdbc = jdbc;
        this.clock = clock;
        this.props = props;
        this.receiver = receiver;
        this.batch = batch;
    }

    /** 30 s, 60 s, 120 s, ... capped at 10 minutes, after the given number of failed or interrupted attempts. */
    static Duration backoff(int attempts) {
        Duration d = FIRST_BACKOFF.multipliedBy(1L << Math.min(Math.max(attempts, 0), 20));
        return d.compareTo(MAX_BACKOFF) > 0 ? MAX_BACKOFF : d;
    }

    /** @return number of messages re-processed */
    public int runOnce() {
        Instant now = clock.instant();
        OffsetDateTime at = OffsetDateTime.ofInstant(now, ZoneOffset.UTC);
        List<Stuck> rows = jdbc.sql("""
                        select id, raw_body, process_attempts from inbound_message
                        where status = 'RECEIVED' and coalesce(next_process_at, received_at + make_interval(secs => :after)) <= :now
                        order by coalesce(next_process_at, received_at + make_interval(secs => :after)), id limit :n""")
                .param("after", (double) props.reprocessAfter().toSeconds()).param("now", at).param("n", batch)
                .query((rs, i) -> new Stuck(rs.getObject("id", UUID.class), rs.getBytes("raw_body"), rs.getInt("process_attempts")))
                .list();
        int done = 0;
        for (Stuck row : rows) {
            if (!claim(row, now)) {
                continue; // another instance took it
            }
            try {
                if (!"RECEIVED".equals(receiver.process(row.id(), row.body(), row.attempts() + 1, true).status())) {
                    done++;
                }
            } catch (RuntimeException e) {
                log.warn("reprocessing of inbound message {} failed (attempt {}), it stays RECEIVED: {}", row.id(), row.attempts() + 1, e.getClass().getSimpleName());
            }
        }
        return done;
    }

    private boolean claim(Stuck row, Instant now) {
        return jdbc.sql("""
                        update inbound_message set process_attempts = process_attempts + 1, next_process_at = :next
                        where id = :id and status = 'RECEIVED' and process_attempts = :attempts""")
                .param("next", OffsetDateTime.ofInstant(now.plus(backoff(row.attempts())), ZoneOffset.UTC)).param("id", row.id())
                .param("attempts", row.attempts()).update() == 1;
    }
}
