package com.abhis.retail.common;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import java.util.UUID;

/**
 * The pilot runs ONE legal entity (decision D-004). Everything is keyed by entity_id so adding entities is additive;
 * until then this resolves the single entity and refuses to guess if more than one exists.
 */
@Component
public class EntityContext {
    private final JdbcClient jdbc;
    private volatile UUID cached;
    public EntityContext(JdbcClient jdbc) { this.jdbc = jdbc; }

    public UUID currentEntityId() {
        UUID c = cached;
        if (c != null) return c;
        var ids = jdbc.sql("SELECT id FROM org_entity ORDER BY created_at, id").query(UUID.class).list();
        if (ids.isEmpty()) throw new Errors.Conflict("The business has not been set up yet.");
        if (ids.size() > 1) throw new IllegalStateException("Multiple legal entities exist; multi-entity routing is not implemented yet.");
        cached = ids.get(0);
        return cached;
    }
}
