package dev.exchangehub.app.support;

import dev.exchangehub.app.common.RandomSource;

/** Deterministic jitter for tests: always returns the configured value (default 0 → delay = half of the base). */
public final class FixedRandom implements RandomSource {

    private volatile double value;

    public FixedRandom(double value) {
        this.value = value;
    }

    public void set(double v) {
        this.value = v;
    }

    @Override
    public double nextDouble() {
        return value;
    }
}
