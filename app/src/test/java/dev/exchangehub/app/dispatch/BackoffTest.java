package dev.exchangehub.app.dispatch;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.List;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

/** Spec §7.2: exponential base, cap, jitter from the injected random source, no attempt limit. */
class BackoffTest {

    private static final Duration BASE = Duration.ofSeconds(2);
    private static final Duration CAP = Duration.ofMinutes(5);

    @Test
    void growsExponentiallyUntilTheCap() {
        List<Duration> pauses = IntStream.rangeClosed(1, 12).mapToObj(n -> Backoff.delay(n, BASE, CAP, 1.0 - 1e-9)).toList();

        assertThat(pauses.get(0)).isCloseTo(Duration.ofSeconds(2), Duration.ofMillis(1));
        assertThat(pauses.get(1)).isCloseTo(Duration.ofSeconds(4), Duration.ofMillis(1));
        assertThat(pauses.get(2)).isCloseTo(Duration.ofSeconds(8), Duration.ofMillis(1));
        for (int i = 1; i < 8; i++) {
            assertThat(pauses.get(i)).as("pause %d grows", i + 1).isGreaterThan(pauses.get(i - 1));
        }
        assertThat(pauses.get(11)).as("capped").isLessThanOrEqualTo(CAP);
        assertThat(pauses.get(11)).isCloseTo(CAP, Duration.ofMillis(1));
    }

    @Test
    void jitterTakesTheRandomValueIntoAccountAndStaysWithinHalfToFull() {
        for (int n = 1; n <= 10; n++) {
            Duration raw = Backoff.delay(n, BASE, CAP, 1.0 - 1e-9);
            Duration low = Backoff.delay(n, BASE, CAP, 0.0);
            Duration mid = Backoff.delay(n, BASE, CAP, 0.5);
            assertThat(low).as("r=0 is the lower bound, half of the raw pause").isCloseTo(raw.dividedBy(2), Duration.ofMillis(1));
            assertThat(mid).isGreaterThan(low).isLessThan(raw);
        }
    }

    @Test
    void differentRandomValuesGiveDifferentPauses() {
        List<Duration> pauses = IntStream.range(0, 10).mapToObj(i -> Backoff.delay(5, BASE, CAP, i / 10.0)).toList();

        assertThat(pauses).doesNotHaveDuplicates().isSorted();
        assertThat(pauses.getFirst()).isGreaterThanOrEqualTo(Duration.ofSeconds(16));
        assertThat(pauses.getLast()).isLessThan(Duration.ofSeconds(32));
    }

    @Test
    void thereIsNoAttemptLimitAndHugeCountsDoNotOverflow() {
        assertThat(Backoff.delay(1_000_000, BASE, CAP, 0.0)).isEqualTo(CAP.dividedBy(2));
        assertThat(Backoff.delay(Integer.MAX_VALUE, BASE, CAP, 0.99)).isLessThanOrEqualTo(CAP);
    }

    @Test
    void firstFailureWithoutJitterRandomnessIsHalfTheBase() {
        assertThat(Backoff.delay(1, BASE, CAP, 0.0)).isEqualTo(Duration.ofSeconds(1));
    }

    @Test
    void retryAfterRaisesThePauseButIsCappedAtTheConfiguredMaximum() {
        Duration max = Duration.ofMinutes(10);

        assertThat(Backoff.delay(1, BASE, CAP, 0.0, 5, max)).as("asked for 5 s, own pause is 1 s").isEqualTo(Duration.ofSeconds(5));
        assertThat(Backoff.delay(1, BASE, CAP, 0.0, null, max)).isEqualTo(Duration.ofSeconds(1));
        assertThat(Backoff.delay(1, BASE, CAP, 0.0, 99_999_999, max)).as("a silly Retry-After cannot park a task for years").isEqualTo(max);
        assertThat(Backoff.delay(12, BASE, CAP, 0.0, 400, max)).as("own pause is 150 s, the longer Retry-After of 400 s wins").isEqualTo(Duration.ofSeconds(400));
    }
}
