package dev.exchangehub.app.acceptance;

import static org.assertj.core.api.Assertions.assertThat;

import dev.exchangehub.app.support.Api;
import java.util.Map;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** D07 role separation and server-side access checks. S-SEC-1..6. */
class AccessControlAcceptanceTest extends AcceptanceTest {

    @Test
    void sSec1_initiatorCannotSeeSomeoneElsesTask() {
        UUID foreign = createTask(Api.as("initiator1"), taskInput("CONTRACT-001"));
        Api initiator2 = Api.as("initiator2");
        UUID own = createTask(initiator2, taskInput("CONTRACT-002"));

        Api.Res r = initiator2.get("/api/tasks/" + foreign);
        Api.Res listing = initiator2.get("/api/tasks?initiator=initiator1");

        assertThat(r.status()).as("someone else's task must look nonexistent: %s", r).isEqualTo(404);
        assertThat(listing.status()).isEqualTo(200);
        assertThat(list(listing.at("/items"))).extracting(t -> t.get("id").asString()).containsExactly(own.toString());
        assertThat(initiator2.post("/api/tasks/" + foreign + "/acknowledge", Map.of("expectedVersion", 0)).status()).isEqualTo(404);
    }

    @Test
    void sSec2_rolesDoNotMix() {
        UUID id = createTask("CONTRACT-001");

        assertThat(create(Api.as("operator1"), UUID.randomUUID(), taskInput("CONTRACT-009")).status())
                .as("operator must not create tasks").isEqualTo(403);
        Api supervisor = Api.as("supervisor1");
        assertThat(supervisor.post("/api/operator/tasks/" + id + "/retry", Map.of("expectedVersion", 0)).status()).isEqualTo(403);
        assertThat(supervisor.post("/api/operator/tasks/" + id + "/close", Map.of("expectedVersion", 0, "reason", "попытка руководителя")).status()).isEqualTo(403);
        assertThat(create(supervisor, UUID.randomUUID(), taskInput("CONTRACT-010")).status()).isEqualTo(403);
        Api initiator = Api.as("initiator1");
        assertThat(initiator.get("/api/operator/queue").status()).isEqualTo(403);
        assertThat(initiator.get("/api/operator/tasks/" + id).status()).isEqualTo(403);
        assertThat(initiator.get("/api/audit").status()).isEqualTo(403);
        assertThat(initiator.get("/api/demo/faults").status()).isEqualTo(403);
        assertThat(Api.as("operator1").get("/api/audit").status()).isEqualTo(403);
    }

    @Test
    void sSec3_anonymousGets401ProblemDetails() {
        Api.Res r = Api.anonymous().get("/api/tasks");

        assertThat(r.status()).isEqualTo(401);
        assertThat(r.headers().get("content-type")).contains("application/problem+json");
        assertThat(r.at("/code").asString()).isEqualTo("UNAUTHENTICATED");
    }

    @Test
    void sSec4_mutatingRequestWithoutCsrfTokenIsRejected() {
        Api api = Api.as("initiator1").withoutCsrf();

        Api.Res r = create(api, UUID.randomUUID(), taskInput("CONTRACT-001"));

        assertThat(r.status()).isEqualTo(403);
        assertThat(system.appCount("select count(*) from tasks")).isZero();
    }

    @Test
    void sSec5_supervisorSeesDetailsReadOnly() {
        UUID id = createTask("CONTRACT-001");

        Api.Res r = Api.as("supervisor1").get("/api/operator/tasks/" + id);

        assertThat(r.status()).as("%s", r).isEqualTo(200);
        assertThat(r.at("/allowedActions").size()).isZero();
    }

    @Test
    void sSec6_badCredentialsAre401AndAudited() {
        Api api = Api.anonymous();

        Api.Res r = api.login("initiator1", "wrong-password");

        assertThat(r.status()).isEqualTo(401);
        assertThat(r.at("/code").asString()).isEqualTo("BAD_CREDENTIALS");
        assertThat(system.appCount("select count(*) from audit_log where action = 'LOGIN_FAILED' and actor = 'initiator1'")).isEqualTo(1);
    }

    @Test
    void sSec7_operatorRoutesRejectInitiatorWith403AndAnonymousWith401() {
        // H11.1: the operator task card exists since PR4, so its access rules are checked now, not in PR6
        UUID id = createTask("CONTRACT-001");
        for (String path : List.of("/api/operator/tasks/" + id, "/api/operator/integration-status")) {
            Api.Res initiator = Api.as("initiator1").get(path);
            assertThat(initiator.status()).as("initiator on %s: %s", path, initiator).isEqualTo(403);
            assertThat(initiator.at("/code").asString()).isEqualTo("FORBIDDEN");

            Api.Res anonymous = Api.anonymous().get(path);
            assertThat(anonymous.status()).as("anonymous on %s: %s", path, anonymous).isEqualTo(401);
            assertThat(anonymous.headers().get("content-type")).contains("application/problem+json");
            assertThat(anonymous.at("/code").asString()).isEqualTo("UNAUTHENTICATED");

            assertThat(Api.as("operator1").get(path).status()).as("operator on %s", path).isEqualTo(200);
            assertThat(Api.as("supervisor1").get(path).status()).as("supervisor on %s", path).isEqualTo(200);
        }
    }

    @Test
    void sSec14_supervisorCannotReadOperatorOnlyRoutes() {
        UUID id = createTask("CONTRACT-001");
        Api supervisor = Api.as("supervisor1");

        for (String path : List.of("/api/operator/queue", "/api/operator/quarantine")) {
            Api.Res r = supervisor.get(path);
            assertThat(r.status()).as("supervisor on %s: %s", path, r).isEqualTo(403);
            assertThat(r.at("/code").asString()).isEqualTo("FORBIDDEN");
            assertThat(Api.as("operator1").get(path).status()).as("operator on %s", path).isEqualTo(200);
            assertThat(Api.as("initiator1").get(path).status()).as("initiator on %s", path).isEqualTo(403);
        }
        for (String path : List.of("/api/operator/tasks/" + id, "/api/operator/integration-status")) {
            assertThat(supervisor.get(path).status()).as("supervisor keeps read access to %s", path).isEqualTo(200);
        }
    }
}
