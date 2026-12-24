package com.abhis.retail.identity;

import com.abhis.retail.audit.AuditService;
import com.abhis.retail.common.Errors;
import com.abhis.retail.core.security.PasswordPolicy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.jdbc.core.simple.JdbcClient;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.*;

/**
 * Forgotten-password reset by email. Off unless retail.mail.enabled is true AND an SMTP host is configured, so nothing is ever sent by accident.
 * Requesting a reset gives the same answer whether or not the account exists (no account guessing). A link works once, for a short time, and only
 * its hash is stored. Using it sets a new password, ends other sessions (the session guard compares password_changed_at), clears a lock, and leaves
 * two-step sign-in untouched, so a stolen mailbox alone does not open an account that has it switched on.
 */
@Service
public class PasswordResetService {
    private static final Logger log = LoggerFactory.getLogger(PasswordResetService.class);
    private static final SecureRandom RNG = new SecureRandom();
    static final int MAX_PER_HOUR = 3;

    private final JdbcClient jdbc; private final AuditService audit; private final PasswordEncoder encoder; private final UserRepository users;
    private final ObjectProvider<JavaMailSender> mail; private final boolean enabled; private final String from, publicUrl, smtpHost; private final int minutes;

    public PasswordResetService(JdbcClient jdbc, AuditService audit, PasswordEncoder encoder, UserRepository users, ObjectProvider<JavaMailSender> mail,
                                @Value("${retail.mail.enabled:false}") boolean enabled, @Value("${retail.mail.from:}") String from, @Value("${retail.mail.public-url:}") String publicUrl,
                                @Value("${spring.mail.host:}") String smtpHost, @Value("${retail.mail.reset-minutes:30}") int minutes) {
        this.jdbc = jdbc; this.audit = audit; this.encoder = encoder; this.users = users; this.mail = mail; this.enabled = enabled; this.from = from; this.publicUrl = publicUrl; this.smtpHost = smtpHost; this.minutes = minutes;
    }

    public boolean available() { return enabled && !smtpHost.isBlank() && !from.isBlank() && !publicUrl.isBlank() && mail.getIfAvailable() != null; }

    static String hash(String token) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8))); }
        catch (java.security.NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }

    /** Never reveals whether the account exists. Throws only when the feature is not switched on. */
    public void request(String usernameOrEmail) {
        if (!available()) throw new Errors.Conflict("Password reset by email is not switched on here. Ask the owner to reset your password.");
        String id = usernameOrEmail == null ? "" : usernameOrEmail.trim();
        if (id.isEmpty()) return;
        var u = jdbc.sql("SELECT id, username::text, email::text FROM app_user WHERE status = 'ACTIVE' AND email IS NOT NULL AND (username = :i OR email = :i) LIMIT 1").param("i", id)
                .query((rs, n) -> new String[]{rs.getString(1), rs.getString(2), rs.getString(3)}).optional().orElse(null);
        if (u == null) { audit.recordAs(null, null, "PASSWORD_RESET_REQUEST_UNKNOWN", "user", null, null, Map.of()); return; }
        UUID userId = UUID.fromString(u[0]);
        int recent = jdbc.sql("SELECT count(*) FROM password_reset_token WHERE user_id = :u AND created_at > now() - interval '1 hour'").param("u", userId).query(Integer.class).single();
        if (recent >= MAX_PER_HOUR) { audit.recordAs(userId, u[1], "PASSWORD_RESET_THROTTLED", "user", u[0], null, Map.of()); return; }
        byte[] raw = new byte[32]; RNG.nextBytes(raw);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(raw);
        jdbc.sql("INSERT INTO password_reset_token(user_id, token_hash, expires_at) VALUES (:u, :h, :x)").param("u", userId).param("h", hash(token))
                .param("x", Timestamp.from(Instant.now().plusSeconds(minutes * 60L))).update();
        String link = publicUrl.replaceAll("/+$", "") + "/reset-password?token=" + token;
        try {
            var m = new SimpleMailMessage(); m.setFrom(from); m.setTo(u[2]); m.setSubject("Reset your password");
            m.setText("Someone asked to reset the password for the account \"" + u[1] + "\".\n\nTo choose a new password, open this link within " + minutes + " minutes:\n" + link
                    + "\n\nIf you did not ask for this, ignore this email; your password has not changed.");
            mail.getObject().send(m);
            audit.recordAs(userId, u[1], "PASSWORD_RESET_REQUESTED", "user", u[0], null, Map.of());
        } catch (RuntimeException e) {
            log.warn("Password reset email could not be sent: {}", e.getClass().getSimpleName());
            audit.recordAs(userId, u[1], "PASSWORD_RESET_EMAIL_FAILED", "user", u[0], null, Map.of("error", e.getClass().getSimpleName()));
        }
    }

    @Transactional
    public void redeem(String token, String newPassword) {
        if (token == null || token.isBlank()) throw new Errors.Invalid("This reset link is not valid.");
        var row = jdbc.sql("SELECT t.id, t.user_id, a.username::text FROM password_reset_token t JOIN app_user a ON a.id = t.user_id WHERE t.token_hash = :h AND t.used_at IS NULL AND t.expires_at > now() AND a.status = 'ACTIVE' FOR UPDATE OF t")
                .param("h", hash(token.trim())).query((rs, n) -> new Object[]{rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getString(3)}).optional()
                .orElseThrow(() -> new Errors.Invalid("This reset link has expired or was already used. Ask for a new one."));
        List<String> problems = PasswordPolicy.problems(newPassword, (String) row[2]);
        if (!problems.isEmpty()) throw new Errors.Invalid(String.join(" ", problems));
        UUID userId = (UUID) row[1];
        users.setPassword(userId, encoder.encode(newPassword));
        jdbc.sql("UPDATE app_user SET failed_login_count = 0, locked_until = NULL WHERE id = :u").param("u", userId).update();
        jdbc.sql("UPDATE password_reset_token SET used_at = now() WHERE user_id = :u AND used_at IS NULL").param("u", userId).update();
        audit.recordAs(userId, (String) row[2], "PASSWORD_RESET_DONE", "user", userId.toString(), null, Map.of());
    }
}
