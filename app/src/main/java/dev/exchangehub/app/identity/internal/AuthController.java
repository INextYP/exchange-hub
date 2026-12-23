package dev.exchangehub.app.identity.internal;

import dev.exchangehub.app.audit.AuditEntry;
import dev.exchangehub.app.audit.AuditLog;
import dev.exchangehub.app.common.ApiException;
import dev.exchangehub.app.common.Problems;
import dev.exchangehub.app.common.StartupFailure;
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
import org.springframework.security.web.csrf.CsrfTokenRepository;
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

    /** {@code systemNotice}: why the demo data could not be loaded, for every role, so that an empty list is explained (H29, H30). */
    record CurrentUserDto(String username, String displayName, String role, String systemNotice) {
        static CurrentUserDto of(CurrentUser u, String systemNotice) {
            return new CurrentUserDto(u.username(), u.displayName(), u.role().name(), systemNotice);
        }
    }

    // verified against a real hash when the user is unknown, so response time does not reveal which usernames exist
    private static final String DUMMY_HASH = "$2a$10$7EqJtq98hPqEX7fNZaFWoOa5jN2yZ0m3b7b8h0q9yJwq0lq3Gm9yK";

    private final UserRepository users;
    private final PasswordEncoder encoder;
    private final AuditLog audit;
    private final HttpSessionSecurityContextRepository contextRepository = new HttpSessionSecurityContextRepository();

    private final CsrfTokenRepository csrfTokens;
    private final StartupFailure startupFailure;

    AuthController(UserRepository users, PasswordEncoder encoder, AuditLog audit, CsrfTokenRepository csrfTokens, StartupFailure startupFailure) {
        this.startupFailure = startupFailure;
        this.users = users;
        this.encoder = encoder;
        this.audit = audit;
        this.csrfTokens = csrfTokens;
    }

    /** Attempted names are client input: strip control characters and cap the length before they reach the audit log. */
    static String sanitize(String s) {
        StringBuilder b = new StringBuilder();
        s.codePoints().filter(cp -> !Character.isISOControl(cp)).forEach(b::appendCodePoint);
        return b.length() > 64 ? b.substring(0, 64) : b.toString();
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
            // the actor is a real user name or "anonymous": an unauthenticated client must not choose what is written
            // into an append-only column; the attempted name goes to details, sanitized and capped
            audit.record(AuditEntry.of(stored.map(s -> s.user().username()).orElse("anonymous"), "LOGIN_FAILED")
                    .withReason(stored.isPresent() ? "bad password" : "unknown user")
                    .withDetails(Map.of("username", sanitize(body.username()))));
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
        // a token issued to the anonymous session must not survive authentication (token fixation)
        csrfTokens.saveToken(csrfTokens.generateToken(request), request, response);
        audit.record(AuditEntry.of(user.username(), "LOGIN").withDetails(Map.of("role", user.role().name())));
        return ResponseEntity.ok(CurrentUserDto.of(user, startupFailure.message()));
    }

    @PostMapping("/logout")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void logout(Authentication authentication, HttpServletRequest request, HttpServletResponse response) {
        csrfTokens.saveToken(null, request, response); // clears the XSRF-TOKEN cookie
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
        return CurrentUserDto.of(CurrentUser.of(authentication), startupFailure.message());
    }
}
