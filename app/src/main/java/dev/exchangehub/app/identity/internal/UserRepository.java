package dev.exchangehub.app.identity.internal;

import dev.exchangehub.app.identity.CurrentUser;
import dev.exchangehub.app.identity.Role;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
class UserRepository {

    record Stored(CurrentUser user, String passwordHash) { }

    private final JdbcClient jdbc;

    UserRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    Optional<Stored> findByUsername(String username) {
        return jdbc.sql("select id, username, display_name, password_hash, role from users where username = :u")
                .param("u", username)
                .query((rs, i) -> new Stored(new CurrentUser(rs.getObject("id", UUID.class), rs.getString("username"),
                        rs.getString("display_name"), Role.valueOf(rs.getString("role"))), rs.getString("password_hash")))
                .optional();
    }

    long count() {
        return jdbc.sql("select count(*) from users").query(Long.class).single();
    }
}
