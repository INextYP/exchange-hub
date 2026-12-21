package dev.exchangehub.emulator.common;

import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.node.ObjectNode;
import tools.jackson.databind.json.JsonMapper;

/** Problem Details (application/problem+json with {@code code}) for every error the emulator answers. */
@RestControllerAdvice
public class Problems {

    private static final Logger log = LoggerFactory.getLogger(Problems.class);
    public static final String CONTENT_TYPE = "application/problem+json";

    private final JsonMapper mapper;

    public Problems(JsonMapper mapper) {
        this.mapper = mapper;
    }

    public String body(int status, String code, String detail) {
        ObjectNode n = mapper.createObjectNode();
        n.put("type", "about:blank");
        n.put("title", code);
        n.put("status", status);
        n.put("detail", detail);
        n.put("code", code);
        return mapper.writeValueAsString(n);
    }

    @ExceptionHandler(ApiException.class)
    public ResponseEntity<String> handle(ApiException e) {
        HttpHeaders h = new HttpHeaders();
        h.setContentType(MediaType.parseMediaType(CONTENT_TYPE));
        e.headers().forEach(h::set);
        return new ResponseEntity<>(body(e.status(), e.code(), e.getMessage()), h, e.status());
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<String> unexpected(Exception e) {
        log.error("unexpected error", e);
        return handle(new ApiException(500, "INTERNAL_ERROR", "internal error"));
    }
}
