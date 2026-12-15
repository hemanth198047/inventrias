package com.abhis.retail.identity;

import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.userdetails.UserDetails;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.UUID;

/** Authenticated identity held in the session. Carries NO permissions: each request re-reads role assignments so revocation is immediate. */
public final class UserPrincipal implements UserDetails {
    private static final long serialVersionUID = 1L;
    private final UUID id; private final String username; private final String displayName; private final String passwordHash;
    private final boolean enabled; private final Instant lockedUntil; private final boolean mustChangePassword;

    public UserPrincipal(UUID id, String username, String displayName, String passwordHash, boolean enabled, Instant lockedUntil, boolean mustChangePassword) {
        this.id = id; this.username = username; this.displayName = displayName; this.passwordHash = passwordHash;
        this.enabled = enabled; this.lockedUntil = lockedUntil; this.mustChangePassword = mustChangePassword;
    }
    public UUID id() { return id; }
    public String displayName() { return displayName; }
    public boolean mustChangePassword() { return mustChangePassword; }

    @Override public Collection<? extends GrantedAuthority> getAuthorities() { return List.of(); }
    @Override public String getPassword() { return passwordHash; }
    @Override public String getUsername() { return username; }
    @Override public boolean isAccountNonExpired() { return true; }
    @Override public boolean isAccountNonLocked() { return lockedUntil == null || lockedUntil.isBefore(Instant.now()); }
    @Override public boolean isCredentialsNonExpired() { return true; }
    @Override public boolean isEnabled() { return enabled; }
}
