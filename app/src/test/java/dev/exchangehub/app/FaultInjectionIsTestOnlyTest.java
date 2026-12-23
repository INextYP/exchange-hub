package dev.exchangehub.app;

import static org.assertj.core.api.Assertions.assertThat;

import dev.exchangehub.app.dispatch.DispatchFaultInjector;
import dev.exchangehub.app.inbound.InboundFaultInjector;
import dev.exchangehub.app.support.Api;
import dev.exchangehub.app.support.TestDatabases;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.web.servlet.mvc.method.RequestMappingInfo;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

/**
 * The crash and failure points (dispatch IN_CLAIM/AFTER_CLAIM/AFTER_CALL, inbound AFTER_RAW_SAVE/IN_APPLY) must be impossible to
 * switch on outside the test harness: no implementation in main code, no property, no HTTP route. The only way in is a bean
 * registered by {@code TestSystem} from test code. Otherwise they would be a hole on a real installation.
 */
class FaultInjectionIsTestOnlyTest {

    private static final Path MAIN = Path.of("src/main/java");
    private static final Path RESOURCES = Path.of("src/main/resources");
    /** Anything in main code that could produce a non-no-op injector. */
    private static final Pattern IMPLEMENTATION = Pattern.compile(
            "implements\\s+[\\w.,\\s]*(Inbound|Dispatch)FaultInjector|new\\s+(Inbound|Dispatch)FaultInjector|(Inbound|Dispatch)FaultInjector\\s+\\w+\\s*=");
    private static final Pattern NO_OP = Pattern.compile("(Inbound|Dispatch)FaultInjector\\s+NONE\\s*=\\s*\\(?[\\w,\\s]*\\)?\\s*->\\s*\\{\\s*}\\s*;");

    /** Whole words only: {@code default} contains "fault". */
    private static final Pattern FAULT_WORD = Pattern.compile("(?i)(\\bfaults?\\b|[-.]faults?[-.]|crash|inject)");

    @Test
    void mainCodeHasNoInjectorExceptTheNoOps() throws IOException {
        List<String> offenders = new ArrayList<>();
        int noOps = 0;
        try (Stream<Path> files = Files.walk(MAIN)) {
            for (Path f : files.filter(p -> p.toString().endsWith(".java")).toList()) {
                String rel = MAIN.relativize(f).toString().replace('\\', '/');
                List<String> lines = Files.readAllLines(f);
                for (int i = 0; i < lines.size(); i++) {
                    String t = lines.get(i).strip();
                    if (t.startsWith("*") || t.startsWith("//") || t.startsWith("/*")) {
                        continue;
                    }
                    if (NO_OP.matcher(t).find()) {
                        noOps++;
                    } else if (IMPLEMENTATION.matcher(t).find()) {
                        offenders.add(rel + ":" + (i + 1) + "  " + t);
                    }
                }
            }
        }
        assertThat(offenders).as("fault injector implementations in main code").isEmpty();
        assertThat(noOps).as("the scan must see both NONE no-ops, or it proves nothing").isEqualTo(2);
    }

    @Test
    void noConfigurationPropertyMentionsFaults() throws IOException {
        List<String> offenders = new ArrayList<>();
        try (Stream<Path> files = Files.walk(RESOURCES)) {
            for (Path f : files.filter(p -> p.toString().matches(".*\\.(ya?ml|properties)$")).toList()) {
                List<String> lines = Files.readAllLines(f);
                for (int i = 0; i < lines.size(); i++) {
                    if (FAULT_WORD.matcher(lines.get(i)).find()) {
                        offenders.add(RESOURCES.relativize(f) + ":" + (i + 1) + "  " + lines.get(i).strip());
                    }
                }
            }
        }
        assertThat(offenders).isEmpty();
    }

    @Test
    void outsideTheHarnessTheRealApplicationRunsWithNoOpInjectorsAndNoFaultRoutes() {
        for (Map.Entry<String, String> run : Map.of(
                "exchange_hub_startup_faults_prod", "prod",
                "exchange_hub_startup_faults_demo", "demo").entrySet()) {
            String secret = "demo".equals(run.getValue()) ? "DEMO-ONLY-secret-0123456789abcdef0123" : "real-looking-secret-value-1234567890";
            try (ConfigurableApplicationContext ctx = start(run.getKey(), run.getValue(), secret)) {
                assertThat(ctx.getBean(InboundFaultInjector.class)).as(run.getValue()).isSameAs(InboundFaultInjector.NONE);
                assertThat(ctx.getBean(DispatchFaultInjector.class)).as(run.getValue()).isSameAs(DispatchFaultInjector.NONE);
                List<String> routes = new ArrayList<>();
                for (RequestMappingHandlerMapping m : ctx.getBeansOfType(RequestMappingHandlerMapping.class).values()) {
                    for (RequestMappingInfo info : m.getHandlerMethods().keySet()) {
                        routes.addAll(info.getPatternValues());
                    }
                }
                assertThat(routes).as("the scan must see the routes, or it proves nothing").contains("/api/inbound/results");
                // H21: exactly these contract routes proxy the EMULATOR's fault switches (OPERATOR only, 404 DEMO_DISABLED unless
                // DEMO_ENABLED — S-DEMO-2, audited); they cannot reach the app's own crash points. The list is exact, not a prefix:
                // any other route with a fault/inject word, under /api/demo or not, still fails the test.
                Set<String> emulatorFaultProxies = Set.of("/api/demo/faults", "/api/demo/faults/reset", "/api/demo/inject-garbage");
                if ("demo".equals(run.getValue())) {
                    assertThat(routes).as("the proxy routes must exist where the scan looks").containsAll(emulatorFaultProxies);
                } else {
                    // H24: without the demo profile the demo beans are not loaded at all — no /api/demo route exists
                    assertThat(routes).as("prod: no demo routes loaded").noneMatch(r -> r.startsWith("/api/demo"));
                }
                assertThat(routes).as(run.getValue()).filteredOn(r -> !emulatorFaultProxies.contains(r))
                        .noneMatch(r -> FAULT_WORD.matcher(r).find() || r.toLowerCase().contains("/test"));
                proveTheExemption(run.getValue(), "http://localhost:" + ctx.getEnvironment().getProperty("local.server.port"));
            }
        }
    }

