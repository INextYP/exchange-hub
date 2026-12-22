package dev.exchangehub.app.tasks;

import dev.exchangehub.app.support.TestSystem;
import java.math.BigDecimal;
import java.util.UUID;
import org.springframework.transaction.support.TransactionTemplate;

/** Helpers for module-level tests against the real database (no mocks). */
final class TasksTestSupport {

    final TestSystem system = TestSystem.get();
    final TaskStateMachine machine = system.app().getBean(TaskStateMachine.class);
    final ExternalMessages messages = system.app().getBean(ExternalMessages.class);
    final Tasks tasks = system.app().getBean(Tasks.class);
    final TransactionTemplate tx = new TransactionTemplate(system.app().getBean(org.springframework.transaction.PlatformTransactionManager.class));

    TasksTestSupport() {
        system.reset();
    }

    UUID newTask() {
        UUID id = UUID.randomUUID();
        machine.create(new NewTask(id, UUID.nameUUIDFromBytes("initiator1".getBytes()), "initiator1", UUID.randomUUID(),
                "0".repeat(64), OperationType.ISSUE_CERTIFICATE, "CONTRACT-001", new BigDecimal("100.00"), null)).orElseThrow();
        return id;
    }

    Task task(UUID id) {
        return tasks.find(id).orElseThrow();
    }

    ExternalMessage progress(UUID task, int sequence) {
        return new ExternalMessage(UUID.randomUUID(), task, sequence, MessageKind.PROGRESS, null, null, null, null, "system:inbound");
    }

    ExternalMessage result(UUID task, int sequence, ResultOutcome outcome) {
        return new ExternalMessage(UUID.randomUUID(), task, sequence, MessageKind.RESULT, outcome, "CODE-" + sequence, null, null, "system:inbound");
    }

    void close(UUID id) {
        machine.fire(id, TaskTransition.CLOSED_BY_OPERATOR, TransitionRequest.by("operator1").reason("связь недоступна"));
    }

    long audit(UUID id, String action) {
        return system.appCount("select count(*) from audit_log where task_id = ? and action = ?", id, action);
    }
}
