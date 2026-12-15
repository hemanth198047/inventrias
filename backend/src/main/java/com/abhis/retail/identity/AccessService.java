package com.abhis.retail.identity;

import com.abhis.retail.core.security.AccessPolicy;
import com.abhis.retail.core.security.AccessPolicy.Grant;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * Server-side authorisation. Every action calls a require* method; the UI only mirrors this. Grants are re-read per
 * request (cached for that request only) so revocation is immediate. Deny by default.
 */
@Service
public class AccessService {
    private static final String ATTR = AccessService.class.getName() + ".policy";
    private final JdbcClient jdbc;
    public AccessService(JdbcClient jdbc) { this.jdbc = jdbc; }

    public UserPrincipal currentUser() {
        Authentication a = SecurityContextHolder.getContext().getAuthentication();
        if (a != null && a.getPrincipal() instanceof UserPrincipal p) return p;
        throw new AccessDeniedException("not authenticated");
    }
    public UUID currentUserId() { return currentUser().id(); }

    public AccessPolicy policy() {
        UUID uid = currentUserId();
        RequestAttributes ra = RequestContextHolder.getRequestAttributes();
        if (ra != null && ra.getAttribute(ATTR, RequestAttributes.SCOPE_REQUEST) instanceof AccessPolicy cached) return cached;
        AccessPolicy loaded = load(uid);
        if (ra != null) ra.setAttribute(ATTR, loaded, RequestAttributes.SCOPE_REQUEST);
        return loaded;
    }

    private AccessPolicy load(UUID userId) {
        List<Grant> grants = new ArrayList<>(jdbc.sql("""
                SELECT ura.location_id, array_agg(DISTINCT rp.permission_code) AS perms
                FROM user_role_assignment ura
                JOIN app_user u ON u.id = ura.user_id AND u.status = 'ACTIVE'
                JOIN role_permission rp ON rp.role_id = ura.role_id
                WHERE ura.user_id = :uid
                GROUP BY ura.location_id""")
                .param("uid", userId)
                .query((rs, n) -> {
                    Set<String> perms = new HashSet<>(Arrays.asList((String[]) rs.getArray("perms").getArray()));
                    return new Grant(perms, rs.getObject("location_id", UUID.class));
                }).list());
        return new AccessPolicy(grants);
    }

    public List<String> allPermissionCodes() { return jdbc.sql("SELECT code FROM permission ORDER BY code").query(String.class).list(); }

    /** Held at ANY location: entity-wide master-data reads and menu visibility. */
    public void requireAnywhere(String permission) { if (!policy().hasAnywhere(permission)) throw new AccessDeniedException("missing " + permission); }
    /** Held for ALL locations: entity-wide changes (central catalogue, locations, users). */
    public void requireGlobal(String permission) { if (!policy().canGlobally(permission)) throw new AccessDeniedException("missing global " + permission); }
    /** Held at one specific location: location-owned data. */
    public void requireAt(String permission, UUID locationId) { if (!policy().can(permission, locationId)) throw new AccessDeniedException("missing " + permission + " at location"); }
}
