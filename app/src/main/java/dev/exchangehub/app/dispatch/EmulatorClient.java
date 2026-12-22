package dev.exchangehub.app.dispatch;

import dev.exchangehub.app.tasks.Task;
import java.io.IOException;
import java.net.ConnectException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpConnectTimeoutException;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.channels.UnresolvedAddressException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The HTTP calls to the external system (contract {@code emulator.openapi.yaml}). It only reports what happened as a
 * {@link CallResult}; deciding what that means is the classifiers' job. Calls run outside any database transaction.
 */
@Component
class EmulatorClient {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final EmulatorProperties props;
    private final HttpClient http;
    private final String base;

    EmulatorClient(EmulatorProperties props) {
        this.props = props;
        this.http = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).connectTimeout(props.connectTimeout()).build();
        String b = props.baseUrl();
        this.base = b.endsWith("/") ? b.substring(0, b.length() - 1) : b;
    }

    CallResult submit(Task task, UUID attemptId) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("reference", task.reference());
        payload.put("amount", task.amount() == null ? null : task.amount().toPlainString());
        payload.put("comment", task.comment());
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("operationKey", task.operationKey());
        body.put("attemptId", attemptId);
        body.put("operationType", task.operationType().name());
        body.put("payload", payload);
        HttpRequest rq = request("/api/v1/operations", attemptId)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(body))).build();
        return send(rq);
    }

    CallResult status(UUID operationKey, UUID attemptId) {
        return send(request("/api/v1/operations/" + operationKey, attemptId).GET().build());
    }

    CallResult statusBatch(java.util.Collection<UUID> operationKeys, UUID attemptId) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("operationKeys", operationKeys);
        HttpRequest rq = request("/api/v1/operations/status-batch", attemptId)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(body))).build();
        return send(rq);
    }

    private HttpRequest.Builder request(String path, UUID attemptId) {
        return HttpRequest.newBuilder(URI.create(base + path)).timeout(props.readTimeout())
                .header("Accept", "application/json")
                .header("X-Client-Token", props.clientToken())
                .header("X-Attempt-Id", attemptId.toString());
    }

    private CallResult send(HttpRequest rq) {
        try {
            HttpResponse<String> r = http.send(rq, HttpResponse.BodyHandlers.ofString());
            Integer retryAfter = r.headers().firstValue("Retry-After").map(EmulatorClient::seconds).orElse(null);
            return new CallResult.Response(r.statusCode(), retryAfter, parse(r.body()));
        } catch (HttpConnectTimeoutException | ConnectException | UnresolvedAddressException e) {
            return new CallResult.NotSent(e.getClass().getSimpleName() + ": " + e.getMessage());
        } catch (HttpTimeoutException e) {
            return new CallResult.NoAnswer("read timeout: " + e.getMessage());
        } catch (IOException e) {
            return new CallResult.NoAnswer(e.getClass().getSimpleName() + ": " + e.getMessage());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return new CallResult.NoAnswer("interrupted");
        }
    }

    private static JsonNode parse(String body) {
        if (body == null || body.isBlank()) {
            return null;
        }
        try {
            return JSON.readTree(body);
        } catch (RuntimeException e) {
            return null; // a non-JSON body (a proxy error page) carries no information we could use
        }
    }

    private static Integer seconds(String v) {
        try {
            return Integer.valueOf(v.trim());
        } catch (NumberFormatException e) {
            return null; // HTTP-date form is not sent by the external system; the computed pause applies
        }
    }
}
