package dev.exchangehub.app.dispatch;

import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.boot.health.contributor.Status;
import org.springframework.stereotype.Component;

/**
 * Component {@code externalSystem} of {@code /actuator/health}. {@code DEGRADED} is mapped to HTTP 200 on purpose: a
 * rejected token of a foreign system is no reason for the orchestrator to restart the application (H11).
 */
@Component
class ExternalSystemHealthIndicator implements HealthIndicator {

    static final Status DEGRADED = new Status("DEGRADED", "the external system rejects our client token");

    private final IntegrationHealth integration;

    ExternalSystemHealthIndicator(IntegrationHealth integration) {
        this.integration = integration;
    }

    @Override
    public Health health() {
        IntegrationStatus s = integration.status();
        if (!s.clientTokenRejected()) {
            return Health.up().build();
        }
        return Health.status(DEGRADED).withDetail("clientTokenRejected", true).withDetail("waitingTasks", s.waitingTasks()).build();
    }
}
