package com.abhis.retail.insights;

import com.abhis.retail.audit.AuditService;
import com.abhis.retail.common.EntityContext;
import com.abhis.retail.common.Errors;
import com.abhis.retail.core.security.AccessPolicy;
import com.abhis.retail.identity.AccessService;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.*;

/**
 * Read-only views over the ledgers. Every number here is computed from sales, returns, stock and journal rows the user's locations allow;
 * nothing is cached or estimated. Net sales = invoiced taxable value less returned taxable value. Margin = net sales less cost of the units not returned.
 */
@Service
public class InsightsService {
    public record Money2(BigDecimal value) {}
    public record LocationRow(UUID locationId, String code, long invoices, BigDecimal netSales, BigDecimal margin) {}
    public record DayRow(LocalDate day, long invoices, BigDecimal netSales) {}
    public record ItemRow(UUID variantId, String sku, String name, BigDecimal qty, BigDecimal netSales, BigDecimal margin) {}
    public record MixRow(String method, BigDecimal amount) {}
    public record OwnerOverview(LocalDate from, LocalDate to, long invoices, BigDecimal netSales, BigDecimal gstCollected, BigDecimal returns, BigDecimal averageBill, BigDecimal grossMargin, BigDecimal marginPct,
                                BigDecimal receivables, BigDecimal payables, BigDecimal inventoryValue, BigDecimal cashOverShort, List<LocationRow> byLocation, List<DayRow> daily, List<ItemRow> topItems, List<MixRow> paymentMix) {}

    public record CompareRow(UUID locationId, String code, BigDecimal netSales, BigDecimal previousNetSales, BigDecimal changePct, BigDecimal margin, BigDecimal inventoryValue) {}
    public record AgeBucket(String bucket, BigDecimal value, BigDecimal qty) {}
    public record DeadStock(UUID variantId, String sku, String name, UUID locationId, String locationCode, BigDecimal onHand, BigDecimal value, LocalDate lastSold) {}
    public record Executive(LocalDate from, LocalDate to, List<CompareRow> locations, List<AgeBucket> ageing, List<DeadStock> deadStock) {}

    public record CoverRow(UUID variantId, String sku, String name, BigDecimal available, BigDecimal soldLast30, BigDecimal avgDaily, BigDecimal daysOfCover) {}
    public record PrevLine(UUID variantId, String sku, String name, BigDecimal lastQty, BigDecimal lastUnitCost) {}
    public record PreviousOrder(UUID supplierId, String supplierName, String poNumber, LocalDate orderDate, BigDecimal minOrderValue, Integer leadTimeDays, List<PrevLine> lines) {}
    public record BasketCheck(BigDecimal minOrderValue, BigDecimal basketValue, boolean meetsMinimum, BigDecimal shortBy) {}
    public record TermsIn(BigDecimal minOrderValue, Integer leadTimeDays) {}

    private final JdbcClient jdbc; private final EntityContext entity; private final AccessService access; private final AuditService audit;
    public InsightsService(JdbcClient jdbc, EntityContext entity, AccessService access, AuditService audit) { this.jdbc = jdbc; this.entity = entity; this.access = access; this.audit = audit; }

    private AccessPolicy.Scope scope(String perm) {
        var s = access.policy().scopeFor(perm);
        if (s.isEmpty()) throw new AccessDeniedException("missing " + perm);
        return s;
    }
    private Map<String, Object> params(AccessPolicy.Scope s, UUID only, LocalDate from, LocalDate to) {
        Map<String, Object> m = new HashMap<>(); m.put("e", entity.currentEntityId());
        if (only != null) { if (!s.includes(only)) throw new AccessDeniedException("no access to that location"); m.put("only", only); }
        if (!s.allLocations()) m.put("locs", s.locations());
        if (from != null) { m.put("from", from); m.put("to", to); }
        return m;
    }
    /** SQL fragment limiting {@code col} to the allowed (and optionally chosen) location(s). */
    private String locFilter(AccessPolicy.Scope s, UUID only, String col) {
        return (only != null ? " AND " + col + " = :only" : "") + (s.allLocations() ? "" : " AND " + col + " IN (:locs)");
    }
    private static LocalDate[] range(LocalDate from, LocalDate to) {
        LocalDate t = to == null ? LocalDate.now() : to, f = from == null ? t.minusDays(29) : from;
        if (f.isAfter(t)) throw new Errors.Invalid("The start date is after the end date.");
        if (f.plusDays(366).isBefore(t)) throw new Errors.Invalid("Choose a range of at most one year.");
        return new LocalDate[]{f, t};
    }
    private static BigDecimal pct(BigDecimal part, BigDecimal whole) { return whole.signum() == 0 ? BigDecimal.ZERO : part.multiply(BigDecimal.valueOf(100)).divide(whole, 2, RoundingMode.HALF_UP); }
    private static final String SOLD_DAY = "(s.sold_at AT TIME ZONE 'Asia/Kolkata')::date";

