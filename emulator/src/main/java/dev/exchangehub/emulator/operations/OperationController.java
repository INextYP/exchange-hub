package dev.exchangehub.emulator.operations;

import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.json.JsonMapper;

/** Operations API of the external system (contract {@code emulator.openapi.yaml}). Bodies are parsed by hand so that every malformed input is a 400 Problem. */
@RestController
@RequestMapping("/api/v1/operations")
public class OperationController {

    private final OperationService service;
    private final JsonMapper mapper;

    public OperationController(OperationService service, JsonMapper mapper) {
        this.service = service;
        this.mapper = mapper;
    }

    @PostMapping
    public ResponseEntity<String> submit(@RequestHeader(name = "X-Attempt-Id", required = false) String attemptId,
            @RequestBody(required = false) String body) {
        OperationService.Answer a = service.submit(attemptId, body == null ? "" : body);
        return json(a.status(), mapper.writeValueAsString(a.body()));
    }

    @GetMapping("/{operationKey}")
    public ResponseEntity<String> status(@RequestHeader(name = "X-Attempt-Id", required = false) String attemptId,
            @PathVariable String operationKey) {
        return json(200, mapper.writeValueAsString(service.status(attemptId, operationKey)));
    }

    @PostMapping("/status-batch")
    public ResponseEntity<String> batch(@RequestHeader(name = "X-Attempt-Id", required = false) String attemptId,
            @RequestBody(required = false) String body) {
        return json(200, mapper.writeValueAsString(service.statusBatch(attemptId, body == null ? "" : body)));
    }

    static ResponseEntity<String> json(int status, String body) {
        return ResponseEntity.status(status).contentType(MediaType.APPLICATION_JSON).body(body);
    }
}
