package dev.exchangehub.app.reconciliation;

import dev.exchangehub.app.common.ApiException;
import dev.exchangehub.app.identity.CurrentUser;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** Roles are enforced in {@code SecurityConfig}: reading for OPERATOR and SUPERVISOR, everything else for OPERATOR. */
@RestController
@RequestMapping("/api/reconciliation")
class ReconciliationController {

    private final Reconciliations service;

    ReconciliationController(Reconciliations service) {
        this.service = service;
    }

    @PostMapping("/runs")
    @ResponseStatus(HttpStatus.ACCEPTED)
    ReconciliationViews.Run start(Authentication auth) {
        return service.start(CurrentUser.of(auth).username());
    }

    @GetMapping("/runs/latest")
    ReconciliationViews.State latest() {
        return service.latest();
    }

    @PostMapping("/items/{itemId}/actions")
    ReconciliationViews.Item act(Authentication auth, @PathVariable UUID itemId, @RequestBody Map<String, Object> body) {
        Object action = body.get("action");
        Object version = body.get("expectedVersion");
        Object comment = body.get("comment");
        if (!(action instanceof String a) || !(version instanceof Number v)) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "VALIDATION_FAILED", "action and expectedVersion are required",
                    List.of(new ApiException.FieldError("action", "required"), new ApiException.FieldError("expectedVersion", "required")));
        }
        return service.act(CurrentUser.of(auth).username(), itemId, a, v.longValue(), comment instanceof String c ? c : null);
    }
}
