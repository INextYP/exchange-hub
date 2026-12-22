package dev.exchangehub.app.operator.internal;

import dev.exchangehub.app.common.ApiException;
import dev.exchangehub.app.dispatch.DispatchHistory;
import dev.exchangehub.app.tasks.Task;
import dev.exchangehub.app.tasks.TaskStateMachine;
import dev.exchangehub.app.tasks.TaskTransition;
import dev.exchangehub.app.tasks.Tasks;
import dev.exchangehub.app.tasks.TransitionRequest;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The operator's changes to a task. Each one is a single transaction: the task row is locked first, the checks run under that
 * lock, and the change goes through {@link TaskStateMachine#fire}, which checks the version, the allowed state and writes the
 * audit entry in the same transaction. The role (OPERATOR) is enforced by the security configuration for the whole route.
 */
@Service
class OperatorActions {

    private final Tasks tasks;
    private final TaskStateMachine machine;
    private final DispatchHistory history;

    OperatorActions(Tasks tasks, TaskStateMachine machine, DispatchHistory history) {
        this.tasks = tasks;
        this.machine = machine;
        this.history = history;
    }

    /**
     * T12. A task whose attempt is running right now is refused ({@code ATTEMPT_IN_FLIGHT}): checked under the task lock, so a
     * dispatcher cannot claim the record between the check and the transition. A stale version or a wrong state is reported
     * first, by the state machine, as it is the more useful answer.
     */
    @Transactional
    public Task retry(UUID taskId, String actor, long expectedVersion, String comment) {
        Task t = tasks.lock(taskId).orElseThrow(() -> ApiException.notFound("Task not found"));
        if (t.version() == expectedVersion && TaskTransition.MANUAL_RETRY.allowedFrom().contains(t.state())) {
            history.requireNoAttemptInFlight(taskId);
        }
        return machine.fire(taskId, TaskTransition.MANUAL_RETRY, request(actor, expectedVersion, comment));
    }

    @Transactional
    public Task act(UUID taskId, TaskTransition transition, String actor, long expectedVersion, String reason) {
        return machine.fire(taskId, transition, request(actor, expectedVersion, reason));
    }

    private static TransitionRequest request(String actor, long expectedVersion, String reason) {
        TransitionRequest rq = TransitionRequest.by(actor).expectedVersion(expectedVersion);
        return reason == null ? rq : rq.reason(reason);
    }
}
