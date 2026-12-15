package com.abhis.retail.audit;

import com.abhis.retail.identity.AccessService;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.OffsetDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/audit")
public class AuditController {
    public record AuditRow(long id, OffsetDateTime occurredAt, String actor, String action, String entityType, String entityId, String detail) {}
    private final JdbcClient jdbc; private final AccessService access;
    public AuditController(JdbcClient jdbc, AccessService access) { this.jdbc = jdbc; this.access = access; }

    /** Newest first. Requires audit.read at all locations (the trail is entity-wide). */
    @GetMapping
    public List<AuditRow> list(@RequestParam(required = false) String entityType, @RequestParam(required = false) String entityId,
                               @RequestParam(defaultValue = "50") int limit) {
        access.requireGlobal("audit.read");
        StringBuilder sql = new StringBuilder("SELECT id, occurred_at, actor_username, action, entity_type, entity_id, detail::text AS detail FROM audit_log WHERE true");
        Map<String, Object> p = new HashMap<>();
        if (entityType != null && !entityType.isBlank()) { sql.append(" AND entity_type = :et"); p.put("et", entityType); }
        if (entityId != null && !entityId.isBlank()) { sql.append(" AND entity_id = :eid"); p.put("eid", entityId); }
        sql.append(" ORDER BY id DESC LIMIT :lim");
        p.put("lim", Math.max(1, Math.min(limit, 200)));
        return jdbc.sql(sql.toString()).params(p).query((rs, n) -> new AuditRow(rs.getLong("id"), rs.getObject("occurred_at", OffsetDateTime.class),
                rs.getString("actor_username"), rs.getString("action"), rs.getString("entity_type"), rs.getString("entity_id"), rs.getString("detail"))).list();
    }
}
