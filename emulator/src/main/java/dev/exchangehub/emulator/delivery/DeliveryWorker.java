package dev.exchangehub.emulator.delivery;

import dev.exchangehub.emulator.common.EmulatorProperties;
import dev.exchangehub.emulator.common.Sql;
import dev.exchangehub.emulator.faults.Counter;
import dev.exchangehub.emulator.faults.FaultService;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.InvalidKeyException;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Optional;
import java.util.UUID;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Delivers due outbound messages (PROGRESS / RESULT / garbage) to the configured callback URL (spec 6.2).
 *
 * <p>Delivery is at-least-once and the HTTP call happens outside any database transaction: a short transaction
 * claims the message ({@code FOR UPDATE SKIP LOCKED}) and pushes its due time forward by the lease, the call is made,
 * a second short transaction records the outcome. An attempt in flight when the process dies stays PENDING and is
 * retried after the lease (the receiver deduplicates by {@code messageId}).
 *
 * <p>Every attempt is signed anew with the current Clock time. 2xx finishes the message; 401 and other permanent 4xx
 * stop it; 5xx, 408, 429 and connection errors reschedule it with pause {@code min(cap, base * 2^(n-1))}, no jitter.
 * Called by the scheduler in production and directly by tests.
 */
@Component
public class DeliveryWorker {

    private static final Logger log = LoggerFactory.getLogger(DeliveryWorker.class);

    private record Claimed(boolean garbage, UUID id, UUID messageId, String body, String kind, int attempts, Instant at) { }

    /** HTTP status (or -1) and, for connection problems, the exception text. */
    private record Sent(int status, String error) {
        boolean ok() {
            return status >= 200 && status < 300;
        }
    }

    private final JdbcClient jdbc;
    private final TransactionTemplate tx;
    private final Clock clock;
    private final EmulatorProperties props;
    private final FaultService faults;
    private final HttpClient http;

    public DeliveryWorker(JdbcClient jdbc, PlatformTransactionManager tm, Clock clock, EmulatorProperties props,
            FaultService faults) {
        this.jdbc = jdbc;
        this.tx = new TransactionTemplate(tm);
        this.clock = clock;
        this.props = props;
        this.faults = faults;
        this.http = HttpClient.newBuilder().connectTimeout(props.deliveryTimeout()).build();
    }

    /** @return number of delivery attempts made in this pass */
    public int runOnce() {
        int n = 0;
        Claimed c;
        while ((c = tx.execute(s -> claim())) != null) {
            deliver(c);
            n++;
        }
        return n;
    }

    private Claimed claim() {
        Instant now = clock.instant();
        Optional<Claimed> c = jdbc.sql("""
                select id, message_id, body, kind, attempts from outbound_messages
                where state = 'PENDING' and due_at <= ?
                order by due_at, sequence limit 1 for update skip locked""")
                .param(Sql.ts(now))
                .query((rs, i) -> new Claimed(false, rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                        rs.getString(3), rs.getString(4), rs.getInt(5), now))
                .optional();
        if (c.isEmpty()) {
            c = jdbc.sql("""
                    select id, body, attempts from garbage_messages
                    where state = 'PENDING' and due_at <= ? order by due_at limit 1 for update skip locked""")
                    .param(Sql.ts(now))
                    .query((rs, i) -> new Claimed(true, rs.getObject(1, UUID.class), rs.getObject(1, UUID.class),
                            rs.getString(2), "GARBAGE", rs.getInt(3), now))
                    .optional();
        }
        c.ifPresent(m -> jdbc.sql("update " + table(m) + " set due_at = ? where id = ?")
                .param(Sql.ts(now.plus(props.deliveryLease()))).param(m.id()).update());
        return c.orElse(null);
    }

    private void deliver(Claimed m) {
        Sent sent = post(m.body());
        if (sent.ok() && "RESULT".equals(m.kind()) && faults.consume(Counter.DUPLICATE_DELIVERY)) {
            Sent again = post(m.body()); // same message, same messageId, freshly signed
            if (!again.ok()) {
                log.warn("duplicate delivery of RESULT message {} failed: {}", m.messageId(), describe(again));
            }
        }
        tx.executeWithoutResult(s -> record(m, sent));
    }

    private void record(Claimed m, Sent sent) {
        int attempts = m.attempts() + 1;
        String table = table(m);
        if (sent.ok()) {
            finish(m, table, "DELIVERED", attempts, null);
        } else if (sent.status() >= 400 && sent.status() < 500 && sent.status() != 408 && sent.status() != 429) {
            log.warn("receiver answered {} to {} message {} (attempt {}): delivery stopped", sent.status(), m.kind(),
                    m.messageId(), attempts);
            finish(m, table, "REJECTED", attempts, "HTTP " + sent.status());
        } else {
            Instant next = m.at().plus(backoff(attempts));
            log.warn("delivery of {} message {} failed (attempt {}): {}; next attempt at {}", m.kind(), m.messageId(),
                    attempts, describe(sent), next);
            jdbc.sql("update " + table + " set attempts = ?, due_at = ?" + (m.garbage() ? "" : ", last_error = ?")
                    + " where id = ? and state = 'PENDING'")
                    .params(m.garbage() ? java.util.List.of(attempts, Sql.ts(next), m.id())
                            : java.util.List.of(attempts, Sql.ts(next), describe(sent), m.id()))
                    .update();
        }
    }

    private void finish(Claimed m, String table, String state, int attempts, String error) {
        if (m.garbage()) {
            jdbc.sql("update garbage_messages set state = ?, attempts = ? where id = ? and state = 'PENDING'")
                    .param(state).param(attempts).param(m.id()).update();
        } else {
            jdbc.sql("""
                    update outbound_messages set state = ?, attempts = ?, last_error = ?, delivered_at = ?
                    where id = ? and state = 'PENDING'""")
                    .param(state).param(attempts).param(error)
                    .param("DELIVERED".equals(state) ? Sql.ts(m.at()) : null).param(m.id()).update();
        }
    }

    private static String table(Claimed m) {
        return m.garbage() ? "garbage_messages" : "outbound_messages";
    }

    private static String describe(Sent s) {
        return s.status() < 0 ? s.error() : "HTTP " + s.status();
    }

    Duration backoff(int attempt) {
        Duration pause = props.deliveryBackoffBase().multipliedBy(1L << Math.min(Math.max(attempt - 1, 0), 30));
        return pause.compareTo(props.deliveryBackoffCap()) > 0 ? props.deliveryBackoffCap() : pause;
    }

    private Sent post(String body) {
        String ts = Long.toString(clock.instant().getEpochSecond());
        HttpRequest req = HttpRequest.newBuilder(URI.create(props.callbackUrl()))
                .timeout(props.deliveryTimeout())
                .header("Content-Type", "application/json")
                .header("X-Timestamp", ts)
                .header("X-Signature", "sha256=" + hmac(ts + "." + body))
                .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
                .build();
        try {
            return new Sent(http.send(req, HttpResponse.BodyHandlers.discarding()).statusCode(), null);
        } catch (IOException e) {
            return new Sent(-1, e.toString());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return new Sent(-1, e.toString());
        }
    }

    private String hmac(String data) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(props.hmacSecret().getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal(data.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException | InvalidKeyException e) {
            throw new IllegalStateException(e);
        }
    }
}
