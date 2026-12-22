package dev.exchangehub.app.support;

import java.io.IOException;
import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.HttpCookie;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Black-box HTTP client for the app API as a browser would use it: session cookie + CSRF double-submit
 * (ADR-0005). One instance = one browser session.
 */
public final class Api {

    public static final JsonMapper JSON = JsonMapper.builder().build();

    /** HTTP response with parsed JSON body (null if empty or not JSON). */
    public record Res(int status, String body, JsonNode json, Map<String, String> headers) {
        public JsonNode at(String pointer) {
            // MissingNode instead of null: a non-JSON body fails on the assertion, not with an NPE (review PR1 #11)
            return json == null ? tools.jackson.databind.node.MissingNode.getInstance() : json.at(pointer);
        }

        @Override
        public String toString() {
            return status + " " + body;
        }
    }

    private final String base;
    private final CookieManager cookies = new CookieManager(null, CookiePolicy.ACCEPT_ALL);
    private final HttpClient http;
    private boolean sendCsrf = true;

    public Api(String base) {
        this.base = base;
        this.http = HttpClient.newBuilder().cookieHandler(cookies).connectTimeout(Duration.ofSeconds(5)).build();
    }

    public static Api anonymous() {
        return new Api(TestSystem.get().appUrl());
    }

    /** Logs in as a demo user; asserts nothing (tests check the result where it matters). */
    public static Api as(String username) {
        Api api = anonymous();
        Res r = api.login(username, TestSystem.passwordOf(username));
        if (r.status() != 200) {
            throw new AssertionError("login as " + username + " failed: " + r);
        }
        return api;
    }

    public Res login(String username, String password) {
        get("/api/auth/csrf");
        return post("/api/auth/login", Map.of("username", username, "password", password));
    }

    /** Current value of the XSRF-TOKEN cookie, or null. */
    public String csrfCookie() {
        return csrfToken();
    }

    /** POST with an arbitrary content type (for negative tests). */
    public Res postRaw(String path, String body, String contentType, Map<String, String> headers) {
        return send(HttpRequest.newBuilder(uri(path)).POST(HttpRequest.BodyPublishers.ofString(body)).header("Content-Type", contentType), headers);
    }

    public Res delete(String path) {
        return send(HttpRequest.newBuilder(uri(path)).DELETE(), Map.of());
    }

    /** Stop sending the CSRF header (to test CSRF protection). */
    public Api withoutCsrf() {
        this.sendCsrf = false;
        return this;
    }

    public Res get(String path) {
        return send(HttpRequest.newBuilder(uri(path)).GET(), Map.of());
    }

    public Res post(String path, Object body) {
        return post(path, body, Map.of());
    }

    public Res post(String path, Object body, Map<String, String> headers) {
        return send(HttpRequest.newBuilder(uri(path)).POST(bodyOf(body)).header("Content-Type", "application/json"), headers);
    }

    public Res put(String path, Object body) {
        return send(HttpRequest.newBuilder(uri(path)).PUT(bodyOf(body)).header("Content-Type", "application/json"), Map.of());
    }

    private Res send(HttpRequest.Builder b, Map<String, String> headers) {
        headers.forEach(b::setHeader);
        if (sendCsrf) {
            String token = csrfToken();
            if (token != null) {
                b.header("X-XSRF-TOKEN", token);
            }
        }
        b.timeout(Duration.ofSeconds(30));
        try {
            HttpResponse<String> r = http.send(b.build(), HttpResponse.BodyHandlers.ofString());
            Map<String, String> h = new LinkedHashMap<>();
            r.headers().map().forEach((k, v) -> h.put(k.toLowerCase(), String.join(",", v)));
            return new Res(r.statusCode(), r.body(), parse(r.body()), h);
        } catch (IOException e) {
            throw new IllegalStateException("HTTP call failed: " + e, e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    private String csrfToken() {
        return cookies.getCookieStore().getCookies().stream()
                .filter(c -> c.getName().equals("XSRF-TOKEN"))
                .map(HttpCookie::getValue)
                .findFirst().orElse(null);
    }

    private URI uri(String path) {
        return URI.create(base + path);
    }

    static HttpRequest.BodyPublisher bodyOf(Object body) {
        if (body == null) {
            return HttpRequest.BodyPublishers.noBody();
        }
        if (body instanceof String s) {
            return HttpRequest.BodyPublishers.ofString(s);
        }
        return HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(body));
    }

    static JsonNode parse(String body) {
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
