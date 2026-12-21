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
 * Delivers due outbound messages (PROGRESS / RESULT / garbage) to the configured callback URL (spec 6.2). Every
 * attempt is signed anew with the current Clock time. 2xx finishes the message; 401 (and other permanent 4xx) stops
 * it; 5xx, 408, 429 and connection errors reschedule it with pause {@code min(cap, base * 2^(n-1))}, no jitter.
 * Called by the scheduler in production and directly by tests.
 */
@Component
public class DeliveryWorker {

    private static final Logger log = LoggerFactory.getLogger(DeliveryWorker.class);

    private record Claimed(String table, UUID id, String body, String kind, int attempts) { }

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
        while (Boolean.TRUE.equals(tx.execute(s -> deliverNext()))) {
            n++;
        }
        return n;
    }

    private boolean deliverNext() {
        Instant now = clock.instant();
        Optional<Claimed> c = jdbc.sql("""
                select id, body, kind, attempts from outbound_messages
                where state = 'PENDING' and due_at <= ?
                order by due_at, sequence limit 1 for update skip locked""")
                .param(Sql.ts(now))
                .query((rs, i) -> new Claimed("outbound_messages", rs.getObject(1, UUID.class), rs.getString(2),
                        rs.getString(3), rs.getInt(4)))
                .optional();
        if (c.isEmpty()) {
            c = jdbc.sql("""
                    select id, body, attempts from garbage_messages
                    where state = 'PENDING' and due_at <= ? order by due_at limit 1 for update skip locked""")
                    .param(Sql.ts(now))
                    .query((rs, i) -> new Claimed("garbage_messages", rs.getObject(1, UUID.class), rs.getString(2),
                            "GARBAGE", rs.getInt(3)))
                    .optional();
        }
        if (c.isEmpty()) {
            return false;
        }
        deliver(c.get(), now);
        return true;
    }

    private void deliver(Claimed m, Instant now) {
        int status = post(m.body());
        int attempts = m.attempts() + 1;
        boolean garbage = m.table().equals("garbage_messages");
        if (status >= 200 && status < 300) {
            finish(m, "DELIVERED", attempts, null, now);
            if ("RESULT".equals(m.kind()) && faults.consume(Counter.DUPLICATE_DELIVERY)) {
                post(m.body()); // same message, same messageId, freshly signed
            }
        } else if (status >= 400 && status < 500 && status != 408 && status != 429) {
            log.warn("receiver answered {} to {} {}: delivery stopped", status, m.kind(), m.id());
            finish(m, "REJECTED", attempts, "HTTP " + status, now);
        } else {
            Duration pause = backoff(attempts);
            String error = status < 0 ? "connection error" : "HTTP " + status;
            if (garbage) {
                jdbc.sql("update garbage_messages set attempts = ?, due_at = ? where id = ?")
                        .param(attempts).param(Sql.ts(now.plus(pause))).param(m.id()).update();
            } else {
                jdbc.sql("update outbound_messages set attempts = ?, due_at = ?, last_error = ? where id = ?")
                        .param(attempts).param(Sql.ts(now.plus(pause))).param(error).param(m.id()).update();
            }
        }
    }

    private void finish(Claimed m, String state, int attempts, String error, Instant now) {
        if (m.table().equals("garbage_messages")) {
            jdbc.sql("update garbage_messages set state = ?, attempts = ? where id = ?")
                    .param(state).param(attempts).param(m.id()).update();
        } else {
            jdbc.sql("""
                    update outbound_messages set state = ?, attempts = ?, last_error = ?,
                      delivered_at = case when ? = 'DELIVERED' then ?::timestamptz else null end where id = ?""")
                    .param(state).param(attempts).param(error).param(state).param(Sql.ts(now)).param(m.id()).update();
        }
    }

    Duration backoff(int attempt) {
        Duration pause = props.deliveryBackoffBase().multipliedBy(1L << Math.min(Math.max(attempt - 1, 0), 30));
        return pause.compareTo(props.deliveryBackoffCap()) > 0 ? props.deliveryBackoffCap() : pause;
    }

    /** @return HTTP status or -1 when the receiver could not be reached */
    private int post(String body) {
        String ts = Long.toString(clock.instant().getEpochSecond());
        HttpRequest req = HttpRequest.newBuilder(URI.create(props.callbackUrl()))
                .timeout(props.deliveryTimeout())
                .header("Content-Type", "application/json")
                .header("X-Timestamp", ts)
                .header("X-Signature", "sha256=" + hmac(ts + "." + body))
                .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
                .build();
        try {
            return http.send(req, HttpResponse.BodyHandlers.discarding()).statusCode();
        } catch (IOException e) {
            return -1;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return -1;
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
