package dev.exchangehub.app.tasks;

import dev.exchangehub.app.tasks.internal.TaskRepository;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Read access to tasks for other modules. Changes go through {@link TaskStateMachine} only. */
@Service
public class Tasks {

    private final TaskRepository repo;

    Tasks(TaskRepository repo) {
        this.repo = repo;
    }

    @Transactional(readOnly = true)
    public Optional<Task> find(UUID id) {
        return repo.find(id);
    }
}