    /**
     * H23: the exemption above is proven, not just allowed. Without the demo profile the three proxy routes answer 404 even to the
     * operator; with it only the operator gets past security (initiator and supervisor 403, anonymous 401). The emulator is
     * deliberately unreachable here, so the operator's request ends in the honest 503 EMULATOR_UNAVAILABLE — it passed the role
     * and demo gates and changed nothing anywhere.
     */
    private static void proveTheExemption(String profile, String base) {
        List<Call> calls = List.of(new Call("GET", "/api/demo/faults"), new Call("PUT", "/api/demo/faults"),
                new Call("POST", "/api/demo/faults/reset"), new Call("POST", "/api/demo/inject-garbage"));
        Map<String, Api> users = new java.util.LinkedHashMap<>();
        for (String u : List.of("operator1", "initiator1", "supervisor1")) {
            Api api = new Api(base);
            assertThat(api.login(u, "demo-" + u).status()).as("login " + u).isEqualTo(200);
            api.get("/api/auth/csrf"); // the token rotates on login
            users.put(u, api);
        }
        Api anonymous = new Api(base);
        anonymous.get("/api/auth/csrf");
        for (Call c : calls) {
            String what = profile + " " + c.method() + " " + c.path();
            Api.Res op = send(users.get("operator1"), c);
            if ("demo".equals(profile)) {
                assertThat(op.status()).as(what + " operator passes role and demo gates").isEqualTo(503);
                assertThat(op.at("/code").asString()).as(what).isEqualTo("EMULATOR_UNAVAILABLE");
                assertThat(send(users.get("initiator1"), c).status()).as(what + " initiator").isEqualTo(403);
                assertThat(send(users.get("supervisor1"), c).status()).as(what + " supervisor").isEqualTo(403);
                assertThat(send(anonymous, c).status()).as(what + " anonymous").isEqualTo(401);
            } else {
                assertThat(op.status()).as(what + " operator, demo off").isEqualTo(404);
                assertThat(op.at("/code").asString()).as(what).isEqualTo("DEMO_DISABLED");
                for (String u : List.of("initiator1", "supervisor1")) {
                    assertThat(send(users.get(u), c).status()).as(what + " " + u + ", demo off").isIn(403, 404);
                }
            }
        }
    }

    private record Call(String method, String path) { }

    private static Api.Res send(Api api, Call c) {
        return switch (c.method()) {
            case "GET" -> api.get(c.path());
            case "PUT" -> api.put(c.path(), Map.of());
            default -> api.post(c.path(), Map.of());
        };
    }

    private static ConfigurableApplicationContext start(String db, String profile, String secret) {
        TestDatabases.Db d = TestDatabases.named(db);
        return new SpringApplicationBuilder(ExchangeHubApplication.class).run(
                "--server.port=0",
                "--spring.datasource.url=" + d.url(), "--spring.datasource.username=" + d.user(), "--spring.datasource.password=" + d.password(),
                "--exchange-hub.inbound.hmac-secret=" + secret,
                "--exchange-hub.emulator.client-token=" + secret + "-client",
                "--exchange-hub.emulator.admin-token=" + secret + "-admin",
                "--exchange-hub.dispatch.scheduler-enabled=false",
                "--exchange-hub.inbound.scheduler-enabled=false",
                // H23: users to prove the demo-route exemption with (users only — this does not enable the demo API) and an
                // emulator nobody listens on, so no request can change a real emulator's state
                "--exchange-hub.identity.seed-demo-users=true",
                "--exchange-hub.emulator.base-url=http://127.0.0.1:9",
                // H24: even with the flag on, the prod run must have no demo routes — the profile is a layer of its own
                "--exchange-hub.demo.enabled=true",
                "--exchange-hub.demo.seed-tasks=0", // PR8: the demo profile seeds 5000 tasks by default; this test needs none
                "--spring.profiles.active=" + profile);
    }
}
