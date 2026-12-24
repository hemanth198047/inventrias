package com.abhis.retail.identity;

import com.abhis.retail.audit.AuditService;
import com.abhis.retail.common.Errors;
import com.abhis.retail.core.security.PasswordPolicy;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.*;

/**
 * Creating people and giving them access. Rules: only someone who can manage users at every location may do it; nobody can hand out a role holding
 * a permission they do not hold themselves; the last active owner cannot be disabled or stripped of the owner role; nobody can disable themselves or
 * reset their own password here (they use change-password). Disabling takes effect immediately because grants are read per request.
 */
@Service
public class UserAdminService {
    public record RoleGrant(@NotBlank String roleCode, UUID locationId) {}
    public record CreateUser(@NotBlank @Pattern(regexp = "[A-Za-z0-9._-]{3,40}", message = "Username: 3–40 letters, digits, . _ -") String username,
                             @NotBlank @Size(max = 120) String displayName, String email, String phone, @NotBlank String temporaryPassword, @Valid List<RoleGrant> roles) {}
    public record AssignmentOut(UUID id, String roleCode, String roleName, UUID locationId, String locationCode) {}
    public record UserOut(UUID id, String username, String displayName, String email, String phone, String status, boolean mustChangePassword, boolean locked,
                          boolean mfaEnabled, Instant lastLoginAt, List<AssignmentOut> assignments) {}
    public record RoleOut(String code, String name, String description, int permissionCount) {}

    private final JdbcClient jdbc; private final AccessService access; private final AuditService audit; private final UserRepository users; private final PasswordEncoder encoder; private final MfaService mfa;

    public UserAdminService(JdbcClient jdbc, AccessService access, AuditService audit, UserRepository users, PasswordEncoder encoder, MfaService mfa) {
        this.jdbc = jdbc; this.access = access; this.audit = audit; this.users = users; this.encoder = encoder; this.mfa = mfa;
    }

    public List<RoleOut> roles() {
        access.requireGlobal("role.read");
        return jdbc.sql("SELECT r.code, r.name, r.description, (SELECT count(*) FROM role_permission rp WHERE rp.role_id = r.id)::int FROM role r ORDER BY r.name")
                .query((rs, n) -> new RoleOut(rs.getString(1), rs.getString(2), rs.getString(3), rs.getInt(4))).list();
    }

    public List<UserOut> list() {
        access.requireGlobal("user.read");
        Map<UUID, List<AssignmentOut>> byUser = new HashMap<>();
        jdbc.sql("""
                SELECT a.user_id, a.id, r.code, r.name, a.location_id, l.code FROM user_role_assignment a JOIN role r ON r.id = a.role_id LEFT JOIN location l ON l.id = a.location_id
                ORDER BY r.name, l.code NULLS FIRST""")
                .query((rs, n) -> { byUser.computeIfAbsent(rs.getObject(1, UUID.class), k -> new ArrayList<>()).add(new AssignmentOut(rs.getObject(2, UUID.class), rs.getString(3), rs.getString(4), rs.getObject(5, UUID.class), rs.getString(6))); return 0; }).list();
        Set<UUID> mfaOn = new HashSet<>(jdbc.sql("SELECT user_id FROM user_mfa WHERE enabled").query(UUID.class).list());
        return jdbc.sql("SELECT id, username::text, display_name, email::text, phone, status, must_change_password, locked_until, last_login_at FROM app_user ORDER BY username")
                .query((rs, n) -> {
                    UUID id = rs.getObject(1, UUID.class); var lu = rs.getTimestamp(8); var ll = rs.getTimestamp(9);
                    return new UserOut(id, rs.getString(2), rs.getString(3), rs.getString(4), rs.getString(5), rs.getString(6), rs.getBoolean(7), lu != null && lu.toInstant().isAfter(Instant.now()),
                            mfaOn.contains(id), ll == null ? null : ll.toInstant(), byUser.getOrDefault(id, List.of()));
                }).list();
    }

    @Transactional
    public UUID create(CreateUser in) {
        access.requireGlobal("user.manage");
        List<String> problems = PasswordPolicy.problems(in.temporaryPassword(), in.username());
        if (!problems.isEmpty()) throw new Errors.Invalid("Temporary password: " + String.join(" ", problems));
        if (jdbc.sql("SELECT EXISTS (SELECT 1 FROM app_user WHERE username = :u)").param("u", in.username()).query(Boolean.class).single()) throw new Errors.Conflict("That username is taken.");
        UUID id = users.create(in.username(), in.displayName().trim(), encoder.encode(in.temporaryPassword()), true);
        jdbc.sql("UPDATE app_user SET email = :e, phone = :p WHERE id = :id").param("e", blankToNull(in.email())).param("p", blankToNull(in.phone())).param("id", id).update();
        if (in.roles() != null) for (RoleGrant g : in.roles()) grant(id, g);
        audit.record("USER_CREATED", "user", id.toString(), null, Map.of("username", in.username(), "roles", in.roles() == null ? 0 : in.roles().size()));
        return id;
    }

