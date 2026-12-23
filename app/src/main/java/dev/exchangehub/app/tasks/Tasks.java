package dev.exchangehub.app.tasks;

import dev.exchangehub.app.tasks.internal.TaskRepository;
import dev.exchangehub.app.tasks.internal.UserStatusMapper;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** Read access to tasks for other modules. Changes go through {@link TaskStateMachine} only. */
@Service
public class Tasks {

    private final TaskRepository repo;

    Tasks(TaskRepository repo) {
        this.repo = repo;
    }

    /** The plain-language status of a task, the same one the initiator sees (spec §4.1). */
    public UserStatusView userStatus(Task task) {
        return UserStatusMapper.of(task);
    }

    @Transactional(readOnly = true)
    public Optional<Task> find(UUID id) {
        return repo.find(id);
    }

    /** The tasks a reconciliation run looks at (spec §8), in a deterministic order, at most {@code limit}. */
    @Transactional(readOnly = true)
    public java.util.List<Task> reconciliationScope(java.time.Instant finalSince, int limit) {
        return repo.reconciliationScope(finalSince, limit);
    }

    /**
     * Row lock on the task for the rest of the caller's transaction. Used by transactions that must take the task lock
     * before any other lock (the dispatcher records an outcome task first, outbox second, like every transition does).
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public Optional<Task> lock(UUID id) {
        return repo.lock(id);
    }
}
