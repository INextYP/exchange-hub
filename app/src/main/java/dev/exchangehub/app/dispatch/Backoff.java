package dev.exchangehub.app.dispatch;

import java.time.Duration;

/** The pause between attempts (spec §7.2). There is deliberately no attempt limit anywhere. */
final class Backoff {

    private Backoff() { }

    /**
     * {@code min(cap, base * 2^(n-1)) * (0.5 + 0.5 * r)}.
     *
     * @param n number of consecutive failures of this outbox record, 1-based
     * @param r jitter from the injected random source, in [0, 1)
     */
    static Duration delay(int n, Duration base, Duration cap, double r) {
        long baseMs = base.toMillis();
        long capMs = cap.toMillis();
        int shift = Math.min(Math.max(n, 1) - 1, 40); // 2^40 * base is far beyond any cap; keeps the long from overflowing
        double raw = Math.min((double) capMs, (double) baseMs * (double) (1L << shift));
        return Duration.ofMillis(Math.round(raw * (0.5 + 0.5 * r)));
    }

    /**
     * The pause, but not shorter than the {@code Retry-After} the external system asked for, which is itself capped at
     * {@code maxRetryAfter}: a wrong header ({@code 99999999}) must not park a task for years.
     */
    static Duration delay(int n, Duration base, Duration cap, double r, Integer retryAfterSeconds, Duration maxRetryAfter) {
        Duration d = delay(n, base, cap, r);
        if (retryAfterSeconds == null || retryAfterSeconds < 0) {
            return d;
        }
        Duration asked = Duration.ofSeconds(retryAfterSeconds);
        if (asked.compareTo(maxRetryAfter) > 0) {
            asked = maxRetryAfter;
        }
        return asked.compareTo(d) > 0 ? asked : d;
    }
}
