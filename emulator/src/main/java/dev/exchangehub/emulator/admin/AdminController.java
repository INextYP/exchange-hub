package dev.exchangehub.emulator.admin;

import dev.exchangehub.emulator.common.ApiException;
import dev.exchangehub.emulator.faults.FaultConfig;
import dev.exchangehub.emulator.faults.FaultService;
import dev.exchangehub.emulator.operations.PayloadCodec;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/** Admin API (contract {@code /api/v1/admin/**}); the token is checked by {@code TokenAuthFilter}. */
@RestController
@RequestMapping("/api/v1/admin")
public class AdminController {

    private final FaultService faults;
    private final AdminService admin;
    private final JsonMapper mapper;

    public AdminController(FaultService faults, AdminService admin, JsonMapper mapper) {
        this.faults = faults;
        this.admin = admin;
        this.mapper = mapper;
    }

    @GetMapping("/faults")
    public ResponseEntity<String> getFaults() {
        return json(200, faults.get().toJson(mapper));
    }

    @PutMapping("/faults")
    public ResponseEntity<String> setFaults(@RequestBody(required = false) String body) {
        FaultConfig c = faults.put(faults.parse(parse(body)));
        return json(200, c.toJson(mapper));
    }

    @PostMapping("/faults/reset")
    public ResponseEntity<String> resetFaults() {
        return json(200, faults.reset().toJson(mapper));
    }

    @GetMapping("/operations/{operationKey}/executions")
    public ResponseEntity<String> executions(@PathVariable String operationKey) {
        return json(200, admin.executionCount(PayloadCodec.parseUuid(operationKey, "operationKey")));
    }

    @GetMapping("/stats")
    public ResponseEntity<String> stats() {
        return json(200, admin.stats());
    }

    @PostMapping("/inject/garbage")
    public ResponseEntity<Void> garbage() {
        admin.injectGarbage();
        return ResponseEntity.accepted().build();
    }

    @DeleteMapping("/operations/{operationKey}")
    public ResponseEntity<Void> forget(@PathVariable String operationKey) {
        if (!admin.forget(PayloadCodec.parseUuid(operationKey, "operationKey"))) {
            return ResponseEntity.notFound().build();
        }
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/seed")
    public ResponseEntity<String> seed(@RequestBody(required = false) String body) {
        ObjectNode n = mapper.createObjectNode();
        n.put("created", admin.seed(parse(body)));
        return json(201, n);
    }

    private JsonNode parse(String body) {
        try {
            return mapper.readTree(body == null ? "" : body);
        } catch (RuntimeException e) {
            throw ApiException.badRequest("request body is not valid JSON");
        }
    }

    private ResponseEntity<String> json(int status, JsonNode n) {
        return ResponseEntity.status(status).contentType(MediaType.APPLICATION_JSON).body(mapper.writeValueAsString(n));
    }
}
