package dev.exchangehub.app.dispatch;

import dev.exchangehub.app.support.TestSystem;
import dev.exchangehub.app.tasks.NewTask;
import dev.exchangehub.app.tasks.OperationType;
import dev.exchangehub.app.tasks.Task;
import dev.exchangehub.app.tasks.TaskStateMachine;
import dev.exchangehub.app.tasks.Tasks;
import java.math.BigDecimal;
import java.util.UUID;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** Helpers for module-level tests of {@code dispatch} against the real database and the real emulator. */
final class DispatchTestSupport {

    final TestSystem system = TestSystem.get();
    final TaskStateMachine machine = system.app().getBean(TaskStateMachine.class);
    final Tasks tasks = system.app().getBean(Tasks.class);
    final Dispatcher dispatcher = system.app().getBean(Dispatcher.class);
    final TransactionTemplate tx = new TransactionTemplate(system.app().getBean(PlatformTransactionManager.class));

    DispatchTestSupport() {
        system.reset();
    }

    NewTask newTask(UUID id) {
        return new NewTask(id, UUID.nameUUIDFromBytes("initiator1".getBytes()), "initiator1", UUID.randomUUID(),
                "0".repeat(64), OperationType.ISSUE_CERTIFICATE, "CONTRACT-001", new BigDecimal("100.00"), null);
    }

    UUID createTask() {
        UUID id = UUID.randomUUID();
        machine.create(newTask(id)).orElseThrow();
        return id;
    }

    Task task(UUID id) {
        return tasks.find(id).orElseThrow();
    }

    long outbox(String where, Object... args) {
        return system.appCount("select count(*) from dispatch_outbox where " + where, args);
    }
}
