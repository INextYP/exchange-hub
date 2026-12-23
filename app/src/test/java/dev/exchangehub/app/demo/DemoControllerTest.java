package dev.exchangehub.app.demo;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.sun.net.httpserver.HttpServer;
import dev.exchangehub.app.audit.AuditLog;
import dev.exchangehub.app.common.ApiException;
import dev.exchangehub.app.common.IdGenerator;
import dev.exchangehub.app.identity.CurrentUser;
import dev.exchangehub.app.identity.Role;
import dev.exchangehub.app.tasks.Tasks;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.Authentication;
import tools.jackson.databind.json.JsonMapper;

/** Review of PR 8: failures around the emulator must be honest and must not leave faults switched on. */
class DemoControllerTest {

    @Test
    void faultsAreResetWhenTheTaskCannotBeCreatedAfterTheyWereSwitchedOn() {
        EmulatorAdmin emulator = mock(EmulatorAdmin.class);
        Tasks tasks = mock(Tasks.class);
        IdGenerator ids = mock(IdGenerator.class);
        var empty = JsonMapper.builder().build().createObjectNode();
        when(emulator.resetFaults()).thenReturn(empty);
        when(emulator.setFaults(any())).thenReturn(empty);
        when(ids.next()).thenReturn(UUID.randomUUID());
        when(tasks.createOnBehalf(any(), any(), any(), any(), any(), any(), any()))
                .thenThrow(ApiException.notFound("User initiator1 does not exist"));
        DemoController controller = new DemoController(new DemoProperties(true, 0, 1L), emulator, tasks, mock(AuditLog.class), ids);
        Authentication auth = new TestingAuthenticationToken(
                new CurrentUser(UUID.randomUUID(), "operator1", "Оператор", Role.OPERATOR), "x");

        assertThatThrownBy(() -> controller.run(auth, "LOST_RESPONSE")).isInstanceOf(ApiException.class);

        InOrder order = inOrder(emulator);
        order.verify(emulator).resetFaults();
        order.verify(emulator).setFaults(any());
        order.verify(emulator).resetFaults(); // rolled back, the emulator is not left failing for real tasks
    }

    @Test
    void anEmptyBodyFromTheEmulatorIsAn503NotAnNpe() throws IOException {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", ex -> {
            ex.sendResponseHeaders(200, -1);
            ex.close();
        });
        server.start();
        try {
            var props = new DemoEmulatorProperties("http://127.0.0.1:" + server.getAddress().getPort(), "t",
                    Duration.ofSeconds(2), Duration.ofSeconds(2));
            EmulatorAdmin admin = new EmulatorAdmin(props);
            for (Runnable call : List.<Runnable>of(admin::faults, admin::resetFaults, () -> admin.executions(UUID.randomUUID()))) {
                assertThatThrownBy(call::run).isInstanceOfSatisfying(ApiException.class, e -> {
                    assertThat(e.status()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
                    assertThat(e.code()).isEqualTo("EMULATOR_UNAVAILABLE");
                });
            }
        } finally {
            server.stop(0);
        }
    }
}
