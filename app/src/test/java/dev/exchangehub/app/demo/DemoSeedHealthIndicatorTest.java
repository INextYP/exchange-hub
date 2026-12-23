package dev.exchangehub.app.demo;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.boot.health.contributor.Status;

/** Review PR8 #5030728456: the application is not "healthy" while the demo data is still being written. */
class DemoSeedHealthIndicatorTest {

    @Test
    void isDownUntilTheSeedFinishedThenUp() {
        DemoSeedHealthIndicator h = new DemoSeedHealthIndicator();
        assertThat(h.health().getStatus()).isEqualTo(Status.DOWN);
        h.done();
        assertThat(h.health().getStatus()).isEqualTo(Status.UP);
    }

    @Test
    void aFailedSeedIsDegradedNotDown() {
        DemoSeedHealthIndicator h = new DemoSeedHealthIndicator();
        h.failed("boom", "restart");
        assertThat(h.health().getStatus().getCode()).isEqualTo("DEGRADED");
        assertThat(h.health().getDetails()).containsEntry("reason", "boom").containsEntry("recovery", "restart");
    }
}
