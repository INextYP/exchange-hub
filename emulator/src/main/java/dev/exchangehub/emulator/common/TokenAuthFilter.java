package dev.exchangehub.emulator.common;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Token check for the emulator APIs (no Spring Security here): {@code X-Admin-Token} for {@code /api/v1/admin/**},
 * {@code X-Client-Token} for {@code /api/v1/operations**}. Tokens are not interchangeable; comparison is constant
 * time (digests of both values are compared with {@link MessageDigest#isEqual}).
 */
@Component
public class TokenAuthFilter extends OncePerRequestFilter {

    private final EmulatorProperties props;
    private final Problems problems;

    public TokenAuthFilter(EmulatorProperties props, Problems problems) {
        this.props = props;
        this.problems = problems;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain chain)
            throws ServletException, IOException {
        String path = req.getRequestURI();
        if (path.startsWith("/api/v1/admin/")) {
            if (!matches(req.getHeader("X-Admin-Token"), props.adminToken())) {
                reject(res, "INVALID_ADMIN_TOKEN", "missing or wrong X-Admin-Token");
                return;
            }
        } else if (path.equals("/api/v1/operations") || path.startsWith("/api/v1/operations/")) {
            if (!matches(req.getHeader("X-Client-Token"), props.clientToken())) {
                reject(res, "INVALID_CLIENT_TOKEN", "missing or wrong X-Client-Token");
                return;
            }
        }
        chain.doFilter(req, res);
    }

    private void reject(HttpServletResponse res, String code, String detail) throws IOException {
        res.setStatus(401);
        res.setContentType(Problems.CONTENT_TYPE);
        res.setCharacterEncoding("UTF-8");
        res.getWriter().write(problems.body(401, code, detail));
    }

    static boolean matches(String given, String expected) {
        if (given == null) {
            return false;
        }
        try {
            MessageDigest sha = MessageDigest.getInstance("SHA-256");
            byte[] a = sha.digest(given.getBytes(StandardCharsets.UTF_8));
            byte[] b = sha.digest(expected.getBytes(StandardCharsets.UTF_8));
            return MessageDigest.isEqual(a, b);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
