package dev.exchangehub.app.demo;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import dev.exchangehub.app.dispatch.DispatchGate;
import java.time.Clock;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;

/** H29, review PR8 #5030728438: the dispatcher gate is closed from the creation of the seeder and opened however the seed ends. */
class DemoDataSeederGateTest {

    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final DemoSeedHealthIndicator health = new DemoSeedHealthIndicator();
    private final DispatchGate gate = new DispatchGate();

    private DemoDataSeeder seeder(int seedTasks) {
        return new DemoDataSeeder(new DemoProperties(true, seedTasks, 1L), jdbc, mock(EmulatorAdmin.class), Clock.systemUTC(),
                mock(PlatformTransactionManager.class), health, gate, "secret");
    }

    @Test
    void aConfiguredSeedClosesTheGateFromTheStartAndOpensItWhenTheSeedIsSkipped() {
        DemoDataSeeder s = seeder(5000);
        assertThat(gate.isOpen()).as("closed as soon as the bean exists, before any scheduler runs").isFalse();
        when(jdbc.queryForObject("select count(*) from tasks", Long.class)).thenReturn(42L); // tasks exist: skipped
        s.run(null);
        assertThat(gate.isOpen()).isTrue();
        assertThat(health.health().getStatus().getCode()).isEqualTo("UP");
    }

    @Test
    void aSeedThatBlowsUpStillOpensTheGateAndReportsDegraded() {
        DemoDataSeeder s = seeder(5000);
        when(jdbc.queryForObject("select count(*) from tasks", Long.class)).thenThrow(new IllegalStateException("database is gone"));
        s.run(null);
        assertThat(gate.isOpen()).isTrue();
        assertThat(health.health().getStatus().getCode()).isEqualTo("DEGRADED");
        assertThat(gate.seedFailure()).contains("database is gone");
    }

    @Test
    void withoutASeedTheGateStaysOpen() {
        seeder(0).run(null);
        assertThat(gate.isOpen()).isTrue();
        assertThat(health.health().getStatus().getCode()).isEqualTo("UP");
    }
}
