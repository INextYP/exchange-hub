package dev.exchangehub.app.identity;

import static org.assertj.core.api.Assertions.assertThat;

import dev.exchangehub.app.support.Api;
import dev.exchangehub.app.support.TestSystem;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** ADR-0005 and review PR3: CSRF lifecycle, error codes, failed-login audit, Problem Details for framework errors. */
class AuthSecurityTest {

    private TestSystem system;

    @BeforeEach
    void setUp() {
        system = TestSystem.get();
        system.reset();
    }

    private static Map<String, Object> input() {
        return Map.of("operationType", "ISSUE_CERTIFICATE", "reference", "CONTRACT-001", "amount", "100");
    }

    private static Map<String, String> key(String csrf) {
        return Map.of("Idempotency-Key", UUID.randomUUID().toString(), "X-XSRF-TOKEN", csrf);
    }

    @Test
    void csrfTokenIsRotatedOnLoginSoAnonymousTokenIsUseless() {
        Api api = Api.anonymous();
        api.get("/api/auth/csrf");
        String anonymous = api.csrfCookie();
        assertThat(anonymous).isNotBlank();

        assertThat(api.login("initiator1", "demo-initiator1").status()).isEqualTo(200);

        String fresh = api.csrfCookie();
        assertThat(fresh).isNotBlank().isNotEqualTo(anonymous);
        Api.Res old = api.withoutCsrf().post("/api/tasks", input(), key(anonymous));
        assertThat(old.status()).as("%s", old).isEqualTo(403);
        assertThat(old.at("/code").asString()).isEqualTo("CSRF_TOKEN_INVALID");
        assertThat(api.post("/api/tasks", input(), key(fresh)).status()).isEqualTo(201);
    }

    @Test
    void logoutClearsTheCsrfCookieAndTheSession() {
        Api api = Api.as("initiator1");
        assertThat(api.csrfCookie()).isNotBlank();

        assertThat(api.post("/api/auth/logout", null).status()).isEqualTo(204);

        assertThat(api.csrfCookie()).as("XSRF-TOKEN cookie is cleared").isNull();
        assertThat(api.get("/api/auth/me").status()).isEqualTo(401);
    }

    @Test
    void csrfFailureAndRoleFailureHaveDifferentCodes() {
        Api noCsrf = Api.as("initiator1").withoutCsrf();
        Api.Res csrf = noCsrf.post("/api/tasks", input(), Map.of("Idempotency-Key", UUID.randomUUID().toString()));
        Api.Res role = Api.as("operator1").post("/api/tasks", input(), Map.of("Idempotency-Key", UUID.randomUUID().toString()));

        assertThat(csrf.status()).isEqualTo(403);
        assertThat(csrf.at("/code").asString()).isEqualTo("CSRF_TOKEN_INVALID");
        assertThat(role.status()).isEqualTo(403);
        assertThat(role.at("/code").asString()).isEqualTo("FORBIDDEN");
        assertThat(csrf.headers().get("content-type")).contains("application/problem+json");
    }

    @Test
    void failedLoginAuditCannotBeFilledWithClientChosenActors() {
        String longName = "x".repeat(300) + "\u0007\nINJECTED";

        Api.Res unknown = Api.anonymous().login(longName, "whatever");
        Api.Res knownUser = Api.anonymous().login("initiator1", "wrong");

        assertThat(unknown.status()).isEqualTo(401);
        assertThat(knownUser.status()).isEqualTo(401);
        assertThat(system.appCount("select count(*) from audit_log where action = 'LOGIN_FAILED' and actor = 'anonymous'")).isEqualTo(1);
        assertThat(system.appCount("select count(*) from audit_log where action = 'LOGIN_FAILED' and actor = 'initiator1'")).isEqualTo(1);
        assertThat(system.appCount("select count(*) from audit_log where action = 'LOGIN_FAILED' and actor = 'anonymous' and length(details ->> 'username') = 64 and details ->> 'username' !~ '[[:cntrl:]]'")).isEqualTo(1);
        assertThat(system.appCount("select max(length(actor)) from audit_log")).isLessThanOrEqualTo(64);
    }

    @Test
    void frameworkClientErrorsAreProblemDetailsWithTheirOwnStatus() {
        Api api = Api.as("initiator1");

        Api.Res notFound = api.get("/api/does-not-exist");
        Api.Res method = api.delete("/api/tasks");
        Api.Res media = api.postRaw("/api/tasks", "plain", "text/plain", Map.of("Idempotency-Key", UUID.randomUUID().toString()));

        assertThat(notFound.status()).isEqualTo(404);
        assertThat(notFound.at("/code").asString()).isEqualTo("NOT_FOUND");
        assertThat(method.status()).isEqualTo(405);
        assertThat(method.at("/code").asString()).isEqualTo("METHOD_NOT_ALLOWED");
        assertThat(method.headers().get("allow")).as("headers of the Spring error response are kept").isNotBlank();
        assertThat(media.status()).as("%s", media).isEqualTo(415);
        assertThat(media.at("/code").asString()).isEqualTo("UNSUPPORTED_MEDIA_TYPE");
        for (Api.Res r : new Api.Res[] {notFound, method, media}) {
            assertThat(r.headers().get("content-type")).contains("application/problem+json");
        }
    }
}
