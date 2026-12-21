package dev.exchangehub.emulator.common;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.ErrorResponse;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Problem Details (application/problem+json with {@code code}) for every error the emulator answers. Framework
 * errors keep their own status (404, 405, 415 ...); only unexpected exceptions are 500.
 */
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
        return respond(e.status(), e.code(), e.getMessage(), e.headers());
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<String> other(Exception e) {
        if (e instanceof ErrorResponse er) {
            HttpStatusCode status = er.getStatusCode();
            HttpHeaders headers = er.getHeaders();
            ResponseEntity<String> r = respond(status.value(), codeOf(status), String.valueOf(er.getBody().getDetail()), java.util.Map.of());
            HttpHeaders merged = new HttpHeaders();
            merged.putAll(r.getHeaders());
            headers.forEach(merged::putIfAbsent);
            return new ResponseEntity<>(r.getBody(), merged, status);
        }
        log.error("unexpected error", e);
        return respond(500, "INTERNAL_ERROR", "internal error", java.util.Map.of());
    }

    private ResponseEntity<String> respond(int status, String code, String detail, java.util.Map<String, String> extra) {
        HttpHeaders h = new HttpHeaders();
        h.setContentType(MediaType.parseMediaType(CONTENT_TYPE));
        extra.forEach(h::set);
        return new ResponseEntity<>(body(status, code, detail), h, status);
    }

    private static String codeOf(HttpStatusCode status) {
        HttpStatus s = HttpStatus.resolve(status.value());
        if (s == null) {
            return "HTTP_" + status.value();
        }
        return switch (s) {
            case BAD_REQUEST -> "BAD_REQUEST";
            case NOT_FOUND -> "NOT_FOUND";
            case METHOD_NOT_ALLOWED -> "METHOD_NOT_ALLOWED";
            case NOT_ACCEPTABLE -> "NOT_ACCEPTABLE";
            case UNSUPPORTED_MEDIA_TYPE -> "UNSUPPORTED_MEDIA_TYPE";
            default -> s.name();
        };
    }
}
