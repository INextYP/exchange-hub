package dev.exchangehub.app.identity.internal;

import java.sql.Timestamp;
import java.time.Clock;
import java.util.List;
import java.util.UUID;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;

/**
 * Seeds the demo users (spec §2) when they are missing; off by default (H08), on in the {@code demo} profile. Passwords are demo-only: {@code demo-<username>}.
 * Switch off with {@code exchange-hub.identity.seed-demo-users=false}.
 */
@Component
@org.springframework.core.annotation.Order(0) // before the demo data seeder, which needs these users
@ConditionalOnProperty(name = "exchange-hub.identity.seed-demo-users", havingValue = "true")
class DemoUserSeeder implements ApplicationRunner {

    private record Demo(String username, String displayName, String role) { }

    private static final List<Demo> USERS = List.of(
            new Demo("initiator1", "Инициатор Один", "INITIATOR"),
            new Demo("initiator2", "Инициатор Два", "INITIATOR"),
            new Demo("operator1", "Оператор Один", "OPERATOR"),
            new Demo("supervisor1", "Руководитель Один", "SUPERVISOR"));

    private final JdbcClient jdbc;
    private final PasswordEncoder encoder;
    private final Clock clock;

    DemoUserSeeder(JdbcClient jdbc, PasswordEncoder encoder, Clock clock) {
        this.jdbc = jdbc;
        this.encoder = encoder;
        this.clock = clock;
    }

    @Override
    public void run(ApplicationArguments args) {
        for (Demo u : USERS) {
            jdbc.sql("""
                            insert into users (id, username, display_name, password_hash, role, created_at)
                            values (:id, :u, :n, :h, :r, :c) on conflict (username) do nothing""")
                    .param("id", UUID.nameUUIDFromBytes(u.username().getBytes()))
                    .param("u", u.username())
                    .param("n", u.displayName())
                    .param("h", encoder.encode("demo-" + u.username()))
                    .param("r", u.role())
                    .param("c", Timestamp.from(clock.instant()))
                    .update();
        }
    }
}
