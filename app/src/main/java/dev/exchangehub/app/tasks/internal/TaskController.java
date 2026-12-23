package dev.exchangehub.app.tasks.internal;

import dev.exchangehub.app.common.ApiException;
import dev.exchangehub.app.identity.CurrentUser;
import dev.exchangehub.app.tasks.Task;
import dev.exchangehub.app.tasks.TaskState;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** {@code /api/tasks*}. Role rules are in the identity security configuration; ownership is checked in the service. */
@RestController
@RequestMapping("/api/tasks")
class TaskController {

    private final TaskService service;

    TaskController(TaskService service) {
        this.service = service;
    }

    static TaskDtos.TaskView view(Task t, List<TaskDtos.TimelineItem> timeline) {
        return new TaskDtos.TaskView(t.id(), t.operationType().name(), t.reference(),
                t.amount() == null ? null : t.amount().toPlainString(), t.comment(), t.initiator(), t.state().name(),
                UserStatusMapper.of(t), t.attentionRequired(), t.discrepancy(), t.rejectionAckByInitiator(),
                t.rejectionAckByOperator(), t.resultCode(), t.resultMessage(), t.completedAt(), t.createdAt(), t.updatedAt(),
                t.version(), t.demoScenario(), timeline);
    }

    @PostMapping
    ResponseEntity<TaskDtos.CreateTaskResponse> create(Authentication auth, @RequestHeader("Idempotency-Key") UUID key,
                                                       @RequestBody(required = false) TaskDtos.TaskInput input) {
        TaskService.Created c = service.create(CurrentUser.of(auth), key, input);
        var body = new TaskDtos.CreateTaskResponse(view(c.task(), service.timeline(c.task().id())), c.replayed(), c.similar());
        return ResponseEntity.status(c.replayed() ? HttpStatus.OK : HttpStatus.CREATED).body(body);
    }

    @PostMapping("/similar")
    List<TaskDtos.SimilarTaskHint> similar(Authentication auth, @RequestBody(required = false) TaskDtos.TaskInput input) {
        return service.similar(CurrentUser.of(auth), input);
    }

    @GetMapping
    TaskDtos.TaskPage list(Authentication auth,
                           @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "20") int size,
                           @RequestParam(required = false) List<TaskState> state,
                           @RequestParam(required = false) String operationType,
                           @RequestParam(required = false) String initiator,
                           @RequestParam(defaultValue = "false") boolean actionRequired,
                           @RequestParam(required = false) Boolean attentionRequired,
                           @RequestParam(required = false) Boolean discrepancy,
                           @RequestParam(required = false) String q,
                           @RequestParam(required = false) Instant createdFrom,
                           @RequestParam(required = false) Instant createdTo,
                           @RequestParam(required = false) String sort) {
        if (page < 0 || size < 1 || size > 100 || (q != null && q.length() > 64)) {
            throw ApiException.malformed("invalid paging or filter");
        }
        if (operationType != null) {
            try {
                dev.exchangehub.app.tasks.OperationType.valueOf(operationType);
            } catch (IllegalArgumentException e) {
                throw ApiException.malformed("unknown operationType");
            }
        }
        return service.list(CurrentUser.of(auth), new TaskService.Filter(state, operationType, initiator, actionRequired,
                attentionRequired, discrepancy, q, createdFrom, createdTo, sort), page, size);
    }

    @GetMapping("/{taskId}")
    TaskDtos.TaskView get(Authentication auth, @PathVariable UUID taskId) {
        Task t = service.get(CurrentUser.of(auth), taskId);
        return view(t, service.timeline(taskId));
    }

    @PostMapping("/{taskId}/acknowledge")
    TaskDtos.TaskView acknowledge(Authentication auth, @PathVariable UUID taskId, @RequestBody(required = false) TaskDtos.AcknowledgeRequest body) {
        Task t = service.acknowledge(CurrentUser.of(auth), taskId, body == null ? null : body.expectedVersion());
        return view(t, service.timeline(taskId));
    }
}
