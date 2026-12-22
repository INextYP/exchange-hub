package dev.exchangehub.app.identity.internal;

import dev.exchangehub.app.audit.AuditEntry;
import dev.exchangehub.app.audit.AuditLog;
import dev.exchangehub.app.common.ApiException;
import dev.exchangehub.app.common.Problems;
import dev.exchangehub.app.identity.CurrentUser;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** Session login/logout (ADR-0005). Every login attempt, successful or not, and every logout is audited (spec §9). */
@RestController
@RequestMapping("/api/auth")
class AuthController {

    record LoginRequest(String username, String password) { }

    record CurrentUserDto(String username, String displayName, String role) {
        static CurrentUserDto of(CurrentUser u) {
            return new CurrentUserDto(u.username(), u.displayName(), u.role().name());
        }
    }

    // verified against a real hash when the user is unknown, so response time does not reveal which usernames exist
    private static final String DUMMY_HASH = "$2a$10$7EqJtq98hPqEX7fNZaFWoOa5jN2yZ0m3b7b8h0q9yJwq0lq3Gm9yK";

    private final UserRepository users;
    private final PasswordEncoder encoder;
    private final AuditLog audit;
    private final HttpSessionSecurityContextRepository contextRepository = new HttpSessionSecurityContextRepository();

    AuthController(UserRepository users, PasswordEncoder encoder, AuditLog audit) {
        this.users = users;
        this.encoder = encoder;
        this.audit = audit;
    }

    /** Touching the token makes the CSRF repository write the {@code XSRF-TOKEN} cookie. */
    @GetMapping("/csrf")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void csrf(CsrfToken token) {
        token.getToken();
    }

    @PostMapping("/login")
    ResponseEntity<?> login(@RequestBody(required = false) LoginRequest body, HttpServletRequest request, HttpServletResponse response) {
        if (body == null || body.username() == null || body.password() == null) {
            throw ApiException.malformed("username and password are required");
        }
        var stored = users.findByUsername(body.username());
        boolean ok = encoder.matches(body.password(), stored.map(UserRepository.Stored::passwordHash).orElse(DUMMY_HASH)) && stored.isPresent();
        if (!ok) {
            audit.record(AuditEntry.of(body.username(), "LOGIN_FAILED").withReason(stored.isPresent() ? "bad password" : "unknown user"));
            return Problems.response(HttpStatus.UNAUTHORIZED, "BAD_CREDENTIALS", "Wrong username or password", request.getRequestURI(), null);
        }
        CurrentUser user = stored.get().user();
        if (request.getSession(false) != null) {
            request.changeSessionId(); // session fixation protection
        }
        Authentication auth = UsernamePasswordAuthenticationToken.authenticated(user, null,
                List.of(new SimpleGrantedAuthority("ROLE_" + user.role().name())));
        SecurityContext context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(auth);
        SecurityContextHolder.setContext(context);
        contextRepository.saveContext(context, request, response);
        audit.record(AuditEntry.of(user.username(), "LOGIN").withDetails(Map.of("role", user.role().name())));
        return ResponseEntity.ok(CurrentUserDto.of(user));
    }

    @PostMapping("/logout")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void logout(Authentication authentication, HttpServletRequest request) {
        if (authentication != null && authentication.getPrincipal() instanceof CurrentUser u) {
            audit.record(AuditEntry.of(u.username(), "LOGOUT"));
        }
        HttpSession session = request.getSession(false);
        if (session != null) {
            session.invalidate();
        }
        SecurityContextHolder.clearContext();
    }

    @GetMapping("/me")
    CurrentUserDto me(Authentication authentication) {
        return CurrentUserDto.of(CurrentUser.of(authentication));
    }
}
