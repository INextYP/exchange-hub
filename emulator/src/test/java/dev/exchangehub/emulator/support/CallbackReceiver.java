package dev.exchangehub.emulator.support;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

/** In-test fake of the app's inbound webhook: records requests and answers with scripted statuses. */
public final class CallbackReceiver {

    public record Received(String body, Map<String, String> headers) {
        public String header(String name) {
            return headers.get(name.toLowerCase());
        }
    }

    private final HttpServer server;
    private final List<Received> received = new CopyOnWriteArrayList<>();
    private final Deque<Integer> script = new ArrayDeque<>();
    private volatile int defaultStatus = 200;

    public CallbackReceiver() {
        try {
            server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        server.createContext("/inbound", ex -> {
            byte[] body = ex.getRequestBody().readAllBytes();
            Map<String, String> h = new java.util.LinkedHashMap<>();
            ex.getRequestHeaders().forEach((k, v) -> h.put(k.toLowerCase(), String.join(",", v)));
            received.add(new Received(new String(body, StandardCharsets.UTF_8), h));
            int status;
            synchronized (script) {
                status = script.isEmpty() ? defaultStatus : script.poll();
            }
            ex.sendResponseHeaders(status, -1);
            ex.close();
        });
        server.start();
    }

    public String url() {
        return "http://localhost:" + server.getAddress().getPort() + "/inbound";
    }

    public List<Received> received() {
        return new ArrayList<>(received);
    }

    /** Answers the next requests with these statuses, then with the default (200). */
    public void script(int... statuses) {
        synchronized (script) {
            for (int s : statuses) {
                script.add(s);
            }
        }
    }

    public void reset() {
        received.clear();
        synchronized (script) {
            script.clear();
        }
        defaultStatus = 200;
    }
}
