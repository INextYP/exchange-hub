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
import org.springframework.security.web.csrf.CsrfTokenRequestAttributeHandler;

/**
 * Session authentication with CSRF protection and role rules (ADR-0005, spec §2). Unauthenticated → 401 and forbidden
 * → 403, both as Problem Details with {@code code}. {@code /api/inbound/**} has neither session nor CSRF (HMAC, PR5).
 */
@Configuration
@EnableWebSecurity
class SecurityConfig {

    @Bean
    PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }

    @Bean
    SecurityFilterChain filterChain(HttpSecurity http) throws Exception {
        http
                .csrf(csrf -> csrf
                        .csrfTokenRepository(CookieCsrfTokenRepository.withHttpOnlyFalse())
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
                        .requestMatchers(HttpMethod.GET, "/api/operator/**", "/api/reconciliation/**").hasAnyRole("OPERATOR", "SUPERVISOR")
                        .requestMatchers("/api/operator/**", "/api/reconciliation/**").hasRole("OPERATOR")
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
        Problems.write(res, HttpStatus.FORBIDDEN, "FORBIDDEN", "Not allowed for your role or missing CSRF token", req.getRequestURI());
    }
}
