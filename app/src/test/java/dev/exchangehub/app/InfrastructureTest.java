package dev.exchangehub.app;

import static org.assertj.core.api.Assertions.assertThat;

import dev.exchangehub.app.support.TestDatabases;
import dev.exchangehub.app.support.TestSystem;
import org.junit.jupiter.api.Test;

/**
 * S-INF-1: the two applications share a test classpath but never each other's schema or configuration (ADR-0007).
 * Also proves the test harness itself works (both contexts start against real PostgreSQL).
 */
class InfrastructureTest {

    @Test
    void appAndEmulatorDatabasesAreSeparate() {
        TestSystem system = TestSystem.get();

        assertThat(system.appCount("select count(*) from information_schema.tables where table_schema = 'public' and table_name = 'tasks'")).isEqualTo(1);
        assertThat(system.appCount("select count(*) from information_schema.tables where table_schema = 'public' and table_name in ('operations', 'executions', 'execution_queue')")).isZero();
        assertThat(system.emulatorCount("select count(*) from information_schema.tables where table_schema = 'public' and table_name = 'executions'")).isEqualTo(1);
        assertThat(system.emulatorCount("select count(*) from information_schema.tables where table_schema = 'public' and table_name in ('tasks', 'dispatch_outbox', 'audit_log')")).isZero();
        assertThat(system.appDb().url()).endsWith(TestDatabases.withSuffix(TestDatabases.APP_DB));
        assertThat(system.emulatorDb().url()).endsWith(TestDatabases.withSuffix(TestDatabases.EMULATOR_DB));
    }

    @Test
    void emulatorRunsWithItsOwnConfigurationFile() {
        TestSystem system = TestSystem.get();

        assertThat(system.emulator().getEnvironment().getProperty("spring.application.name")).isEqualTo("exchange-hub-emulator");
        assertThat(system.app().getEnvironment().getProperty("spring.application.name")).isEqualTo("exchange-hub");
        assertThat(system.emulator().getEnvironment().getProperty("spring.flyway.locations")).isEqualTo("classpath:db/migration/emulator");
        assertThat(system.emulator().containsBean("springSecurityFilterChain"))
                .as("the emulator has no Spring Security in production; the test context must not get it from the app classpath").isFalse();
        assertThat(system.app().containsBean("springSecurityFilterChain")).isTrue();
    }
}
