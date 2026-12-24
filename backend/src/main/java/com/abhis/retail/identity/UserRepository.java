package com.abhis.retail.identity;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.util.Optional;
import java.util.UUID;

@Repository
public class UserRepository {
    private final JdbcClient jdbc;
    public UserRepository(JdbcClient jdbc) { this.jdbc = jdbc; }

    public Optional<UserPrincipal> findByUsername(String username) {
        return jdbc.sql("""
                SELECT id, username::text AS username, display_name, password_hash, status, must_change_password, locked_until
                FROM app_user WHERE username = :u""")
                .param("u", username)
                .query((rs, n) -> {
                    Timestamp lu = rs.getTimestamp("locked_until");
                    return new UserPrincipal(rs.getObject("id", UUID.class), rs.getString("username"), rs.getString("display_name"),
                            rs.getString("password_hash"), "ACTIVE".equals(rs.getString("status")),
                            lu == null ? null : lu.toInstant(), rs.getBoolean("must_change_password"));
                }).optional();
    }
    public boolean anyUsers() { return jdbc.sql("SELECT EXISTS (SELECT 1 FROM app_user)").query(Boolean.class).single(); }
    public void recordSuccess(UUID userId) {
        jdbc.sql("UPDATE app_user SET failed_login_count = 0, locked_until = NULL, last_login_at = now() WHERE id = :id").param("id", userId).update();
    }
    /** Increments the failure counter and locks the account when the threshold is reached. */
    public void recordFailure(String username, int maxFailures, int lockMinutes) {
        jdbc.sql("""
                UPDATE app_user SET
                  failed_login_count = CASE WHEN failed_login_count + 1 >= :max THEN 0 ELSE failed_login_count + 1 END,
                  locked_until = CASE WHEN failed_login_count + 1 >= :max THEN now() + make_interval(mins => :mins) ELSE locked_until END
                WHERE username = :u""")
                .param("max", maxFailures).param("mins", lockMinutes).param("u", username).update();
    }
    public UUID create(String username, String displayName, String passwordHash, boolean mustChange) {
        return jdbc.sql("INSERT INTO app_user(username, display_name, password_hash, must_change_password) VALUES (:u, :d, :h, :m) RETURNING id")
                .param("u", username).param("d", displayName).param("h", passwordHash).param("m", mustChange).query(UUID.class).single();
    }
    public void setPassword(UUID userId, String hash) {
        jdbc.sql("UPDATE app_user SET password_hash = :h, must_change_password = false, password_changed_at = :at WHERE id = :id").param("h", hash).param("at", java.sql.Timestamp.from(java.time.Instant.now())).param("id", userId).update();
    }
    public String passwordHash(UUID userId) { return jdbc.sql("SELECT password_hash FROM app_user WHERE id = :id").param("id", userId).query(String.class).single(); }
    public void assignRole(UUID userId, String roleCode, UUID locationIdOrNull, UUID byOrNull) {
        jdbc.sql("""
                INSERT INTO user_role_assignment(user_id, role_id, location_id, created_by)
                SELECT :uid, r.id, :loc, :by FROM role r WHERE r.code = :role
                ON CONFLICT DO NOTHING""")
                .param("uid", userId).param("loc", locationIdOrNull).param("by", byOrNull).param("role", roleCode).update();
    }
    /** Administrator-set temporary password: the user must replace it at next sign-in, the lock is cleared, and sessions begun earlier stop working. */
    public void setTemporaryPassword(UUID userId, String hash) {
        jdbc.sql("UPDATE app_user SET password_hash = :h, must_change_password = true, failed_login_count = 0, locked_until = NULL, password_changed_at = :at WHERE id = :id")
                .param("h", hash).param("at", java.sql.Timestamp.from(java.time.Instant.now())).param("id", userId).update();
    }
}
