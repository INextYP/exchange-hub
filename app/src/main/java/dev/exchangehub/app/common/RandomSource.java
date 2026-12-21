package dev.exchangehub.app.common;

/** Injectable randomness (backoff jitter) so that tests are deterministic. Returns a value in [0, 1). */
@FunctionalInterface
public interface RandomSource {
    double nextDouble();
}
