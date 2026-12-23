package dev.exchangehub.app.common;

import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import tools.jackson.databind.json.JsonMapper;

/** Builds RFC 9457 bodies with the extra {@code code} field (spec §12). */
public final class Problems {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    public static final MediaType PROBLEM_JSON = MediaType.APPLICATION_PROBLEM_JSON;

    private Problems() { }

    public static Map<String, Object> body(HttpStatus status, String code, String detail, String path,
                                           List<ApiException.FieldError> errors) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("type", "about:blank");
        m.put("title", status.getReasonPhrase());
        m.put("status", status.value());
        m.put("detail", detail);
        m.put("instance", path);
        m.put("code", code);
        if (errors != null && !errors.isEmpty()) {
            m.put("errors", errors);
        }
        return m;
    }

    public static ResponseEntity<Map<String, Object>> response(HttpStatus status, String code, String detail, String path,
                                                              List<ApiException.FieldError> errors) {
        return ResponseEntity.status(status).contentType(PROBLEM_JSON).body(body(status, code, detail, path, errors));
    }

    public static ResponseEntity<Map<String, Object>> response(ApiException e, String path) {
        Map<String, Object> body = body(e.status(), e.code(), e.getMessage(), path, e.errors());
        body.putAll(e.extensions());
        return ResponseEntity.status(e.status()).contentType(PROBLEM_JSON).body(body);
    }

    /** For code that runs outside Spring MVC (security filters). */
    public static void write(HttpServletResponse response, HttpStatus status, String code, String detail, String path) throws IOException {
        response.setStatus(status.value());
        response.setContentType(PROBLEM_JSON_UTF8);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.getWriter().write(JSON.writeValueAsString(body(status, code, detail, path, List.of())));
    }

    private static final String PROBLEM_JSON_UTF8 = "application/problem+json;charset=UTF-8";
}
