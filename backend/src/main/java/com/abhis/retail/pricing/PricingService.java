package com.abhis.retail.pricing;

import com.abhis.retail.audit.AuditService;
import com.abhis.retail.common.EntityContext;
import com.abhis.retail.common.Errors;
import com.abhis.retail.identity.AccessService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.*;

/** Promotions. The best single promotion per line applies; promotions never stack. A discount from a promotion is not subject to the cashier discount limit. */
@Service
public class PricingService {
    public record PromotionIn(@NotBlank @Size(max = 120) String name, @NotBlank String kind, @NotNull @Positive BigDecimal value, UUID variantId, UUID locationId,
                              BigDecimal minQty, @NotNull LocalDate validFrom, @NotNull LocalDate validTo) {}
    public record PromotionOut(UUID id, String name, String kind, BigDecimal value, UUID variantId, UUID locationId, BigDecimal minQty, LocalDate validFrom, LocalDate validTo, boolean active, int version) {}
    public record QuoteLineIn(@NotNull UUID variantId, @NotNull BigDecimal quantity, BigDecimal unitPrice) {}
    public record QuoteIn(@NotNull UUID locationId, @NotEmpty @Valid List<QuoteLineIn> lines) {}
    public record QuoteLineOut(UUID variantId, BigDecimal quantity, BigDecimal unitPrice, BigDecimal gross, UUID promotionId, String promotionName, BigDecimal discountAmount, BigDecimal net) {}

    private final JdbcClient jdbc; private final EntityContext entity; private final AccessService access; private final AuditService audit;
    public PricingService(JdbcClient jdbc, EntityContext entity, AccessService access, AuditService audit) { this.jdbc = jdbc; this.entity = entity; this.access = access; this.audit = audit; }

    @Transactional
    public PromotionOut create(PromotionIn in) {
        access.requireGlobal("pricing.manage");
        if (!(in.kind().equals("PERCENT_OFF") || in.kind().equals("AMOUNT_OFF"))) throw new Errors.Invalid("Kind must be PERCENT_OFF or AMOUNT_OFF.");
        if (in.value().stripTrailingZeros().scale() > 2) throw new Errors.Invalid("Value can have at most 2 decimals.");
        if (in.kind().equals("PERCENT_OFF") && in.value().compareTo(BigDecimal.valueOf(100)) > 0) throw new Errors.Invalid("A percentage cannot be above 100.");
        if (in.validTo().isBefore(in.validFrom())) throw new Errors.Invalid("The end date is before the start date.");
        BigDecimal minQty = in.minQty() == null ? BigDecimal.ONE : in.minQty();
        if (minQty.signum() <= 0) throw new Errors.Invalid("Minimum quantity must be above zero.");
        UUID e = entity.currentEntityId();
        if (in.variantId() != null) jdbc.sql("SELECT 1 FROM product_variant WHERE id = :v AND entity_id = :e").param("v", in.variantId()).param("e", e).query(Integer.class).optional().orElseThrow(() -> new Errors.Invalid("Choose an existing item."));
        UUID id = jdbc.sql("INSERT INTO promotion(entity_id, name, kind, value, variant_id, location_id, min_qty, valid_from, valid_to, created_by) VALUES (:e,:n,:k,:v,:vi,:l,:m,:f,:t,:u) RETURNING id")
                .param("e", e).param("n", in.name().trim()).param("k", in.kind()).param("v", in.value()).param("vi", in.variantId()).param("l", in.locationId()).param("m", minQty).param("f", in.validFrom()).param("t", in.validTo()).param("u", access.currentUserId()).query(UUID.class).single();
        audit.record("PROMOTION_CREATED", "promotion", id.toString(), in.locationId(), Map.of("name", in.name()));
        return get(id);
    }

    @Transactional
    public PromotionOut setActive(UUID id, boolean active, int version) {
        access.requireGlobal("pricing.manage");
        int n = jdbc.sql("UPDATE promotion SET is_active = :a WHERE id = :i AND entity_id = :e AND version = :v").param("a", active).param("i", id).param("e", entity.currentEntityId()).param("v", version).update();
        if (n == 0) { get(id); throw new Errors.Conflict("The promotion was changed by someone else; reload it."); }
        audit.record(active ? "PROMOTION_ENABLED" : "PROMOTION_DISABLED", "promotion", id.toString(), null, Map.of());
        return get(id);
    }

    public List<PromotionOut> list(boolean onlyCurrent) {
        access.requireAnywhere("pricing.read");
        return jdbc.sql("SELECT id FROM promotion WHERE entity_id = :e" + (onlyCurrent ? " AND is_active AND CURRENT_DATE BETWEEN valid_from AND valid_to" : "") + " ORDER BY valid_from DESC, name")
                .param("e", entity.currentEntityId()).query(UUID.class).list().stream().map(this::get).toList();
    }

