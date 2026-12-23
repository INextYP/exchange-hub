package dev.exchangehub.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.exchangehub.app.support.TestDatabases;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.ConfigurableApplicationContext;

/**
 * H08: the real application started with different profiles, each on its own freshly created database. Demo users and
 * DEMO-ONLY secrets exist only in the demo profile.
 */
@ExtendWith(OutputCaptureExtension.class)
class StartupProfilesTest {

    private static final String DEMO_SECRET = "DEMO-ONLY-secret-0123456789abcdef0123";

    private static ConfigurableApplicationContext start(String db, String profile, String secret, String... extra) {
        TestDatabases.Db d = TestDatabases.named(db);
        java.util.List<String> args = new java.util.ArrayList<>(java.util.List.of(
                "--server.port=0",
                "--spring.datasource.url=" + d.url(), "--spring.datasource.username=" + d.user(), "--spring.datasource.password=" + d.password(),
                "--exchange-hub.inbound.hmac-secret=" + secret,
                "--exchange-hub.emulator.client-token=" + secret + "-client",
                "--exchange-hub.emulator.admin-token=" + secret + "-admin",
                "--exchange-hub.dispatch.scheduler-enabled=false",
                "--exchange-hub.demo.seed-tasks=0")); // PR8: the demo profile seeds 5000 tasks by default; these startup checks do not need them
        args.addAll(java.util.List.of(extra));
        if (profile != null) {
            args.add("--spring.profiles.active=" + profile);
        }
        return new SpringApplicationBuilder(ExchangeHubApplication.class).run(args.toArray(String[]::new));
    }

    private static long users(String db) throws Exception {
        TestDatabases.Db d = TestDatabases.named(db);
        try (Connection c = DriverManager.getConnection(d.url(), d.user(), d.password());
             ResultSet rs = c.createStatement().executeQuery("select count(*) from users")) {
            rs.next();
            return rs.getLong(1);
        }
    }

    @Test
    void theDefaultDoesNotSeedDemoUsers() throws Exception {
        try (ConfigurableApplicationContext ctx = start("exchange_hub_startup_default", "test", "real-looking-secret-value-1234567890")) {
            assertThat(ctx.getEnvironment().getProperty("exchange-hub.identity.seed-demo-users")).isEqualTo("false");
            assertThat(ctx.getEnvironment().getProperty("exchange-hub.demo.enabled")).isEqualTo("false");
        }
        assertThat(users("exchange_hub_startup_default")).isZero();
    }

    @Test
    void demoProfileStartsWithDemoOnlySecretsSeedsUsersAndWarnsLoudly(CapturedOutput output) throws Exception {
        try (ConfigurableApplicationContext ctx = start("exchange_hub_startup_demo", "demo", DEMO_SECRET)) {
            assertThat(ctx.getEnvironment().getProperty("exchange-hub.demo.enabled")).isEqualTo("true");
        }
        assertThat(users("exchange_hub_startup_demo")).isEqualTo(4);
        assertThat(output.getAll()).contains("DEMO MODE: demo secrets and demo users").contains("not for production use");
    }

    @Test
    void withoutTheDemoProfileDemoOnlySecretsAreRefused() {
        assertThatThrownBy(() -> start("exchange_hub_startup_refused", "prod", DEMO_SECRET).close())
                .rootCause().isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("DEMO-ONLY").hasMessageContaining("'demo' profile").hasMessageContaining("INBOUND_HMAC_SECRET");
    }

    @Test
    void emptySecretsAreRefusedWithoutAProfileToo() {
        assertThatThrownBy(() -> start("exchange_hub_startup_empty", null, "").close())
                .rootCause().isInstanceOf(IllegalStateException.class).hasMessageContaining("INBOUND_HMAC_SECRET");
    }
}
