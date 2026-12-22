package dev.exchangehub.app.reconciliation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.exchangehub.app.common.ApiException;
import dev.exchangehub.app.support.EmulatorProbe;
import dev.exchangehub.app.support.TestSystem;
import dev.exchangehub.app.tasks.NewTask;
import dev.exchangehub.app.tasks.OperationType;
import dev.exchangehub.app.reconciliation.ReconciliationRepository.ItemRow;
import dev.exchangehub.app.tasks.TaskStateMachine;
import dev.exchangehub.app.tasks.TaskTransition;
import dev.exchangehub.app.tasks.TransitionRequest;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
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
        task(); // pending, unknown externally: nothing to compare
        var run = service.run("operator1");
        assertThat(run.items()).isEmpty();
        assertThat(run.checked()).isEqualTo(1);
        assertThat(service.latest().id()).isEqualTo(run.id());
        assertThat(system.appCount("select count(*) from audit_log where action = 'RECONCILIATION_RUN' and actor = 'operator1'")).isEqualTo(1);
    }

    @Test
    void unknownItemIs404() {
        assertThatThrownBy(() -> service.act("operator1", UUID.randomUUID(), "ACKNOWLEDGE", 0L, "x"))
                .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.status().value()).isEqualTo(404));
    }

    private UUID acceptedButUnknownExternally() {
        UUID id = task();
        system.app().getBean(TaskStateMachine.class).fire(id, TaskTransition.SUBMIT_ACCEPTED, TransitionRequest.by("system:dispatcher"));
        return id;
    }

    private ItemRow findItem(ReconciliationViews.Run run, UUID taskId, String type) {
        return run.items().stream().filter(i -> i.taskId().equals(taskId) && i.type().equals(type)).findFirst()
                .map(i -> repo().findItem(i.id()).orElseThrow()).orElse(null);
    }

    private ReconciliationRepository repo() {
        return system.app().getBean(ReconciliationRepository.class);
    }

    private void acknowledged(UUID taskId, String type, String ourState, String externalState, Integer count) {
        UUID run = UUID.randomUUID();
        Instant now = Instant.parse("2026-01-01T00:00:00Z");
        repo().insertRun(run, now, now, "operator1", 1, 0);
        UUID item = UUID.randomUUID();
        repo().insertItem(new ItemRow(item, run, taskId, type, ourState, externalState, count, 1, List.of("ACKNOWLEDGE"), null, null, null));
        assertThat(repo().resolve(item, "ACKNOWLEDGE", "operator1", now, "seen")).isTrue();
    }

    @Test
    void aChangedTaskMakesTheRowStale() {
        UUID id = acceptedButUnknownExternally();
        var run = service.run("operator1");
        var item = run.items().stream().filter(i -> i.taskId().equals(id)).findFirst().orElseThrow();
        assertThat(item.type()).isEqualTo("MISSING_EXTERNALLY");
        system.app().getBean(TaskStateMachine.class).fire(id, TaskTransition.CLOSED_BY_OPERATOR, TransitionRequest.by("operator1").reason("closed for the test"));

        assertThatThrownBy(() -> service.act("operator1", item.id(), "RETRY_SEND", item.taskVersion(), "x"))
                .isInstanceOfSatisfying(ApiException.class, e -> {
                    assertThat(e.status().value()).isEqualTo(409);
                    assertThat(e.code()).isEqualTo("RECONCILIATION_STALE");
                });
    }

    @Test
    void anAcknowledgedRowHidesOnlyTheSameEvidence() {
        UUID id = acceptedButUnknownExternally();
        // another type for the same task does not hide the finding
        acknowledged(id, "MULTIPLE_EXECUTIONS", "ACCEPTED", "COMPLETED", 2);
        assertThat(findItem(service.run("operator1"), id, "MISSING_EXTERNALLY")).as("a different type is not suppressed").isNotNull();

        // the same type with other evidence (a grown count, another external state) does not hide it either
        acknowledged(id, "MISSING_EXTERNALLY", "ACCEPTED", "COMPLETED", 3);
        assertThat(findItem(service.run("operator1"), id, "MISSING_EXTERNALLY")).as("other evidence re-surfaces").isNotNull();

        // exactly the same evidence (our state, no external operation) stays acknowledged
        acknowledged(id, "MISSING_EXTERNALLY", "ACCEPTED", null, null);
        assertThat(findItem(service.run("operator1"), id, "MISSING_EXTERNALLY")).as("same evidence is suppressed").isNull();
    }
}
