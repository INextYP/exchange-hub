package dev.exchangehub.app.support;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import tools.jackson.databind.JsonNode;

/**
 * Direct access to the emulator's own APIs, bypassing the app (D08): fault injection and the independent
 * execution/submission counters. Acceptance tests assert execution facts through this probe only.
 */
public final class EmulatorProbe {

    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

    public static EmulatorProbe get() {
        return new EmulatorProbe();
    }

    /** Applies fault switches (merged over a reset config: executionDelayMs=0 unless given). */
    public Api.Res setFaults(Map<String, Object> faults) {
        return admin("PUT", "/api/v1/admin/faults", faults);
    }

    public Api.Res resetFaults() {
        return admin("POST", "/api/v1/admin/faults/reset", null);
    }

    public Api.Res faults() {
        return admin("GET", "/api/v1/admin/faults", null);
    }

    public long executionCount(UUID operationKey) {
        Api.Res r = executions(operationKey);
        return r.status() == 200 ? r.json().get("executionCount").asLong() : -1;
    }

    public long submissions(UUID operationKey) {
        Api.Res r = executions(operationKey);
        return r.status() == 200 ? r.json().get("submissions").asLong() : -1;
    }

    public Api.Res executions(UUID operationKey) {
        return admin("GET", "/api/v1/admin/operations/" + operationKey + "/executions", null);
    }

    public Api.Res forget(UUID operationKey) {
        return admin("DELETE", "/api/v1/admin/operations/" + operationKey, null);
    }

    public Api.Res stats() {
        return admin("GET", "/api/v1/admin/stats", null);
    }

    public Api.Res injectGarbage() {
        return admin("POST", "/api/v1/admin/inject/garbage", null);
    }

    /** Operation status through the client API (with a fresh attemptId), as the app would ask. */
    public Api.Res status(UUID operationKey) {
        return call("GET", "/api/v1/operations/" + operationKey, null,
                Map.of("X-Client-Token", TestSystem.CLIENT_TOKEN, "X-Attempt-Id", UUID.randomUUID().toString()));
    }

    public Api.Res admin(String method, String path, Object body) {
        return call(method, path, body, Map.of("X-Admin-Token", TestSystem.ADMIN_TOKEN));
    }

    public Api.Res call(String method, String path, Object body, Map<String, String> headers) {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(TestSystem.get().emulatorUrl() + path))
                .method(method, Api.bodyOf(body))
                .header("Content-Type", "application/json")
                .timeout(Duration.ofSeconds(30));
        headers.forEach(b::header);
        try {
            HttpResponse<String> r = http.send(b.build(), HttpResponse.BodyHandlers.ofString());
            Map<String, String> h = new java.util.LinkedHashMap<>();
            r.headers().map().forEach((k, v) -> h.put(k.toLowerCase(), String.join(",", v)));
            return new Api.Res(r.statusCode(), r.body(), Api.parse(r.body()), h);
        } catch (IOException e) {
            throw new IllegalStateException("emulator call failed: " + e, e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    public JsonNode json(Api.Res r) {
        return r.json();
    }
}
