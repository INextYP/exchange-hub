package dev.exchangehub.app.operator.internal;

import dev.exchangehub.app.common.ApiException;
import dev.exchangehub.app.identity.CurrentUser;
import dev.exchangehub.app.tasks.Task;
import dev.exchangehub.app.tasks.TaskTransition;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** {@code POST /api/operator/tasks/{id}/retry|close|resolve-discrepancy|acknowledge-rejection}. OPERATOR only, by the security rules. */
@RestController
@RequestMapping("/api/operator/tasks/{taskId}")
class OperatorActionController {

    record RetryRequest(Long expectedVersion, String comment) { }

    record CloseRequest(Long expectedVersion, String reason) { }

    record ResolveRequest(Long expectedVersion, String resolution, String comment) { }

    record AcknowledgeRequest(Long expectedVersion, String comment) { }

    private final OperatorActions actions;
    private final TaskCard card;

    OperatorActionController(OperatorActions actions, TaskCard card) {
        this.actions = actions;
        this.card = card;
    }

    @PostMapping("/retry")
    ResponseEntity<Map<String, Object>> retry(Authentication auth, @PathVariable UUID taskId, @RequestBody(required = false) RetryRequest body) {
        RetryRequest b = body == null ? new RetryRequest(null, null) : body;
        List<ApiException.FieldError> errors = new ArrayList<>();
        long version = version(b.expectedVersion(), errors);
        String comment = b.comment() == null || b.comment().isBlank() ? null : b.comment().strip();
        if (comment != null && comment.length() > 500) {
            errors.add(new ApiException.FieldError("comment", "must be at most 500 characters"));
        }
        fail(errors);
        Task t = actions.retry(taskId, CurrentUser.of(auth).username(), version, comment);
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(card.of(t, true));
    }

    @PostMapping("/close")
    Map<String, Object> close(Authentication auth, @PathVariable UUID taskId, @RequestBody(required = false) CloseRequest body) {
        CloseRequest b = body == null ? new CloseRequest(null, null) : body;
        List<ApiException.FieldError> errors = new ArrayList<>();
        long version = version(b.expectedVersion(), errors);
        String reason = text(b.reason(), "reason", errors);
        fail(errors);
        return done(actions.act(taskId, TaskTransition.CLOSED_BY_OPERATOR, CurrentUser.of(auth).username(), version, reason));
    }

    @PostMapping("/resolve-discrepancy")
    Map<String, Object> resolve(Authentication auth, @PathVariable UUID taskId, @RequestBody(required = false) ResolveRequest body) {
        ResolveRequest b = body == null ? new ResolveRequest(null, null, null) : body;
        List<ApiException.FieldError> errors = new ArrayList<>();
        long version = version(b.expectedVersion(), errors);
        String comment = text(b.comment(), "comment", errors);
        TaskTransition transition = null;
        if (b.resolution() != null) {
            transition = switch (b.resolution()) {
                case "ACCEPT_EXTERNAL_RESULT" -> TaskTransition.EXTERNAL_RESULT_ACCEPTED;
                case "KEEP_CLOSED" -> TaskTransition.KEPT_CLOSED;
                case "ACKNOWLEDGE" -> TaskTransition.DISCREPANCY_RESOLVED;
                default -> null;
            };
        }
        if (transition == null) {
            errors.add(new ApiException.FieldError("resolution", "must be ACCEPT_EXTERNAL_RESULT, KEEP_CLOSED or ACKNOWLEDGE"));
        }
        fail(errors);
        return done(actions.act(taskId, transition, CurrentUser.of(auth).username(), version, comment));
    }

    @PostMapping("/acknowledge-rejection")
    Map<String, Object> acknowledgeRejection(Authentication auth, @PathVariable UUID taskId, @RequestBody(required = false) AcknowledgeRequest body) {
        AcknowledgeRequest b = body == null ? new AcknowledgeRequest(null, null) : body;
        List<ApiException.FieldError> errors = new ArrayList<>();
        long version = version(b.expectedVersion(), errors);
        String comment = text(b.comment(), "comment", errors);
        fail(errors);
        return done(actions.act(taskId, TaskTransition.REJECTION_ACKNOWLEDGED_BY_OPERATOR, CurrentUser.of(auth).username(), version, comment));
    }

    /** The card is read after the action's transaction has committed, so it shows the attempts and the audit as they are now. */
    private Map<String, Object> done(Task changed) {
        return card.of(changed, true);
    }

    private static long version(Long v, List<ApiException.FieldError> errors) {
        if (v == null) {
            errors.add(new ApiException.FieldError("expectedVersion", "is required"));
            return -1;
        }
        return v;
    }

    private static String text(String s, String field, List<ApiException.FieldError> errors) {
        String v = s == null ? "" : s.strip();
        if (v.length() < 5 || v.length() > 500) {
            errors.add(new ApiException.FieldError(field, "must be 5 to 500 characters"));
        }
        return v;
    }

    private static void fail(List<ApiException.FieldError> errors) {
        if (!errors.isEmpty()) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "VALIDATION_FAILED", "Validation failed", errors);
        }
    }
}