    public OwnerOverview owner(LocalDate fromIn, LocalDate toIn, UUID only) {
        var sc = scope("insights.owner"); LocalDate[] r = range(fromIn, toIn);
        var p = params(sc, only, r[0], r[1]);
        String lf = locFilter(sc, only, "s.location_id"), win = " AND " + SOLD_DAY + " BETWEEN :from AND :to";
        var tot = jdbc.sql("SELECT count(*), coalesce(sum(s.taxable),0), coalesce(sum(s.cgst+s.sgst+s.igst+s.cess),0) FROM sale s WHERE s.entity_id = :e" + lf + win).params(p)
                .query((rs, n) -> new BigDecimal[]{BigDecimal.valueOf(rs.getLong(1)), rs.getBigDecimal(2), rs.getBigDecimal(3)}).single();
        BigDecimal retTaxable = jdbc.sql("SELECT coalesce(sum(sl.ret_taxable),0) FROM sale_line sl JOIN sale s ON s.id = sl.sale_id WHERE s.entity_id = :e" + lf + win).params(p).query(BigDecimal.class).single();
        BigDecimal retTotal = jdbc.sql("SELECT coalesce(sum(sl.ret_total),0) FROM sale_line sl JOIN sale s ON s.id = sl.sale_id WHERE s.entity_id = :e" + lf + win).params(p).query(BigDecimal.class).single();
        BigDecimal retGst = retTotal.subtract(retTaxable);
        BigDecimal net = tot[1].subtract(retTaxable), gst = tot[2].subtract(retGst);
        BigDecimal cost = jdbc.sql("SELECT coalesce(sum((sl.quantity - sl.returned_qty) * sl.unit_cost),0) FROM sale_line sl JOIN sale s ON s.id = sl.sale_id WHERE s.entity_id = :e" + lf + win).params(p).query(BigDecimal.class).single();
        BigDecimal margin = net.subtract(cost).setScale(2, RoundingMode.HALF_UP);
        long invoices = tot[0].longValue();
        BigDecimal avg = invoices == 0 ? BigDecimal.ZERO : jdbc.sql("SELECT coalesce(sum(s.total),0) FROM sale s WHERE s.entity_id = :e" + lf + win).params(p).query(BigDecimal.class).single().divide(BigDecimal.valueOf(invoices), 2, RoundingMode.HALF_UP);

        String jlf = locFilter(sc, only, "je.location_id");
        BigDecimal recv = jdbc.sql("SELECT coalesce(sum(jl.debit - jl.credit),0) FROM journal_line jl JOIN journal_entry je ON je.id = jl.entry_id JOIN account a ON a.id = jl.account_id WHERE a.entity_id = :e AND a.code = '1100'" + jlf).params(p).query(BigDecimal.class).single();
        BigDecimal pay = jdbc.sql("SELECT coalesce(sum(jl.credit - jl.debit),0) FROM journal_line jl JOIN journal_entry je ON je.id = jl.entry_id JOIN account a ON a.id = jl.account_id WHERE a.entity_id = :e AND a.code = '2000'" + jlf).params(p).query(BigDecimal.class).single();
        BigDecimal over = jdbc.sql("SELECT coalesce(sum(jl.credit - jl.debit),0) FROM journal_line jl JOIN journal_entry je ON je.id = jl.entry_id JOIN account a ON a.id = jl.account_id WHERE a.entity_id = :e AND a.code = '5200' AND je.entry_date BETWEEN :from AND :to" + jlf).params(p).query(BigDecimal.class).single();
        BigDecimal inv = jdbc.sql("SELECT coalesce(sum(b.on_hand * b.avg_cost),0) FROM stock_balance b WHERE b.location_id IN (SELECT id FROM location WHERE entity_id = :e)" + locFilter(sc, only, "b.location_id")).params(p).query(BigDecimal.class).single().setScale(2, RoundingMode.HALF_UP);

        var byLoc = jdbc.sql("""
                SELECT s.location_id, l.code::text, count(DISTINCT s.id), coalesce(sum(sl.taxable - sl.ret_taxable),0), coalesce(sum((sl.taxable - sl.ret_taxable) - (sl.quantity - sl.returned_qty) * sl.unit_cost),0)
                FROM sale s JOIN sale_line sl ON sl.sale_id = s.id JOIN location l ON l.id = s.location_id WHERE s.entity_id = :e""" + lf + win + " GROUP BY s.location_id, l.code ORDER BY 4 DESC").params(p)
                .query((rs, n) -> new LocationRow(rs.getObject(1, UUID.class), rs.getString(2), rs.getLong(3), rs.getBigDecimal(4), rs.getBigDecimal(5).setScale(2, RoundingMode.HALF_UP))).list();
        var daily = jdbc.sql("SELECT " + SOLD_DAY + ", count(DISTINCT s.id), coalesce(sum(sl.taxable - sl.ret_taxable),0) FROM sale s JOIN sale_line sl ON sl.sale_id = s.id WHERE s.entity_id = :e" + lf + win + " GROUP BY 1 ORDER BY 1").params(p)
                .query((rs, n) -> new DayRow(rs.getObject(1, LocalDate.class), rs.getLong(2), rs.getBigDecimal(3))).list();
        var top = jdbc.sql("""
                SELECT sl.variant_id, v.sku::text, p.name, sum(sl.quantity - sl.returned_qty), sum(sl.taxable - sl.ret_taxable), sum((sl.taxable - sl.ret_taxable) - (sl.quantity - sl.returned_qty) * sl.unit_cost)
                FROM sale_line sl JOIN sale s ON s.id = sl.sale_id JOIN product_variant v ON v.id = sl.variant_id JOIN product p ON p.id = v.product_id WHERE s.entity_id = :e""" + lf + win + " GROUP BY sl.variant_id, v.sku, p.name ORDER BY 5 DESC LIMIT 10").params(p)
                .query((rs, n) -> new ItemRow(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getBigDecimal(4), rs.getBigDecimal(5), rs.getBigDecimal(6).setScale(2, RoundingMode.HALF_UP))).list();
        var mix = jdbc.sql("SELECT sp.method, sum(sp.amount) FROM sale_payment sp JOIN sale s ON s.id = sp.sale_id WHERE s.entity_id = :e" + lf + win + " GROUP BY sp.method ORDER BY 2 DESC").params(p)
                .query((rs, n) -> new MixRow(rs.getString(1), rs.getBigDecimal(2))).list();
        return new OwnerOverview(r[0], r[1], invoices, net, gst, retTotal, avg, margin, pct(margin, net), recv, pay, inv, over, byLoc, daily, top, mix);
    }

