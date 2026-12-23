package dev.exchangehub.app.demo;

import static org.assertj.core.api.Assertions.assertThat;

import dev.exchangehub.app.common.StartupFailure;
import dev.exchangehub.app.common.WorkGate;
import dev.exchangehub.app.dispatch.Dispatcher;
import dev.exchangehub.app.support.TestSystem;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;

/**
 * Review PR8 #5030728438 (H29): the race of the seed itself, reproduced. The real {@link EmulatorAdmin} talks to the real emulator;
 * only a thin subclass runs the real dispatcher at the one moment that used to be dangerous: the app's rows are written, the
 * in-flight operations are not in the emulator yet. With the gate closed the dispatcher must claim nothing then; without it the
 * same moment would turn the due tasks into "not found" discrepancies.
 */
@Tag("acceptance")
class DemoSeedRaceTest {

    private final TestSystem system = TestSystem.get();

    @AfterEach
    void releaseTheGate() {
        system.app().getBean(WorkGate.class).release();
    }

    /** The real admin client; before it sends the in-flight part it lets the real dispatcher have a go. */
    private static final class RacingAdmin extends EmulatorAdmin {
        private final Dispatcher dispatcher;
        private final JdbcTemplate jdbc;
        final AtomicInteger claimsInTheWindow = new AtomicInteger(-1);
        final AtomicLong pendingInTheWindow = new AtomicLong();

        RacingAdmin(DemoEmulatorProperties props, Dispatcher dispatcher, JdbcTemplate jdbc) {
            super(props);
            this.dispatcher = dispatcher;
            this.jdbc = jdbc;
        }

        @Override
        int seed(List<Map<String, Object>> operations) {
            if (operations.stream().anyMatch(o -> "RECEIVED".equals(o.get("status")))) {
                pendingInTheWindow.set(jdbc.queryForObject("select count(*) from tasks where state = 'PENDING_DISPATCH'", Long.class));
                claimsInTheWindow.set(dispatcher.runOnce());
            }
            return super.seed(operations);
        }
    }

    @Test
    void theDispatcherClaimsNothingBetweenTheAppRowsAndTheInFlightOperationsOfTheEmulator() {
        system.reset();
        var app = system.app();
        JdbcTemplate jdbc = app.getBean(JdbcTemplate.class);
        var emulatorProps = new DemoEmulatorProperties(system.emulatorUrl(), TestSystem.ADMIN_TOKEN, Duration.ofSeconds(2), Duration.ofSeconds(30));
        RacingAdmin admin = new RacingAdmin(emulatorProps, app.getBean(Dispatcher.class), jdbc);
        WorkGate gate = app.getBean(WorkGate.class);
        StartupFailure failure = app.getBean(StartupFailure.class);

        new DemoDataSeeder(new DemoProperties(true, 500, 20261221L), jdbc, admin, system.clock, app.getBean(PlatformTransactionManager.class),
                new DemoSeedHealthIndicator(), gate, failure, TestSystem.HMAC_SECRET).run(null);

        assertThat(failure.message()).as("the seed itself worked").isNull();
        assertThat(admin.claimsInTheWindow.get()).as("the window was reached").isNotNegative();
        assertThat(admin.pendingInTheWindow.get()).as("tasks that would be due were there: the test is not vacuous").isPositive();
        assertThat(admin.claimsInTheWindow.get()).as("claims by the dispatcher while the emulator lacked the in-flight operations").isZero();
        assertThat(system.appCount("select count(*) from tasks where state = 'PENDING_DISPATCH'")).isEqualTo(admin.pendingInTheWindow.get());
        assertThat(gate.isOpen()).isTrue();
    }
}
