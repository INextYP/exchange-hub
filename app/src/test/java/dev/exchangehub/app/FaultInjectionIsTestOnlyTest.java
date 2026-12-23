package dev.exchangehub.app;

import static org.assertj.core.api.Assertions.assertThat;

import dev.exchangehub.app.dispatch.DispatchFaultInjector;
import dev.exchangehub.app.inbound.InboundFaultInjector;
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
                assertThat(routes).as("the proxy routes must exist where the scan looks").containsAll(emulatorFaultProxies);
                assertThat(routes).as(run.getValue()).filteredOn(r -> !emulatorFaultProxies.contains(r))
                        .noneMatch(r -> FAULT_WORD.matcher(r).find() || r.toLowerCase().contains("/test"));
            }
        }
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
                "--spring.profiles.active=" + profile);
    }
}
