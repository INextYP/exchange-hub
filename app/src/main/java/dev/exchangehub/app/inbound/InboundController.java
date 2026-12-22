package dev.exchangehub.app.inbound;

import dev.exchangehub.app.common.ApiException;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** {@code POST /api/inbound/results}: raw bytes of any content type, no session, no CSRF, HMAC instead (ADR-0006). */
@RestController
@RequestMapping("/api/inbound")
class InboundController {

    private final InboundReceiver receiver;
    private final InboundProperties props;

    InboundController(InboundReceiver receiver, InboundProperties props) {
        this.receiver = receiver;
        this.props = props;
    }

    @PostMapping("/results")
    Map<String, String> receive(HttpServletRequest request) {
        int limit = props.maxAcceptedBytes();
        if (request.getContentLengthLong() > limit) {
            throw tooLarge();
        }
        byte[] body;
        try {
            body = request.getInputStream().readNBytes(limit + 1);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        if (body.length > limit) {
            throw tooLarge();
        }
        return Map.of("status", receiver.receive(body, request.getContentType(), request.getHeader("X-Timestamp"),
                request.getHeader("X-Signature"), request.getRemoteAddr()).status());
    }

    private static ApiException tooLarge() {
        return new ApiException(HttpStatus.CONTENT_TOO_LARGE, "PAYLOAD_TOO_LARGE", "Body is larger than 1 MB; it is not stored");
    }
}
