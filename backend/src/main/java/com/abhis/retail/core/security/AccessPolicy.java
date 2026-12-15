package com.abhis.retail.core.security;

import java.util.Collection;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

/** Pure permission + location-scope evaluation. Deny by default; no deny rules, so evaluation is order-independent. */
public final class AccessPolicy {
    public record Grant(Set<String> permissions, UUID locationId) { public Grant { permissions = Set.copyOf(permissions); } }
    public record Scope(boolean allLocations, Set<UUID> locations) {
        public static final Scope NONE = new Scope(false, Set.of());
        public boolean isEmpty() { return !allLocations && locations.isEmpty(); }
        public boolean includes(UUID locationId) { return allLocations || locations.contains(locationId); }
    }
    private final Collection<Grant> grants;
    public AccessPolicy(Collection<Grant> grants) { this.grants = java.util.List.copyOf(grants); }
    public boolean hasAnywhere(String permission) { return !scopeFor(permission).isEmpty(); }
    public boolean can(String permission, UUID locationId) {
        if (locationId == null) throw new IllegalArgumentException("locationId required; use canGlobally for entity-wide actions");
        return scopeFor(permission).includes(locationId);
    }
    public boolean canGlobally(String permission) { return scopeFor(permission).allLocations(); }
    public Scope scopeFor(String permission) {
        boolean all = false; Set<UUID> locs = new HashSet<>();
        for (Grant g : grants) {
            if (!g.permissions().contains(permission)) continue;
            if (g.locationId() == null) all = true; else locs.add(g.locationId());
        }
        return (all || !locs.isEmpty()) ? new Scope(all, Set.copyOf(locs)) : Scope.NONE;
    }
}