    public PromotionOut get(UUID id) {
        access.requireAnywhere("pricing.read");
        return jdbc.sql("SELECT id, name, kind, value, variant_id, location_id, min_qty, valid_from, valid_to, is_active, version FROM promotion WHERE id = :i AND entity_id = :e").param("i", id).param("e", entity.currentEntityId())
                .query((rs, n) -> new PromotionOut(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getBigDecimal(4), rs.getObject(5, UUID.class), rs.getObject(6, UUID.class), rs.getBigDecimal(7), rs.getObject(8, LocalDate.class), rs.getObject(9, LocalDate.class), rs.getBoolean(10), rs.getInt(11)))
                .optional().orElseThrow(() -> new Errors.NotFound("Promotion not found."));
    }

    private BigDecimal discount(String kind, BigDecimal value, BigDecimal qty, BigDecimal gross) {
        BigDecimal d = kind.equals("PERCENT_OFF") ? gross.multiply(value).divide(BigDecimal.valueOf(100), 2, RoundingMode.HALF_UP) : value.multiply(qty).setScale(2, RoundingMode.HALF_UP);
        return d.min(gross);
    }

    /** Best applicable promotion for a line, or null. */
    private record Hit(UUID id, String name, BigDecimal discount) {}
    private Hit best(UUID loc, UUID variantId, BigDecimal qty, BigDecimal gross, LocalDate on) {
        Hit best = null;
        var rows = jdbc.sql("""
                SELECT id, name, kind, value FROM promotion WHERE entity_id = :e AND is_active AND :d BETWEEN valid_from AND valid_to AND min_qty <= :q
                  AND (variant_id IS NULL OR variant_id = :v) AND (location_id IS NULL OR location_id = :l)""")
                .param("e", entity.currentEntityId()).param("d", on).param("q", qty).param("v", variantId).param("l", loc)
                .query((rs, n) -> new Object[]{rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getBigDecimal(4)}).list();
        for (Object[] r : rows) {
            BigDecimal d = discount((String) r[2], (BigDecimal) r[3], qty, gross);
            if (d.signum() > 0 && (best == null || d.compareTo(best.discount()) > 0)) best = new Hit((UUID) r[0], (String) r[1], d);
        }
        return best;
    }

    /** What the POS shows before the sale. The sale itself re-checks the chosen promotion, so a stale or forged quote cannot lower a price. */
    public List<QuoteLineOut> quote(QuoteIn in) {
        access.requireAt("pricing.read", in.locationId());
        List<QuoteLineOut> out = new ArrayList<>();
        for (QuoteLineIn l : in.lines()) {
            if (l.quantity().signum() <= 0) throw new Errors.Invalid("Quantity must be above zero.");
            BigDecimal price = l.unitPrice() != null ? l.unitPrice() : jdbc.sql("SELECT standard_selling_price FROM product_variant WHERE id = :v AND entity_id = :e").param("v", l.variantId()).param("e", entity.currentEntityId()).query(BigDecimal.class).optional().orElseThrow(() -> new Errors.NotFound("Item not found."));
            if (price == null) throw new Errors.Invalid("That item has no selling price.");
            BigDecimal gross = l.quantity().multiply(price).setScale(2, RoundingMode.HALF_UP);
            Hit h = best(in.locationId(), l.variantId(), l.quantity(), gross, LocalDate.now());
            out.add(new QuoteLineOut(l.variantId(), l.quantity(), price, gross, h == null ? null : h.id(), h == null ? null : h.name(), h == null ? BigDecimal.ZERO : h.discount(), gross.subtract(h == null ? BigDecimal.ZERO : h.discount())));
        }
        return out;
    }

    /** Used by the sale: the discount a named promotion gives this line today, or an error if it does not apply. */
    public BigDecimal discountForSale(UUID promotionId, UUID loc, UUID variantId, BigDecimal qty, BigDecimal gross, LocalDate on) {
        var r = jdbc.sql("SELECT kind, value, variant_id, location_id, min_qty, valid_from, valid_to, is_active FROM promotion WHERE id = :i AND entity_id = :e").param("i", promotionId).param("e", entity.currentEntityId())
                .query((rs, n) -> new Object[]{rs.getString(1), rs.getBigDecimal(2), rs.getObject(3, UUID.class), rs.getObject(4, UUID.class), rs.getBigDecimal(5), rs.getObject(6, LocalDate.class), rs.getObject(7, LocalDate.class), rs.getBoolean(8)}).optional()
                .orElseThrow(() -> new Errors.Invalid("That promotion does not exist."));
        boolean ok = (Boolean) r[7] && !on.isBefore((LocalDate) r[5]) && !on.isAfter((LocalDate) r[6]) && qty.compareTo((BigDecimal) r[4]) >= 0
                && (r[2] == null || r[2].equals(variantId)) && (r[3] == null || r[3].equals(loc));
        if (!ok) throw new Errors.Invalid("That promotion does not apply to this item, quantity, place or date.");
        return discount((String) r[0], (BigDecimal) r[1], qty, gross);
    }
}