    public Executive executive(LocalDate fromIn, LocalDate toIn) {
        var sc = scope("insights.executive"); LocalDate[] r = range(fromIn, toIn);
        long days = java.time.temporal.ChronoUnit.DAYS.between(r[0], r[1]) + 1;
        var p = params(sc, null, r[0], r[1]); p.put("pfrom", r[0].minusDays(days)); p.put("pto", r[0].minusDays(1));
        String lf = locFilter(sc, null, "l.id");
        var rows = jdbc.sql("""
                SELECT l.id, l.code::text,
                  coalesce((SELECT sum(sl.taxable - sl.ret_taxable) FROM sale s JOIN sale_line sl ON sl.sale_id = s.id WHERE s.location_id = l.id AND %1$s BETWEEN :from AND :to), 0),
                  coalesce((SELECT sum(sl.taxable - sl.ret_taxable) FROM sale s JOIN sale_line sl ON sl.sale_id = s.id WHERE s.location_id = l.id AND %1$s BETWEEN :pfrom AND :pto), 0),
                  coalesce((SELECT sum((sl.taxable - sl.ret_taxable) - (sl.quantity - sl.returned_qty) * sl.unit_cost) FROM sale s JOIN sale_line sl ON sl.sale_id = s.id WHERE s.location_id = l.id AND %1$s BETWEEN :from AND :to), 0),
                  coalesce((SELECT sum(b.on_hand * b.avg_cost) FROM stock_balance b WHERE b.location_id = l.id), 0)
                FROM location l WHERE l.entity_id = :e AND l.is_active""".formatted(SOLD_DAY) + lf + " ORDER BY 3 DESC").params(p)
                .query((rs, n) -> new CompareRow(rs.getObject(1, UUID.class), rs.getString(2), rs.getBigDecimal(3), rs.getBigDecimal(4), null, rs.getBigDecimal(5).setScale(2, RoundingMode.HALF_UP), rs.getBigDecimal(6).setScale(2, RoundingMode.HALF_UP))).list();
        List<CompareRow> cmp = rows.stream().map(c -> new CompareRow(c.locationId(), c.code(), c.netSales(), c.previousNetSales(),
                c.previousNetSales().signum() == 0 ? null : c.netSales().subtract(c.previousNetSales()).multiply(BigDecimal.valueOf(100)).divide(c.previousNetSales(), 2, RoundingMode.HALF_UP), c.margin(), c.inventoryValue())).toList();
        var ageing = jdbc.sql("""
                SELECT bucket, coalesce(sum(qty_remaining * unit_cost),0), coalesce(sum(qty_remaining),0) FROM (
                  SELECT qty_remaining, unit_cost, CASE WHEN received_at >= now() - interval '30 days' THEN '0-30' WHEN received_at >= now() - interval '60 days' THEN '31-60'
                                                        WHEN received_at >= now() - interval '90 days' THEN '61-90' ELSE '90+' END AS bucket
                  FROM stock_layer WHERE qty_remaining > 0 AND location_id IN (SELECT id FROM location WHERE entity_id = :e)""" + locFilter(sc, null, "location_id") + ") t GROUP BY bucket ORDER BY bucket").params(p)
                .query((rs, n) -> new AgeBucket(rs.getString(1), rs.getBigDecimal(2).setScale(2, RoundingMode.HALF_UP), rs.getBigDecimal(3))).list();
        var dead = jdbc.sql("""
                SELECT b.variant_id, v.sku::text, p.name, b.location_id, l.code::text, sum(b.on_hand), sum(b.on_hand * b.avg_cost),
                       (SELECT max((s.sold_at AT TIME ZONE 'Asia/Kolkata')::date) FROM sale_line sl JOIN sale s ON s.id = sl.sale_id WHERE sl.variant_id = b.variant_id AND s.location_id = b.location_id)
                FROM stock_balance b JOIN product_variant v ON v.id = b.variant_id JOIN product p ON p.id = v.product_id JOIN location l ON l.id = b.location_id
                WHERE l.entity_id = :e""" + locFilter(sc, null, "b.location_id") + """
                 AND NOT EXISTS (SELECT 1 FROM sale_line sl JOIN sale s ON s.id = sl.sale_id WHERE sl.variant_id = b.variant_id AND s.location_id = b.location_id AND s.sold_at >= now() - interval '90 days')
                 AND EXISTS (SELECT 1 FROM stock_layer sk WHERE sk.variant_id = b.variant_id AND sk.location_id = b.location_id AND sk.qty_remaining > 0 AND sk.received_at < now() - interval '90 days')
                GROUP BY b.variant_id, v.sku, p.name, b.location_id, l.code HAVING sum(b.on_hand) > 0 ORDER BY 7 DESC LIMIT 20""").params(p)
                .query((rs, n) -> new DeadStock(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getObject(4, UUID.class), rs.getString(5), rs.getBigDecimal(6), rs.getBigDecimal(7).setScale(2, RoundingMode.HALF_UP), rs.getObject(8, LocalDate.class))).list();
        return new Executive(r[0], r[1], cmp, ageing, dead);
    }

