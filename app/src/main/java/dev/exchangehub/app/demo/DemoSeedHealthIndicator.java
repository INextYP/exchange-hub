package dev.exchangehub.app.demo;

import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.boot.health.contributor.Status;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

/**
 * Component {@code demoSeed} of {@code /actuator/health} (demo profile only): DOWN while the demo data is being seeded, UP when
 * the seed finished or was skipped, so that a compose healthcheck or {@code docker compose up --wait} means "the data is there"
 * (review PR8 #5030728456). A seed that failed reports {@code DEGRADED}, which is HTTP 200 like the external-system component:
 * the application is usable, but its demo data is incomplete. The reason and the way out are in the details (hidden from anonymous callers: show-details is never, H11) and in the integration
 * status banner of the UI. It is not DOWN on purpose: a DOWN app would fail {@code docker compose up --wait} and nobody would see the UI
 * that explains the failure.
 */
@Component
@Profile("demo")
class DemoSeedHealthIndicator implements HealthIndicator {

    static final Status DEGRADED = new Status("DEGRADED", "the demo seed failed or is incomplete");

    private enum State { RUNNING, DONE, FAILED }

    private volatile State state = State.RUNNING;
    private volatile String reason;
    private volatile String recovery;

    void done() {
        state = State.DONE;
    }

    void failed(String reason, String recovery) {
        this.reason = reason;
        this.recovery = recovery;
        state = State.FAILED;
    }

    @Override
    public Health health() {
        return switch (state) {
            case RUNNING -> Health.down().withDetail("seed", "running").build();
            case DONE -> Health.up().build();
            case FAILED -> Health.status(DEGRADED).withDetail("seed", "failed").withDetail("reason", reason).withDetail("recovery", recovery).build();
        };
    }
}
