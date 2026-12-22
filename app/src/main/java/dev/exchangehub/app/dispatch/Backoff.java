package dev.exchangehub.app.dispatch;

import java.time.Duration;

/** The pause between attempts (spec §7.2). Stub: the red tests come first. */
final class Backoff {

    private Backoff() { }

    /** {@code min(cap, base * 2^(n-1)) * (0.5 + 0.5 * r)}; {@code n} is the 1-based number of consecutive failures, {@code r} in [0, 1). */
    static Duration delay(int n, Duration base, Duration cap, double r) {
        throw new UnsupportedOperationException("not implemented");
    }
}
