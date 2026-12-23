package dev.exchangehub.app.demo;

import dev.exchangehub.app.common.StartupFailure;
import dev.exchangehub.app.common.WorkGate;
import dev.exchangehub.app.dispatch.Dispatcher;
import dev.exchangehub.app.support.TestSystem;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;

/**
 * The seed race of review PR8 #5030728438 (H29) reproduced with the real classes. It lives in this package because the seeder and the
 * emulator admin client are package-private; the assertions are in {@code acceptance.DemoSeedRaceTest}, where the ratchet counts them.
 */
public final class DemoSeedRaceScenario {

    public record Outcome(String startupFailure, int claimsInTheWindow, long pendingInTheWindow, long pendingAfter, boolean gateOpen) { }

    private DemoSeedRaceScenario() { }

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

    public static Outcome run(TestSystem system) {
        system.reset();
        var app = system.app();
        JdbcTemplate jdbc = app.getBean(JdbcTemplate.class);
        var emulatorProps = new DemoEmulatorProperties(system.emulatorUrl(), TestSystem.ADMIN_TOKEN, Duration.ofSeconds(2), Duration.ofSeconds(30));
        RacingAdmin admin = new RacingAdmin(emulatorProps, app.getBean(Dispatcher.class), jdbc);
        WorkGate gate = app.getBean(WorkGate.class);
        StartupFailure failure = app.getBean(StartupFailure.class);

        new DemoDataSeeder(new DemoProperties(true, 500, 20261221L), jdbc, admin, system.clock, app.getBean(PlatformTransactionManager.class),
                new DemoSeedHealthIndicator(), gate, failure, TestSystem.HMAC_SECRET).run(null);

        return new Outcome(failure.message(), admin.claimsInTheWindow.get(), admin.pendingInTheWindow.get(),
                system.appCount("select count(*) from tasks where state = 'PENDING_DISPATCH'"), gate.isOpen());
    }
}
