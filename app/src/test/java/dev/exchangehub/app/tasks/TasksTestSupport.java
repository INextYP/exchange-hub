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
    final dev.exchangehub.app.audit.AuditLog auditLog = system.app().getBean(dev.exchangehub.app.audit.AuditLog.class);
    final TransactionTemplate tx = new TransactionTemplate(system.app().getBean(org.springframework.transaction.PlatformTransactionManager.class));

    /** Events of the shared application context; the listener is registered once per JVM, tests clear the list. */
    static final java.util.List<TaskTransitioned> EVENTS = new java.util.concurrent.CopyOnWriteArrayList<>();
    private static boolean listening;

    TasksTestSupport() {
        system.reset();
        synchronized (TasksTestSupport.class) {
            if (!listening) {
                system.app().addApplicationListener((org.springframework.context.ApplicationListener<org.springframework.context.PayloadApplicationEvent<?>>) e -> {
                    if (e.getPayload() instanceof TaskTransitioned t) {
                        EVENTS.add(t);
                    }
                });
                listening = true;
            }
        }
        EVENTS.clear();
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
        return new ExternalMessage(UUID.randomUUID(), task, sequence, MessageKind.PROGRESS, null, null, null, MessageSource.STATUS_CHECK, null, "system:dispatcher");
    }

    ExternalMessage result(UUID task, int sequence, ResultOutcome outcome) {
        return new ExternalMessage(UUID.randomUUID(), task, sequence, MessageKind.RESULT, outcome, "CODE-" + sequence, "msg-" + sequence, MessageSource.STATUS_CHECK, null, "system:dispatcher");
    }

    /** A stored raw inbound record (what the inbound module will write before applying a callback). */
    UUID insertInbound(UUID task) {
        UUID id = UUID.randomUUID();
        system.appExecute("insert into inbound_message (id, received_at, raw_body, headers, status, task_id) values ('%s', now(), 'x'::bytea, '{}'::jsonb, 'RECEIVED', '%s')".formatted(id, task));
        return id;
    }

    void close(UUID id) {
        machine.fire(id, TaskTransition.CLOSED_BY_OPERATOR, TransitionRequest.by("operator1").reason("связь недоступна"));
    }

    long audit(UUID id, String action) {
        return system.appCount("select count(*) from audit_log where task_id = ? and action = ?", id, action);
    }
}
