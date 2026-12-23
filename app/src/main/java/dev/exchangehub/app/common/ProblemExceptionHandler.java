package dev.exchangehub.app.common;

import jakarta.servlet.http.HttpServletRequest;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.ErrorResponse;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

/** Every API error is Problem Details with {@code code}; nothing leaks a stack trace. */
@RestControllerAdvice
class ProblemExceptionHandler {

    private static final Logger LOG = LoggerFactory.getLogger(ProblemExceptionHandler.class);

    /** Without the {@code demo} profile the demo beans do not exist at all (H24), so /api/demo/** has no handler here. */
    private final boolean demoProfile;

    ProblemExceptionHandler(Environment env) {
        this.demoProfile = env.acceptsProfiles(Profiles.of("demo"));
    }

    @ExceptionHandler(ApiException.class)
    ResponseEntity<Map<String, Object>> api(ApiException e, HttpServletRequest req) {
        return Problems.response(e.status(), e.code(), e.getMessage(), req.getRequestURI(), e.errors());
    }

    @ExceptionHandler({HttpMessageNotReadableException.class, MethodArgumentTypeMismatchException.class})
    ResponseEntity<Map<String, Object>> malformed(Exception e, HttpServletRequest req) {
        return Problems.response(HttpStatus.BAD_REQUEST, "MALFORMED_REQUEST", "Request cannot be parsed", req.getRequestURI(), null);
    }

    @ExceptionHandler(DataAccessException.class)
    ResponseEntity<Map<String, Object>> data(DataAccessException e, HttpServletRequest req) {
        LOG.error("database error on {}", req.getRequestURI(), e);
        return Problems.response(HttpStatus.INTERNAL_SERVER_ERROR, "INTERNAL_ERROR", "Internal error", req.getRequestURI(), null);
    }

    @ExceptionHandler(Exception.class)
    ResponseEntity<Map<String, Object>> other(Exception e, HttpServletRequest req) throws Exception {
        if (e instanceof org.springframework.security.core.AuthenticationException
                || e instanceof org.springframework.security.access.AccessDeniedException) {
            throw e; // handled by the security filter chain
        }
        if (e instanceof ErrorResponse er && er.getStatusCode().is4xxClientError()) {
            // Spring MVC's own client errors (404, 405, 406, 415, missing header or parameter, ...): keep status and headers
            if (!demoProfile && req.getRequestURI().startsWith("/api/demo/")) {
                // H24: the demo routes are not even loaded without the demo profile; keep the contract's answer (404 DEMO_DISABLED)
                // for any method instead of Spring's 404 or 405 of the static resource handler
                return Problems.response(HttpStatus.NOT_FOUND, "DEMO_DISABLED", "Demo mode is disabled", req.getRequestURI(), null);
            }
            HttpStatus status = HttpStatus.valueOf(er.getStatusCode().value());
            ResponseEntity.BodyBuilder b = ResponseEntity.status(status).contentType(Problems.PROBLEM_JSON);
            er.getHeaders().forEach((name, values) -> {
                if (!"Content-Type".equalsIgnoreCase(name)) {
                    b.header(name, values.toArray(String[]::new));
                }
            });
            return b.body(Problems.body(status, codeFor(status), status.getReasonPhrase(), req.getRequestURI(), null));
        }
        LOG.error("unhandled error on {}", req.getRequestURI(), e);
        return Problems.response(HttpStatus.INTERNAL_SERVER_ERROR, "INTERNAL_ERROR", "Internal error", req.getRequestURI(), null);
    }

    private static String codeFor(HttpStatus status) {
        return switch (status) {
            case NOT_FOUND -> "NOT_FOUND";
            case METHOD_NOT_ALLOWED -> "METHOD_NOT_ALLOWED";
            case NOT_ACCEPTABLE -> "NOT_ACCEPTABLE";
            case UNSUPPORTED_MEDIA_TYPE -> "UNSUPPORTED_MEDIA_TYPE";
            case CONTENT_TOO_LARGE -> "PAYLOAD_TOO_LARGE";
            default -> "MALFORMED_REQUEST";
        };
    }
}
