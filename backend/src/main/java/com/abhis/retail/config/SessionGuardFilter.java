package com.abhis.retail.config;

import com.abhis.retail.identity.UserPrincipal;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Set;

/**
 * Checked on every authenticated API request, from the database rather than from what the session remembers:
 * (1) a disabled user, or a session older than the last password change/reset, is signed out (401);
 * (2) a user who must change the starting or temporary password may call nothing except the calls needed to do so (403).
 * One primary-key lookup per request.
 */
public class SessionGuardFilter extends OncePerRequestFilter {
    public static final String AUTH_AT = "retail.authAt";
    private static final Set<String> ALLOWED_WHEN_MUST_CHANGE = Set.of("/api/auth/me", "/api/auth/change-password", "/api/auth/logout", "/api/auth/csrf");
    private record Row(String status, boolean mustChange, Instant passwordChangedAt) {}
    private final JdbcClient jdbc;
    public SessionGuardFilter(JdbcClient jdbc) { this.jdbc = jdbc; }

    @Override
    protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain chain) throws ServletException, IOException {
        Authentication a = SecurityContextHolder.getContext().getAuthentication();
        if (a == null || !(a.getPrincipal() instanceof UserPrincipal p) || !req.getRequestURI().startsWith("/api/")) { chain.doFilter(req, res); return; }
        List<Row> rows = jdbc.sql("SELECT status, must_change_password, password_changed_at FROM app_user WHERE id = :id").param("id", p.id())
                .query((rs, n) -> { Timestamp t = rs.getTimestamp(3); return new Row(rs.getString(1), rs.getBoolean(2), t == null ? Instant.EPOCH : t.toInstant()); }).list();
        HttpSession s = req.getSession(false);
        Object authAt = s == null ? null : s.getAttribute(AUTH_AT);
        boolean gone = rows.isEmpty() || !"ACTIVE".equals(rows.get(0).status()) || (authAt instanceof Instant at && rows.get(0).passwordChangedAt().isAfter(at));
        if (gone) {
            if (s != null) s.invalidate();
            SecurityContextHolder.clearContext();
            write(res, 401, "Sign-in needed", "Please sign in again.", null);
            return;
        }
        if (rows.get(0).mustChange() && !ALLOWED_WHEN_MUST_CHANGE.contains(req.getRequestURI())) {
            write(res, 403, "Password change needed", "Change your temporary password before doing anything else.", "PASSWORD_CHANGE_REQUIRED");
            return;
        }
        chain.doFilter(req, res);
    }

    private static void write(HttpServletResponse res, int status, String title, String detail, String code) throws IOException {
        res.setStatus(status); res.setContentType("application/problem+json"); res.setCharacterEncoding("UTF-8");
        res.getOutputStream().write(("{\"title\":\"" + title + "\",\"status\":" + status + ",\"detail\":\"" + detail + "\"" + (code == null ? "" : ",\"code\":\"" + code + "\"") + "}").getBytes(StandardCharsets.UTF_8));
    }
}
