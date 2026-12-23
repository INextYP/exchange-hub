package dev.exchangehub.app.demo;

import dev.exchangehub.app.common.ApiException;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The emulator's admin API ({@code /api/v1/admin/*}, contract {@code emulator.openapi.yaml}). Everything that is not
 * an answer the caller can use becomes a Problem: unreachable or rejecting emulator is 503, a refused switch is 400.
 */
@Component
@org.springframework.context.annotation.Profile("demo") // H24: no demo beans at all without the demo profile; DEMO_ENABLED is the second layer
class EmulatorAdmin {

    /** A usable answer: status and parsed JSON body (null when empty or not JSON). */
    record Answer(int status, JsonNode json) { }

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final DemoEmulatorProperties props;
    private final HttpClient http;
    private final String base;

    /** The read timeout of the app's emulator calls; the LOST_RESPONSE scenario derives its delay from it (H25). */
    java.time.Duration readTimeout() {
        return props.readTimeout();
    }

    EmulatorAdmin(DemoEmulatorProperties props) {
        this.props = props;
        this.http = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).connectTimeout(props.connectTimeout()).build();
        String b = props.baseUrl();
        this.base = b.endsWith("/") ? b.substring(0, b.length() - 1) : b;
    }

    JsonNode faults() {
        return okBody(call("GET", "/faults", null));
    }

    JsonNode setFaults(Map<String, Object> faults) {
        return okBody(call("PUT", "/faults", faults));
    }

    JsonNode resetFaults() {
        return okBody(call("POST", "/faults/reset", null));
    }

    /** @return false when the emulator does not know the operation */
    boolean forget(UUID operationKey) {
        Answer a = call("DELETE", "/operations/" + operationKey, null);
        if (a.status() == 404) {
            return false;
        }
        ok(a);
        return true;
    }

    JsonNode executions(UUID operationKey) {
        return okBody(call("GET", "/operations/" + operationKey + "/executions", null));
    }

    void injectGarbage() {
        ok(call("POST", "/inject/garbage", null));
    }

    /** Like {@link #ok}, for answers whose body the caller reads: an empty or non-JSON 2xx is not an answer either. */
    private JsonNode okBody(Answer a) {
        JsonNode json = ok(a);
        if (json == null) {
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "EMULATOR_UNAVAILABLE", "The emulator answered without a usable body");
        }
        return json;
    }

    private JsonNode ok(Answer a) {
        if (a.status() / 100 == 2) {
            return a.json();
        }
        if (a.status() == 400) {
            throw ApiException.malformed("The emulator refused the request: " + (a.json() == null ? "" : a.json().path("detail").asString("")));
        }
        throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "EMULATOR_UNAVAILABLE",
                a.status() == 401 ? "The emulator rejected the admin token" : "The emulator answered " + a.status());
    }

    private Answer call(String method, String path, Object body) {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(base + "/api/v1/admin" + path)).timeout(props.readTimeout())
                .header("Accept", "application/json").header("X-Admin-Token", props.adminToken());
        if (body == null) {
            b.method(method, HttpRequest.BodyPublishers.noBody());
        } else {
            b.header("Content-Type", "application/json").method(method, HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(body)));
        }
        try {
            HttpResponse<String> r = http.send(b.build(), HttpResponse.BodyHandlers.ofString());
            return new Answer(r.statusCode(), parse(r.body()));
        } catch (IOException e) {
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "EMULATOR_UNAVAILABLE", "The emulator is not reachable");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "EMULATOR_UNAVAILABLE", "Interrupted while calling the emulator");
        }
    }

    private static JsonNode parse(String body) {
        if (body == null || body.isBlank()) {
            return null;
        }
        try {
            return JSON.readTree(body);
        } catch (RuntimeException e) {
            return null;
        }
    }
}
