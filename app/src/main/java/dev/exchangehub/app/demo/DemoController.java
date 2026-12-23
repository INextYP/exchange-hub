package dev.exchangehub.app.demo;

import dev.exchangehub.app.audit.AuditEntry;
import dev.exchangehub.app.audit.AuditLog;
import dev.exchangehub.app.common.ApiException;
import dev.exchangehub.app.common.IdGenerator;
import dev.exchangehub.app.identity.CurrentUser;
import dev.exchangehub.app.tasks.Task;
import dev.exchangehub.app.tasks.Tasks;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;

/**
 * {@code /api/demo/*} (contract tag {@code demo}): the emulator's admin API behind the operator's session and one-button
 * scenarios. Roles are in the identity security configuration; every change is audited with the operator as actor.
 */
@RestController
@org.springframework.context.annotation.Profile("demo") // H24: no demo beans at all without the demo profile; DEMO_ENABLED is the second layer
@RequestMapping("/api/demo")
class DemoController {

    private final DemoProperties props;
    private final EmulatorAdmin emulator;
    private final Tasks tasks;
    private final AuditLog audit;
    private final IdGenerator ids;

    DemoController(DemoProperties props, EmulatorAdmin emulator, Tasks tasks, AuditLog audit, IdGenerator ids) {
        this.props = props;
        this.emulator = emulator;
        this.tasks = tasks;
        this.audit = audit;
        this.ids = ids;
    }

    private void enabled() {
        if (!props.enabled()) {
            throw new ApiException(HttpStatus.NOT_FOUND, "DEMO_DISABLED", "Demo features are switched off (DEMO_ENABLED=false)");
        }
    }

    @GetMapping("/faults")
    JsonNode faults() {
        enabled();
        return emulator.faults();
    }

    @PutMapping("/faults")
    JsonNode setFaults(Authentication auth, @RequestBody(required = false) Map<String, Object> body) {
        enabled();
        if (body == null) {
            throw ApiException.malformed("Request body is required");
        }
        JsonNode applied = emulator.setFaults(body);
        audit.record(AuditEntry.of(CurrentUser.of(auth).username(), "DEMO_FAULTS_SET").withDetails(Map.of("requested", body)));
        return applied;
    }

    @PostMapping("/faults/reset")
    JsonNode resetFaults(Authentication auth) {
        enabled();
        JsonNode applied = emulator.resetFaults();
        audit.record(AuditEntry.of(CurrentUser.of(auth).username(), "DEMO_FAULTS_RESET"));
        return applied;
    }

    @PostMapping("/tasks/{taskId}/forget")
    ResponseEntity<Void> forget(Authentication auth, @PathVariable UUID taskId) {
        enabled();
        Task t = tasks.find(taskId).orElseThrow(() -> ApiException.notFound("Task not found"));
        if (!emulator.forget(t.operationKey())) {
            throw ApiException.notFound("The emulator does not know this operation");
        }
        audit.record(AuditEntry.of(CurrentUser.of(auth).username(), "DEMO_FORGET").withTask(taskId));
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/inject-garbage")
    ResponseEntity<Void> injectGarbage(Authentication auth) {
        enabled();
        emulator.injectGarbage();
        audit.record(AuditEntry.of(CurrentUser.of(auth).username(), "DEMO_INJECT_GARBAGE"));
        return ResponseEntity.status(HttpStatus.ACCEPTED).build();
    }

    @GetMapping("/tasks/{taskId}/executions")
    Map<String, Object> executions(@PathVariable UUID taskId) {
        enabled();
        Task t = tasks.find(taskId).orElseThrow(() -> ApiException.notFound("Task not found"));
        JsonNode e = emulator.executions(t.operationKey());
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("operationKey", t.operationKey().toString());
        out.put("executionCount", e.path("executionCount").asLong(0));
        out.put("submissions", e.path("submissions").asLong(0));
        out.put("executedAt", e.path("executedAt").isNull() || e.path("executedAt").isMissingNode() ? null : e.path("executedAt").asString());
        return out;
    }

    @GetMapping("/scenarios")
    List<Map<String, Object>> scenarios() {
        enabled();
        return DemoScenarios.all().stream().map(s -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", s.id());
            m.put("title", s.title());
            m.put("decision", s.decision());
            m.put("description", s.description());
            m.put("watch", s.watch());
            return m;
        }).toList();
    }

    @PostMapping("/scenarios/{scenarioId}/run")
    Map<String, Object> run(Authentication auth, @PathVariable String scenarioId) {
        enabled();
        DemoScenarios.Scenario s = DemoScenarios.find(scenarioId)
                .orElseThrow(() -> ApiException.notFound("Unknown scenario " + scenarioId));
        // a clean state first: the switch of the previous scenario must not leak into this one
        JsonNode faults = emulator.resetFaults();
        UUID taskId = null;
        try {
            if (!s.faults().isEmpty()) {
                Map<String, Object> f = new LinkedHashMap<>(s.faults());
                if (f.containsKey("loseResponseDelayMs")) {
                    // H25: derived from the configured read timeout, never a fixed number
                    f.put("loseResponseDelayMs", emulator.readTimeout().toMillis() + DemoScenarios.LOSE_RESPONSE_MARGIN_MS);
                }
                faults = emulator.setFaults(f);
            }
            if (s.createsTask()) {
                String reference = "DEMO-" + s.id().substring(0, 4) + "-" + ids.next().toString().substring(0, 6).toUpperCase();
                taskId = tasks.createOnBehalf(DemoScenarios.DEMO_INITIATOR, CurrentUser.of(auth).username(), s.id(),
                        DemoScenarios.taskType(), reference, DemoScenarios.taskAmount(), "Демо-сценарий " + s.id()).id();
            } else {
                emulator.injectGarbage();
            }
        } catch (RuntimeException e) {
            // the scenario did not start: do not leave the emulator failing for every real task
            try {
                emulator.resetFaults();
            } catch (RuntimeException reset) {
                e.addSuppressed(reset);
            }
            throw e;
        }
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("scenarioId", s.id());
        details.put("taskId", taskId == null ? null : taskId.toString());
        details.put("faults", faults);
        audit.record(AuditEntry.of(CurrentUser.of(auth).username(), "DEMO_SCENARIO_RUN").withTask(taskId).withDetails(details));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("scenarioId", s.id());
        out.put("taskId", taskId == null ? null : taskId.toString());
        out.put("faults", faults);
        out.put("message", s.message());
        return out;
    }
}
