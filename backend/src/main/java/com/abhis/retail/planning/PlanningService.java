package com.abhis.retail.planning;

import com.abhis.retail.audit.AuditService;
import com.abhis.retail.common.EntityContext;
import com.abhis.retail.common.Errors;
import com.abhis.retail.core.security.AccessPolicy;
import com.abhis.retail.identity.AccessService;
import jakarta.validation.constraints.NotNull;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.*;

/**
 * Reorder rules and suggestions. Suggestions are advice only: nothing is ordered, approved or posted from here.
 * Quantity to order = target - (available + already ordered and not yet received), never negative.
 */
@Service
public class PlanningService {
    public record RuleIn(@NotNull UUID variantId, @NotNull UUID locationId, @NotNull BigDecimal minQty, @NotNull BigDecimal targetQty) {}
    public record RuleOut(UUID id, UUID variantId, String sku, UUID locationId, BigDecimal minQty, BigDecimal targetQty) {}
    public record Suggestion(UUID variantId, String sku, String name, UUID locationId, String locationCode, BigDecimal available, BigDecimal onOrder, BigDecimal minQty, BigDecimal targetQty, BigDecimal suggestedQty) {}

    private final JdbcClient jdbc; private final EntityContext entity; private final AccessService access; private final AuditService audit;
    public PlanningService(JdbcClient jdbc, EntityContext entity, AccessService access, AuditService audit) { this.jdbc = jdbc; this.entity = entity; this.access = access; this.audit = audit; }

    @Transactional
    public RuleOut upsert(RuleIn in) {
        access.requireAt("reorder.manage", in.locationId());
        if (in.minQty().signum() < 0 || in.targetQty().compareTo(in.minQty()) <= 0) throw new Errors.Invalid("The target must be above the minimum, and the minimum cannot be negative.");
        UUID e = entity.currentEntityId();
        UUID id = jdbc.sql("""
                INSERT INTO reorder_rule(entity_id, variant_id, location_id, min_qty, target_qty) VALUES (:e,:v,:l,:m,:t)
                ON CONFLICT (variant_id, location_id) DO UPDATE SET min_qty = EXCLUDED.min_qty, target_qty = EXCLUDED.target_qty, updated_at = now() RETURNING id""")
                .param("e", e).param("v", in.variantId()).param("l", in.locationId()).param("m", in.minQty()).param("t", in.targetQty()).query(UUID.class).single();
        audit.record("REORDER_RULE_SET", "reorder_rule", id.toString(), in.locationId(), Map.of("min", in.minQty().toPlainString(), "target", in.targetQty().toPlainString()));
        return jdbc.sql("SELECT r.id, r.variant_id, v.sku::text, r.location_id, r.min_qty, r.target_qty FROM reorder_rule r JOIN product_variant v ON v.id = r.variant_id WHERE r.id = :i").param("i", id)
                .query((rs, n) -> new RuleOut(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getString(3), rs.getObject(4, UUID.class), rs.getBigDecimal(5), rs.getBigDecimal(6))).single();
    }

    public List<Suggestion> suggestions() { return suggestions(entity.currentEntityId(), access.policy().scopeFor("reorder.read")); }

    public List<Suggestion> suggestions(UUID entityId, AccessPolicy.Scope scope) {
        if (scope.isEmpty()) throw new AccessDeniedException("missing reorder.read");
        String filter = scope.allLocations() ? "" : " AND r.location_id IN (:locs)";
        var q = jdbc.sql("""
                SELECT r.variant_id, v.sku::text, p.name, r.location_id, l.code::text, r.min_qty, r.target_qty,
                       coalesce((SELECT sum(b.on_hand - b.reserved) FROM stock_balance b WHERE b.variant_id = r.variant_id AND b.location_id = r.location_id), 0) AS available,
                       coalesce((SELECT sum(pl.ordered_qty - pl.received_qty) FROM purchase_order_line pl JOIN purchase_order po ON po.id = pl.po_id
                                 WHERE pl.variant_id = r.variant_id AND po.location_id = r.location_id AND po.status IN ('APPROVED','PARTIALLY_RECEIVED') AND pl.ordered_qty > pl.received_qty), 0) AS on_order
                FROM reorder_rule r JOIN product_variant v ON v.id = r.variant_id JOIN product p ON p.id = v.product_id JOIN location l ON l.id = r.location_id
                WHERE r.entity_id = :e""" + filter + " ORDER BY l.code, p.name").param("e", entityId);
        if (!scope.allLocations()) q = q.param("locs", scope.locations());
        List<Suggestion> out = new ArrayList<>();
        for (var s : q.query((rs, n) -> new Suggestion(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getObject(4, UUID.class), rs.getString(5), rs.getBigDecimal(8), rs.getBigDecimal(9), rs.getBigDecimal(6), rs.getBigDecimal(7), null)).list()) {
            if (s.available().compareTo(s.minQty()) > 0) continue;
            BigDecimal qty = s.targetQty().subtract(s.available()).subtract(s.onOrder());
            if (qty.signum() <= 0) continue;   // already covered by open orders
            out.add(new Suggestion(s.variantId(), s.sku(), s.name(), s.locationId(), s.locationCode(), s.available(), s.onOrder(), s.minQty(), s.targetQty(), qty));
        }
        return out;
    }
}