    /** Days of cover = available stock / average daily units sold over the last 30 days. Items that did not sell show no cover figure rather than a made-up one. */
    public List<CoverRow> cover(UUID locationId) {
        var sc = scope("insights.buyer");
        if (locationId == null) throw new Errors.Invalid("Choose a location.");
        var p = params(sc, locationId, null, null);
        return jdbc.sql("""
                SELECT v.id, v.sku::text, pr.name,
                       coalesce((SELECT sum(b.on_hand - b.reserved) FROM stock_balance b WHERE b.variant_id = v.id AND b.location_id = :only), 0),
                       coalesce((SELECT sum(sl.quantity - sl.returned_qty) FROM sale_line sl JOIN sale s ON s.id = sl.sale_id WHERE sl.variant_id = v.id AND s.location_id = :only AND s.sold_at >= now() - interval '30 days'), 0)
                FROM product_variant v JOIN product pr ON pr.id = v.product_id WHERE v.entity_id = :e AND pr.item_type = 'STOCKED'
                  AND (EXISTS (SELECT 1 FROM sale_line sl JOIN sale s ON s.id = sl.sale_id WHERE sl.variant_id = v.id AND s.location_id = :only AND s.sold_at >= now() - interval '30 days')
                       OR EXISTS (SELECT 1 FROM stock_balance b WHERE b.variant_id = v.id AND b.location_id = :only AND b.on_hand > 0))""").params(p)
                .query((rs, n) -> {
                    BigDecimal avail = rs.getBigDecimal(4), sold = rs.getBigDecimal(5), daily = sold.divide(BigDecimal.valueOf(30), 3, RoundingMode.HALF_UP);
                    return new CoverRow(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), avail, sold, daily, daily.signum() == 0 ? null : avail.divide(daily, 1, RoundingMode.HALF_UP));
                }).list().stream().sorted(Comparator.comparing((CoverRow c) -> c.daysOfCover() == null ? BigDecimal.valueOf(1_000_000) : c.daysOfCover())).limit(200).toList();
    }

    public PreviousOrder previousOrder(UUID supplierId) {
        scope("insights.buyer");
        UUID e = entity.currentEntityId();
        var sup = jdbc.sql("SELECT name, min_order_value, lead_time_days FROM supplier WHERE id = :s AND entity_id = :e").param("s", supplierId).param("e", e)
                .query((rs, n) -> new Object[]{rs.getString(1), rs.getBigDecimal(2), (Integer) rs.getObject(3)}).optional().orElseThrow(() -> new Errors.NotFound("Supplier not found."));
        var po = jdbc.sql("SELECT id, po_number, order_date FROM purchase_order WHERE supplier_id = :s AND entity_id = :e AND status <> 'CANCELLED' AND status <> 'DRAFT' ORDER BY order_date DESC, created_at DESC LIMIT 1").param("s", supplierId).param("e", e)
                .query((rs, n) -> new Object[]{rs.getObject(1, UUID.class), rs.getString(2), rs.getObject(3, LocalDate.class)}).optional();
        if (po.isEmpty()) return new PreviousOrder(supplierId, (String) sup[0], null, null, (BigDecimal) sup[1], (Integer) sup[2], List.of());
        var lines = jdbc.sql("SELECT l.variant_id, v.sku::text, p.name, l.ordered_qty, l.unit_cost FROM purchase_order_line l JOIN product_variant v ON v.id = l.variant_id JOIN product p ON p.id = v.product_id WHERE l.po_id = :p ORDER BY l.line_no").param("p", po.get()[0])
                .query((rs, n) -> new PrevLine(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getBigDecimal(4), rs.getBigDecimal(5))).list();
        return new PreviousOrder(supplierId, (String) sup[0], (String) po.get()[1], (LocalDate) po.get()[2], (BigDecimal) sup[1], (Integer) sup[2], lines);
    }

    public BasketCheck basketCheck(UUID supplierId, BigDecimal value) {
        scope("insights.buyer");
        if (value == null || value.signum() < 0) throw new Errors.Invalid("Enter the basket value.");
        BigDecimal min = jdbc.sql("SELECT min_order_value FROM supplier WHERE id = :s AND entity_id = :e").param("s", supplierId).param("e", entity.currentEntityId()).query(BigDecimal.class).optional().orElseThrow(() -> new Errors.NotFound("Supplier not found."));
        return new BasketCheck(min, value, value.compareTo(min) >= 0, value.compareTo(min) >= 0 ? BigDecimal.ZERO : min.subtract(value));
    }

    @Transactional
    public void setTerms(UUID supplierId, TermsIn in) {
        access.requireGlobal("supplier.terms");
        if (in.minOrderValue() == null || in.minOrderValue().signum() < 0 || in.minOrderValue().stripTrailingZeros().scale() > 2) throw new Errors.Invalid("Minimum order value must be zero or more with at most 2 decimals.");
        if (in.leadTimeDays() != null && (in.leadTimeDays() < 0 || in.leadTimeDays() > 365)) throw new Errors.Invalid("Lead time must be between 0 and 365 days.");
        if (jdbc.sql("UPDATE supplier SET min_order_value = :m, lead_time_days = :l WHERE id = :s AND entity_id = :e").param("m", in.minOrderValue()).param("l", in.leadTimeDays()).param("s", supplierId).param("e", entity.currentEntityId()).update() == 0) throw new Errors.NotFound("Supplier not found.");
        audit.record("SUPPLIER_TERMS_SET", "supplier", supplierId.toString(), null, Map.of("minOrderValue", in.minOrderValue().toPlainString()));
    }
}
