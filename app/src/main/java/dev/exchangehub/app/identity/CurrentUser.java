package dev.exchangehub.app.identity;

import java.io.Serializable;
import java.util.UUID;
import org.springframework.security.core.Authentication;

/** The authenticated user as other modules see it (principal of the session). */
public record CurrentUser(UUID id, String username, String displayName, Role role) implements Serializable {

    /** @throws IllegalStateException when the request is not authenticated (security rules prevent it for protected paths) */
    public static CurrentUser of(Authentication authentication) {
        if (authentication != null && authentication.getPrincipal() instanceof CurrentUser u) {
            return u;
        }
        throw new IllegalStateException("no authenticated user");
    }
}
