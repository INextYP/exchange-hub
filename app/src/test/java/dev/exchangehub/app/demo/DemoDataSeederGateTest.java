package dev.exchangehub.app.demo;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import dev.exchangehub.app.common.StartupFailure;
import dev.exchangehub.app.common.WorkGate;
import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;

/** H29, review PR8 #5030728438: the dispatcher gate is closed from the creation of the seeder and opened however the seed ends. */
class DemoDataSeederGateTest {

    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final DemoSeedHealthIndicator health = new DemoSeedHealthIndicator();
    private final WorkGate gate = new WorkGate();
    private final StartupFailure failure = new StartupFailure();

    private DemoDataSeeder seeder(int seedTasks) {
        return seeder(seedTasks, mock(EmulatorAdmin.class));
    }

    private DemoDataSeeder seeder(int seedTasks, EmulatorAdmin emulator) {
        return new DemoDataSeeder(new DemoProperties(true, seedTasks, 1L), jdbc, emulator, Clock.systemUTC(),
                mock(PlatformTransactionManager.class), health, gate, failure, "secret");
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
        assertThat(failure.message()).contains("database is gone");
    }

    @Test
    void withoutASeedTheGateStaysOpen() {
        seeder(0).run(null);
        assertThat(gate.isOpen()).isTrue();
        assertThat(health.health().getStatus().getCode()).isEqualTo("UP");
    }

    private void aSeedThatReachesTheInFlightPart() {
        when(jdbc.queryForObject("select count(*) from tasks", Long.class)).thenReturn(0L);
        when(jdbc.query(org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.<org.springframework.jdbc.core.RowMapper<SeedPlanner.User>>any()))
                .thenReturn(List.of(new SeedPlanner.User(UUID.randomUUID(), "initiator1")));
    }

    @Test
    void inFlightPartFailingThreeTimesIsReportedAsIncompleteAndTheGateIsOpened() {
        aSeedThatReachesTheInFlightPart();
        EmulatorAdmin emulator = mock(EmulatorAdmin.class);
        AtomicInteger inFlightCalls = new AtomicInteger();
        doAnswer(inv -> {
            List<Map<String, Object>> ops = inv.getArgument(0);
            if (ops.stream().anyMatch(o -> "RECEIVED".equals(o.get("status")))) {
                inFlightCalls.incrementAndGet();
                throw new IllegalStateException("emulator went away");
            }
            return null;
        }).when(emulator).seed(org.mockito.ArgumentMatchers.anyList());

        seeder(300, emulator).run(null);

        assertThat(inFlightCalls).as("three tries, no more").hasValue(3);
        assertThat(gate.isOpen()).isTrue();
        assertThat(health.health().getStatus().getCode()).isEqualTo("DEGRADED");
        assertThat(failure.message()).contains("did not receive").contains("emulator went away").contains("POST /api/v1/admin/seed");
    }

    @Test
    void anErrorIsNotAnExceptionButTheHealthMustNotStayDownForEver() {
        aSeedThatReachesTheInFlightPart();
        EmulatorAdmin emulator = mock(EmulatorAdmin.class);
        doThrow(new NoClassDefFoundError("some/Missing")).when(emulator).seed(org.mockito.ArgumentMatchers.anyList());

        seeder(300, emulator).run(null);

        assertThat(gate.isOpen()).isTrue();
        assertThat(health.health().getStatus().getCode()).as("not DOWN (RUNNING) after an Error").isEqualTo("DEGRADED");
        assertThat(failure.message()).contains("NoClassDefFoundError");
    }
}
