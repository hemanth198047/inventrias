package com.abhis.retail.core;

import com.abhis.retail.core.security.AccessPolicy;
import com.abhis.retail.core.security.AccessPolicy.Grant;
import org.junit.jupiter.api.Test;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;

class AccessPolicyTest {
    private final UUID shopA = UUID.randomUUID(), shopB = UUID.randomUUID(), warehouse = UUID.randomUUID();
    @Test void denyByDefault() {
        AccessPolicy none = new AccessPolicy(List.of());
        assertFalse(none.hasAnywhere("catalogue.read")); assertFalse(none.can("catalogue.read", shopA)); assertFalse(none.canGlobally("catalogue.read"));
        assertTrue(none.scopeFor("catalogue.read").isEmpty());
    }
    @Test void locationScopedGrantDoesNotLeakToOtherLocations() {
        AccessPolicy p = new AccessPolicy(List.of(new Grant(Set.of("catalogue.read"), shopA)));
        assertTrue(p.can("catalogue.read", shopA)); assertFalse(p.can("catalogue.read", shopB));
        assertFalse(p.canGlobally("catalogue.read")); assertTrue(p.hasAnywhere("catalogue.read")); assertFalse(p.can("catalogue.write", shopA));
    }
    @Test void globalGrantCoversEveryLocation() {
        AccessPolicy owner = new AccessPolicy(List.of(new Grant(Set.of("catalogue.read", "user.manage"), null)));
        assertTrue(owner.can("catalogue.read", shopA)); assertTrue(owner.can("catalogue.read", UUID.randomUUID()));
        assertTrue(owner.canGlobally("user.manage")); assertTrue(owner.scopeFor("catalogue.read").allLocations());
    }
    @Test void multipleScopedGrantsUnion() {
        AccessPolicy p = new AccessPolicy(List.of(new Grant(Set.of("catalogue.read"), shopA), new Grant(Set.of("catalogue.read"), warehouse), new Grant(Set.of("catalogue.write"), shopA)));
        assertEquals(Set.of(shopA, warehouse), p.scopeFor("catalogue.read").locations());
        assertTrue(p.can("catalogue.write", shopA)); assertFalse(p.can("catalogue.write", warehouse));
    }
    @Test void entityWideActionsNeedAGlobalGrant() {
        assertFalse(new AccessPolicy(List.of(new Grant(Set.of("user.manage"), shopA))).canGlobally("user.manage"));
    }
    @Test void nullLocationIsRejectedNotTreatedAsWildcard() {
        AccessPolicy owner = new AccessPolicy(List.of(new Grant(Set.of("catalogue.read"), null)));
        assertThrows(IllegalArgumentException.class, () -> owner.can("catalogue.read", null));
    }
}
