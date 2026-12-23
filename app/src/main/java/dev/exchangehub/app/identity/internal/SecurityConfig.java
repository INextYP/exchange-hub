package dev.exchangehub.app.identity.internal;

import dev.exchangehub.app.common.Problems;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.csrf.CookieCsrfTokenRepository;
import org.springframework.security.web.csrf.CsrfException;
import org.springframework.security.web.csrf.CsrfTokenRepository;
import org.springframework.security.web.csrf.CsrfTokenRequestAttributeHandler;

/**
 * Session authentication with CSRF protection and role rules (ADR-0005, spec §2). Unauthenticated → 401 and forbidden
 * → 403, both as Problem Details with {@code code}. {@code /api/inbound/**} has neither session nor CSRF (HMAC, PR5).
 */
@Configuration
@EnableWebSecurity
class SecurityConfig {

    /** Double-submit cookie {@code XSRF-TOKEN}; shared with the login/logout controller, which rotates and clears it. */
    @Bean
    CsrfTokenRepository csrfTokenRepository() {
        return CookieCsrfTokenRepository.withHttpOnlyFalse();
    }

    @Bean
    PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }

    @Bean
    SecurityFilterChain filterChain(HttpSecurity http, CsrfTokenRepository csrfTokenRepository) throws Exception {
        http
                .csrf(csrf -> csrf
                        .csrfTokenRepository(csrfTokenRepository)
                        .csrfTokenRequestHandler(new CsrfTokenRequestAttributeHandler())
                        .ignoringRequestMatchers("/api/inbound/**"))
                .httpBasic(AbstractHttpConfigurer::disable)
                .formLogin(AbstractHttpConfigurer::disable)
                .logout(AbstractHttpConfigurer::disable)
                .exceptionHandling(e -> e
                        .authenticationEntryPoint(SecurityConfig::unauthenticated)
                        .accessDeniedHandler(SecurityConfig::forbidden))
                .authorizeHttpRequests(a -> a
                        .requestMatchers("/api/inbound/**").permitAll()
                        .requestMatchers("/api/auth/csrf", "/api/auth/login", "/api/auth/logout").permitAll()
                        .requestMatchers("/api/auth/me").authenticated()
                        .requestMatchers(HttpMethod.POST, "/api/tasks").hasRole("INITIATOR")
                        .requestMatchers(HttpMethod.POST, "/api/tasks/similar", "/api/tasks/*/acknowledge").hasRole("INITIATOR")
                        // contract x-roles: the queue and the quarantine (raw bodies) are for operators only; the supervisor reads the rest
                        .requestMatchers(HttpMethod.GET, "/api/operator/queue", "/api/operator/quarantine", "/api/operator/quarantine/**").hasRole("OPERATOR")
                        .requestMatchers(HttpMethod.GET, "/api/operator/**", "/api/reconciliation/**").hasAnyRole("OPERATOR", "SUPERVISOR")
                        .requestMatchers("/api/operator/**", "/api/reconciliation/**").hasRole("OPERATOR")
                        // contract x-roles: the execution counter (D08) is readable by the supervisor too; the rest of /api/demo is operator-only
                        .requestMatchers(HttpMethod.GET, "/api/demo/tasks/*/executions").hasAnyRole("OPERATOR", "SUPERVISOR")
                        .requestMatchers("/api/demo/**").hasRole("OPERATOR")
                        .requestMatchers("/api/audit/**", "/api/reports/**").hasRole("SUPERVISOR")
                        .requestMatchers("/api/**").authenticated()
                        .requestMatchers("/actuator/health", "/actuator/health/**").permitAll()
                        .requestMatchers("/actuator/**").denyAll()
                        .anyRequest().permitAll());
        return http.build();
    }

    private static void unauthenticated(HttpServletRequest req, HttpServletResponse res,
                                        org.springframework.security.core.AuthenticationException e) throws java.io.IOException {
        Problems.write(res, HttpStatus.UNAUTHORIZED, "UNAUTHENTICATED", "Authentication is required", req.getRequestURI());
    }

    private static void forbidden(HttpServletRequest req, HttpServletResponse res,
                                  org.springframework.security.access.AccessDeniedException e) throws java.io.IOException {
        if (e instanceof CsrfException) {
            Problems.write(res, HttpStatus.FORBIDDEN, "CSRF_TOKEN_INVALID",
                    "CSRF token is missing or stale; fetch /api/auth/csrf and retry", req.getRequestURI());
        } else {
            Problems.write(res, HttpStatus.FORBIDDEN, "FORBIDDEN", "Not allowed for your role", req.getRequestURI());
        }
    }
}
