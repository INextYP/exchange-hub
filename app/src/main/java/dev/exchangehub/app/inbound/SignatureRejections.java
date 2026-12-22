package dev.exchangehub.app.inbound;

import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Inbound messages refused for a bad signature or timestamp (H14). They are not stored; the attack is visible as the
 * Micrometer counter {@code inbound.signature.rejected} (tag {@code reason}: signature, window, missing), one WARN line
 * without the body and the snapshot shown to the operator in the integration status. The snapshot counts since the
 * application started.
 */
@Component
public class SignatureRejections {

    /** {@code lastAt} and {@code lastReason} are null until the first rejection. */
    public record Snapshot(long total, Instant lastAt, String lastReason) { }

    private record Last(Instant at, String reason) { }

    private static final Logger log = LoggerFactory.getLogger(SignatureRejections.class);

    private final MeterRegistry meters;
    private final Clock clock;
    private final AtomicLong total = new AtomicLong();
    private final AtomicReference<Last> last = new AtomicReference<>();

    SignatureRejections(MeterRegistry meters, Clock clock) {
        this.meters = meters;
        this.clock = clock;
    }

    void record(SignatureVerifier.Result result, String remoteAddress, String timestamp, int bodySize) {
        String reason = switch (result) {
            case MISSING_HEADERS -> "missing";
            case OUT_OF_WINDOW -> "window";
            default -> "signature";
        };
        meters.counter("inbound.signature.rejected", "reason", reason).increment();
        total.incrementAndGet();
        last.set(new Last(clock.instant(), reason));
        log.warn("inbound message rejected: reason={} remote={} X-Timestamp={} bodyBytes={}", reason, clean(remoteAddress), clean(timestamp), bodySize);
    }

    public Snapshot snapshot() {
        Last l = last.get();
        return new Snapshot(total.get(), l == null ? null : l.at(), l == null ? null : l.reason());
    }

    /**
     * Test hook, not for production code: starts a test from a zero count. The Micrometer counter is cumulative and not
     * reset. Public only because the acceptance tests live in another package.
     */
    public void clear() {
        total.set(0);
        last.set(null);
    }

    /** The values come from the request: no line breaks, Unicode line or paragraph separators or control characters (\p{C}, includes U+0085) in the log, at most 40 characters. */
    private static String clean(String v) {
        if (v == null) {
            return "-";
        }
        String c = v.replaceAll("[\\p{C}\\u2028\\u2029]", "?");
        return c.length() > 40 ? c.substring(0, 40) : c;
    }
}
