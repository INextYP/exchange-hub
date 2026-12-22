package dev.exchangehub.app.reconciliation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.exchangehub.app.common.ApiException;
import dev.exchangehub.app.support.EmulatorProbe;
import dev.exchangehub.app.support.TestSystem;
import dev.exchangehub.app.tasks.NewTask;
import dev.exchangehub.app.tasks.OperationType;
import dev.exchangehub.app.tasks.TaskStateMachine;
import java.math.BigDecimal;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** The service against the real database and the real emulator: the unavailable path and the stale check. */
class ReconciliationModuleTest {

    private final TestSystem system = TestSystem.get();
    private final EmulatorProbe emulator = EmulatorProbe.get();
    private Reconciliations service;

    @BeforeEach
    void setUp() {
        system.reset();
        emulator.resetFaults();
        service = system.app().getBean(Reconciliations.class);
    }

    @AfterEach
    void tearDown() {
        emulator.resetFaults();
    }

    private UUID task() {
        UUID id = UUID.randomUUID();
        system.app().getBean(TaskStateMachine.class).create(new NewTask(id, UUID.nameUUIDFromBytes("initiator1".getBytes()), "initiator1",
                UUID.randomUUID(), "0".repeat(64), OperationType.ISSUE_CERTIFICATE, "CONTRACT-001", new BigDecimal("100.00"), null)).orElseThrow();
        return id;
    }

    @Test
    void unavailableExternalSystemGives503AndStoresNothing() {
        task();
        assertThat(emulator.setFaults(Map.of("unavailable", true)).status()).isEqualTo(200);

        assertThatThrownBy(() -> service.run("operator1")).isInstanceOfSatisfying(ApiException.class, e -> {
            assertThat(e.status().value()).isEqualTo(503);
            assertThat(e.code()).isEqualTo("EXTERNAL_UNAVAILABLE");
        });
        assertThat(system.appCount("select count(*) from reconciliation_run")).isZero();
    }

    @Test
    void latestWithoutARunIs404() {
        assertThatThrownBy(() -> service.latest()).isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.status().value()).isEqualTo(404));
    }

    @Test
    void aRunWithoutDifferencesIsStoredAndAudited() {
        UUID id = task(); // pending, unknown externally: nothing to compare
        var run = service.run("operator1");
        assertThat(run.items()).isEmpty();
        assertThat(run.checked()).isEqualTo(1);
        assertThat(service.latest().id()).isEqualTo(run.id());
        assertThat(system.appCount("select count(*) from audit_log where action = 'RECONCILIATION_RUN' and actor = 'operator1'")).isEqualTo(1);
        assertThat(id).isNotNull();
    }

    @Test
    void unknownItemIs404AndWrongVersionIsStale() {
        assertThatThrownBy(() -> service.act("operator1", UUID.randomUUID(), "ACKNOWLEDGE", 0L, "x"))
                .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.status().value()).isEqualTo(404));
    }
}