    @Transactional
    public void assign(UUID userId, RoleGrant g) {
        access.requireGlobal("user.manage"); requireUser(userId);
        grant(userId, g);
        audit.record("ROLE_ASSIGNED", "user", userId.toString(), g.locationId(), Map.of("role", g.roleCode()));
    }

    @Transactional
    public void revoke(UUID userId, UUID assignmentId) {
        access.requireGlobal("user.manage");
        var row = jdbc.sql("SELECT r.code FROM user_role_assignment a JOIN role r ON r.id = a.role_id WHERE a.id = :a AND a.user_id = :u").param("a", assignmentId).param("u", userId).query(String.class).optional()
                .orElseThrow(() -> new Errors.NotFound("That assignment does not exist."));
        jdbc.sql("DELETE FROM user_role_assignment WHERE id = :a").param("a", assignmentId).update();
        if (activeOwners() == 0) throw new Errors.Conflict("That would leave the business with no active owner.");   // rolls the delete back
        audit.record("ROLE_REVOKED", "user", userId.toString(), null, Map.of("role", row));
    }

    @Transactional
    public void setStatus(UUID userId, String status) {
        access.requireGlobal("user.manage"); requireUser(userId);
        if (!status.equals("ACTIVE") && !status.equals("DISABLED")) throw new Errors.Invalid("Status must be ACTIVE or DISABLED.");
        if (status.equals("DISABLED") && userId.equals(access.currentUserId())) throw new Errors.Invalid("You cannot disable your own account.");
        jdbc.sql("UPDATE app_user SET status = :s WHERE id = :id").param("s", status).param("id", userId).update();
        if (activeOwners() == 0) throw new Errors.Conflict("That would leave the business with no active owner.");
        audit.record(status.equals("DISABLED") ? "USER_DISABLED" : "USER_ENABLED", "user", userId.toString(), null, Map.of());
    }

    @Transactional
    public void resetPassword(UUID userId, String temporaryPassword) {
        access.requireGlobal("user.manage"); requireUser(userId);
        if (userId.equals(access.currentUserId())) throw new Errors.Invalid("Use \"change password\" for your own account.");
        String username = jdbc.sql("SELECT username::text FROM app_user WHERE id = :id").param("id", userId).query(String.class).single();
        List<String> problems = PasswordPolicy.problems(temporaryPassword, username);
        if (!problems.isEmpty()) throw new Errors.Invalid("Temporary password: " + String.join(" ", problems));
        users.setTemporaryPassword(userId, encoder.encode(temporaryPassword));
        audit.record("PASSWORD_RESET_BY_ADMIN", "user", userId.toString(), null, Map.of());
    }

    @Transactional
    public void unlock(UUID userId) {
        access.requireGlobal("user.manage"); requireUser(userId);
        jdbc.sql("UPDATE app_user SET failed_login_count = 0, locked_until = NULL WHERE id = :id").param("id", userId).update();
        audit.record("USER_UNLOCKED", "user", userId.toString(), null, Map.of());
    }

    public void resetMfa(UUID userId) { access.requireGlobal("user.manage"); requireUser(userId); mfa.disable(userId); audit.record("MFA_RESET", "user", userId.toString(), null, Map.of()); }

    // ---- helpers ----
    private void grant(UUID userId, RoleGrant g) {
        UUID roleId = jdbc.sql("SELECT id FROM role WHERE code = :c").param("c", g.roleCode()).query(UUID.class).optional().orElseThrow(() -> new Errors.Invalid("Unknown role \"" + g.roleCode() + "\"."));
        if (g.locationId() != null && jdbc.sql("SELECT count(*) FROM location WHERE id = :l").param("l", g.locationId()).query(Integer.class).single() == 0) throw new Errors.Invalid("Unknown location.");
        List<String> perms = jdbc.sql("SELECT permission_code FROM role_permission WHERE role_id = :r").param("r", roleId).query(String.class).list();
        var policy = access.policy();
        for (String p : perms) if (!policy.canGlobally(p)) throw new AccessDeniedException("You cannot give a role that includes " + p + ", which you do not have yourself.");
        if (jdbc.sql("SELECT count(*) FROM user_role_assignment WHERE user_id = :u AND role_id = :r AND location_id IS NOT DISTINCT FROM :l").param("u", userId).param("r", roleId).param("l", g.locationId()).query(Integer.class).single() > 0)
            throw new Errors.Conflict("They already have that role there.");
        users.assignRole(userId, g.roleCode(), g.locationId(), access.currentUserId());
    }
    private int activeOwners() {
        return jdbc.sql("""
                SELECT count(DISTINCT u.id) FROM app_user u JOIN user_role_assignment a ON a.user_id = u.id JOIN role r ON r.id = a.role_id
                WHERE u.status = 'ACTIVE' AND r.code = 'OWNER' AND a.location_id IS NULL""").query(Integer.class).single();
    }
    private void requireUser(UUID id) { if (jdbc.sql("SELECT count(*) FROM app_user WHERE id = :id").param("id", id).query(Integer.class).single() == 0) throw new Errors.NotFound("No such user."); }
    private static String blankToNull(String s) { return s == null || s.isBlank() ? null : s.trim(); }
}
