package com.abhis.retail.inventory;

import com.abhis.retail.audit.AuditService;
import com.abhis.retail.common.EntityContext;
import com.abhis.retail.common.Errors;
import com.abhis.retail.core.security.AccessPolicy;
import com.abhis.retail.identity.AccessService;
import com.abhis.retail.inventory.InventoryDtos.*;
import com.abhis.retail.inventory.InventoryEngine.Type;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.*;

@Service
public class InventoryService {
    private final JdbcClient jdbc; private final InventoryEngine engine; private final AccessService access; private final AuditService audit; private final EntityContext entity;
    private final com.abhis.retail.accounting.AccountingService accounting;
    public InventoryService(JdbcClient jdbc, InventoryEngine engine, AccessService access, AuditService audit, EntityContext entity, com.abhis.retail.accounting.AccountingService accounting) {
        this.jdbc = jdbc; this.engine = engine; this.access = access; this.audit = audit; this.entity = entity; this.accounting = accounting;
    }

    @Transactional
    public PostResult manual(ManualMovementIn in) {
        Type type; BigDecimal delta;
        BigDecimal q = in.quantity();
        switch (in.type()) {
            case "OPENING" -> { access.requireAt("inventory.opening", in.locationId()); type = Type.OPENING; delta = positive(q); }
            case "WRITE_OFF" -> { access.requireAt("inventory.adjust", in.locationId()); type = Type.WRITE_OFF; delta = positive(q).negate(); }
            case "ADJUSTMENT" -> { access.requireAt("inventory.adjust", in.locationId()); type = Type.ADJUSTMENT; delta = q; }
            default -> throw new Errors.Invalid("Choose opening stock, adjustment or write-off.");
        }
        if ((type == Type.ADJUSTMENT || type == Type.WRITE_OFF) && (in.reason() == null || in.reason().trim().length() < 3))
            throw new Errors.Invalid("Give a reason (at least 3 characters) so the change can be explained later.");
        if (in.unitCost() != null && (in.unitCost().signum() < 0 || in.unitCost().stripTrailingZeros().scale() > 4)) throw new Errors.Invalid("Cost must be positive with at most 4 decimals.");
        UUID batchId = in.batchId();
        if (in.newBatch() != null) {
            if (batchId != null) throw new Errors.Invalid("Choose an existing batch or enter a new one, not both.");
            batchId = findOrCreateBatch(in.variantId(), in.newBatch());
        }
        var posted = engine.post(new InventoryEngine.Posting(in.locationId(), in.variantId(), batchId, type, delta, in.unitCost(),
                in.reason() == null ? null : in.reason().trim(), "MANUAL", null, null, in.idempotencyKey(), access.currentUserId(), null));
        if (!posted.duplicate()) postStockJournal(posted.ledgerId(), type, in.locationId(), delta);
        if (!posted.duplicate()) audit.record("STOCK_" + type.name(), "stock_ledger", Long.toString(posted.ledgerId()), in.locationId(),
                Map.of("variantId", in.variantId().toString(), "delta", delta.toPlainString(), "reason", in.reason() == null ? "" : in.reason()));
        return new PostResult(posted.ledgerId(), posted.onHand(), posted.avgCost(), posted.duplicate());
    }

    /** Books the value of a manual stock movement: opening stock against equity, adjustments and write-offs against stock losses. */
    private void postStockJournal(long ledgerId, Type type, UUID loc, BigDecimal delta) {
        BigDecimal cost = jdbc.sql("SELECT unit_cost FROM stock_ledger WHERE id = :i").param("i", ledgerId).query(BigDecimal.class).single();
        BigDecimal value = delta.abs().multiply(cost == null ? BigDecimal.ZERO : cost).setScale(2, java.math.RoundingMode.HALF_UP);
        String other = type == Type.OPENING ? com.abhis.retail.accounting.AccountingService.EQUITY : com.abhis.retail.accounting.AccountingService.STOCK_LOSS;
        var inv = com.abhis.retail.accounting.AccountingService.INVENTORY;
        var lines = delta.signum() > 0 ? List.of(com.abhis.retail.accounting.AccountingService.Line.dr(inv, value), com.abhis.retail.accounting.AccountingService.Line.cr(other, value))
                : List.of(com.abhis.retail.accounting.AccountingService.Line.dr(other, value), com.abhis.retail.accounting.AccountingService.Line.cr(inv, value));
        accounting.post(new com.abhis.retail.accounting.AccountingService.Entry(java.time.LocalDate.now(), loc, "STOCK", Long.toString(ledgerId), type.name().toLowerCase() + " stock", lines));
    }

    private static final Set<String> MANUAL_REVERSIBLE = Set.of("OPENING", "ADJUSTMENT", "WRITE_OFF", "COUNT_ADJUST");

    @Transactional
    public PostResult reverse(long ledgerId, ReverseIn in) {
        UUID loc = jdbc.sql("SELECT location_id FROM stock_ledger WHERE id = :id AND entity_id = :e").param("id", ledgerId).param("e", entity.currentEntityId())
                .query(UUID.class).optional().orElseThrow(() -> new Errors.NotFound("Movement not found."));
        access.requireAt("inventory.reverse", loc);
        String t = jdbc.sql("SELECT movement_type FROM stock_ledger WHERE id = :id").param("id", ledgerId).query(String.class).single();
        if (!MANUAL_REVERSIBLE.contains(t)) throw new Errors.Conflict("Stock moved by a sale, receipt, transfer or return is corrected from that document, not here.");
        return reverseInternal(ledgerId, in.reason(), in.idempotencyKey());
    }

    /** Reversal without a permission check: callers (e.g. receipt reversal) must have authorised the business action themselves. */
    public PostResult reverseInternal(long ledgerId, String reason, String idempotencyKey) { return reverseInternal(ledgerId, reason, idempotencyKey, false); }

    /** serialAllowed is true only for a receipt reversal that has already dealt with the serial units it created. */
    @Transactional
    public PostResult reverseInternal(long ledgerId, String reason, String idempotencyKey, boolean serialAllowed) {
        var o = jdbc.sql("""
                SELECT location_id, variant_id, batch_id, movement_type, quantity_delta, unit_cost, reverses_id FROM stock_ledger WHERE id = :id AND entity_id = :e""")
                .param("id", ledgerId).param("e", entity.currentEntityId())
                .query((rs, n) -> new Object[]{rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getObject(3, UUID.class), rs.getString(4),
                        rs.getBigDecimal(5), rs.getBigDecimal(6), rs.getObject(7)}).optional().orElseThrow(() -> new Errors.NotFound("Movement not found."));
        UUID loc = (UUID) o[0], variant = (UUID) o[1], batch = (UUID) o[2]; BigDecimal delta = (BigDecimal) o[4], cost = (BigDecimal) o[5];
        if (o[6] != null) throw new Errors.Conflict("A reversal can't itself be reversed. Post a new movement instead.");
        if (jdbc.sql("SELECT EXISTS (SELECT 1 FROM stock_ledger WHERE reverses_id = :id)").param("id", ledgerId).query(Boolean.class).single())
            throw new Errors.Conflict("That movement was already reversed.");
        if (delta.signum() > 0) engine.withdrawLayerOf(ledgerId, delta);
        var posted = engine.post(new InventoryEngine.Posting(loc, variant, batch, Type.REVERSAL, delta.negate(), delta.signum() < 0 ? cost : null,
                reason.trim(), "REVERSAL_OF", Long.toString(ledgerId), ledgerId, idempotencyKey, access.currentUserId(), null), serialAllowed);
        if (!posted.duplicate() && MANUAL_REVERSIBLE.contains((String) o[3])) accounting.reverseSource("STOCK", Long.toString(ledgerId), "reversal of stock movement " + ledgerId);
        if (!posted.duplicate()) audit.record("STOCK_REVERSAL", "stock_ledger", Long.toString(posted.ledgerId()), loc, Map.of("reverses", ledgerId, "reason", reason.trim()));
        return new PostResult(posted.ledgerId(), posted.onHand(), posted.avgCost(), posted.duplicate());
    }

    public UUID findOrCreateBatch(UUID variantId, BatchIn b) {
        if (b.mrp() != null && (b.mrp().signum() < 0 || b.mrp().stripTrailingZeros().scale() > 2)) throw new Errors.Invalid("Batch MRP must have at most 2 decimals.");
        if (b.mfgDate() != null && b.expiryDate() != null && b.expiryDate().isBefore(b.mfgDate())) throw new Errors.Invalid("Expiry date is before the manufacturing date.");
        UUID e = entity.currentEntityId();
        jdbc.sql("SELECT 1 FROM product_variant WHERE id = :v AND entity_id = :e").param("v", variantId).param("e", e).query(Integer.class).optional().orElseThrow(() -> new Errors.NotFound("Item not found."));
        var existing = jdbc.sql("SELECT id, expiry_date FROM batch WHERE variant_id = :v AND batch_no = :n AND mrp IS NOT DISTINCT FROM :m")
                .param("v", variantId).param("n", b.batchNo().trim()).param("m", b.mrp())
                .query((rs, n) -> new Object[]{rs.getObject(1, UUID.class), rs.getObject(2, java.time.LocalDate.class)}).optional();
        if (existing.isPresent()) {
            if (b.expiryDate() != null && existing.get()[1] != null && !b.expiryDate().equals(existing.get()[1]))
                throw new Errors.Conflict("Batch " + b.batchNo().trim() + " already exists with a different expiry date.");
            return (UUID) existing.get()[0];
        }
        return jdbc.sql("INSERT INTO batch(entity_id, variant_id, batch_no, mfg_date, expiry_date, mrp) VALUES (:e,:v,:n,:mf,:ex,:m) RETURNING id")
                .param("e", e).param("v", variantId).param("n", b.batchNo().trim()).param("mf", b.mfgDate()).param("ex", b.expiryDate()).param("m", b.mrp()).query(UUID.class).single();
    }

    // ---- reads: restricted to locations where the user holds inventory.read ----
    public Page<StockRow> stock(UUID locationId, String q, boolean includeZero, int limit, int offset) {
        AccessPolicy.Scope scope = access.policy().scopeFor("inventory.read");
        if (scope.isEmpty()) throw new org.springframework.security.access.AccessDeniedException("missing inventory.read");
        if (locationId != null && !scope.includes(locationId)) throw new org.springframework.security.access.AccessDeniedException("missing inventory.read at location");
        int lim = Math.max(1, Math.min(limit, 200)), off = Math.max(0, offset);
        StringBuilder w = new StringBuilder(" WHERE b.entity_id = :e");
        Map<String, Object> m = new HashMap<>(); m.put("e", entity.currentEntityId());
        if (locationId != null) { w.append(" AND b.location_id = :loc"); m.put("loc", locationId); }
        else if (!scope.allLocations()) { w.append(" AND b.location_id IN (:locs)"); m.put("locs", scope.locations()); }
        if (!includeZero) w.append(" AND (b.on_hand > 0 OR b.reserved > 0)");
        if (q != null && !q.isBlank()) {
            w.append(" AND (p.name ILIKE :like ESCAPE '\\' OR v.sku::text ILIKE :like ESCAPE '\\' OR EXISTS (SELECT 1 FROM barcode bc WHERE bc.variant_id = v.id AND bc.code = :exact))");
            m.put("like", "%" + q.trim().replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%"); m.put("exact", q.trim());
        }
        String from = " " + """
                 FROM stock_balance b JOIN location l ON l.id = b.location_id JOIN product_variant v ON v.id = b.variant_id
                 JOIN product p ON p.id = v.product_id LEFT JOIN batch bt ON bt.id = b.batch_id""";
        long total = jdbc.sql("SELECT count(*)" + from + w).params(m).query(Long.class).single();
        m.put("lim", lim); m.put("off", off);
        List<StockRow> rows = jdbc.sql("""
                SELECT b.location_id, l.code::text AS loc_code, b.variant_id, v.sku::text AS sku, p.name, b.batch_id, bt.batch_no, bt.expiry_date,
                       b.on_hand, b.reserved, b.avg_cost,
                       COALESCE((SELECT sum(s.qty_remaining * s.unit_cost) FROM stock_layer s WHERE s.location_id = b.location_id AND s.variant_id = b.variant_id
                                 AND s.batch_id IS NOT DISTINCT FROM b.batch_id AND s.qty_remaining > 0), 0) AS value_fifo""" + " " + from + w +
                " ORDER BY lower(p.name), v.sku, l.code, bt.expiry_date NULLS LAST, b.id LIMIT :lim OFFSET :off")
                .params(m).query((rs, n) -> {
                    BigDecimal oh = rs.getBigDecimal("on_hand"), rsv = rs.getBigDecimal("reserved"), avg = rs.getBigDecimal("avg_cost");
                    return new StockRow(rs.getObject("location_id", UUID.class), rs.getString("loc_code"), rs.getObject("variant_id", UUID.class), rs.getString("sku"),
                            rs.getString("name"), rs.getObject("batch_id", UUID.class), rs.getString("batch_no"), rs.getObject("expiry_date", java.time.LocalDate.class),
                            oh, rsv, oh.subtract(rsv), avg, oh.multiply(avg).setScale(2, java.math.RoundingMode.HALF_UP),
                            rs.getBigDecimal("value_fifo").setScale(2, java.math.RoundingMode.HALF_UP));
                }).list();
        return new Page<>(rows, total, lim, off);
    }

    public Page<MovementOut> ledger(UUID locationId, UUID variantId, int limit, int offset) {
        AccessPolicy.Scope scope = access.policy().scopeFor("inventory.read");
        if (scope.isEmpty()) throw new org.springframework.security.access.AccessDeniedException("missing inventory.read");
        if (locationId != null && !scope.includes(locationId)) throw new org.springframework.security.access.AccessDeniedException("missing inventory.read at location");
        int lim = Math.max(1, Math.min(limit, 200)), off = Math.max(0, offset);
        StringBuilder w = new StringBuilder(" WHERE g.entity_id = :e"); Map<String, Object> m = new HashMap<>(); m.put("e", entity.currentEntityId());
        if (locationId != null) { w.append(" AND g.location_id = :loc"); m.put("loc", locationId); }
        else if (!scope.allLocations()) { w.append(" AND g.location_id IN (:locs)"); m.put("locs", scope.locations()); }
        if (variantId != null) { w.append(" AND g.variant_id = :var"); m.put("var", variantId); }
        String from = " FROM stock_ledger g JOIN product_variant v ON v.id = g.variant_id JOIN product p ON p.id = v.product_id LEFT JOIN batch bt ON bt.id = g.batch_id LEFT JOIN app_user u ON u.id = g.posted_by";
        long total = jdbc.sql("SELECT count(*)" + from + w).params(m).query(Long.class).single();
        m.put("lim", lim); m.put("off", off);
        List<MovementOut> rows = jdbc.sql("SELECT g.*, v.sku::text AS sku, p.name AS pname, bt.batch_no, u.username::text AS uname, EXISTS (SELECT 1 FROM stock_ledger r WHERE r.reverses_id = g.id) AS reversed"
                + from + w + " ORDER BY g.id DESC LIMIT :lim OFFSET :off").params(m)
                .query((rs, n) -> new MovementOut(rs.getLong("id"), rs.getObject("location_id", UUID.class), rs.getObject("variant_id", UUID.class), rs.getString("sku"), rs.getString("pname"),
                        rs.getObject("batch_id", UUID.class), rs.getString("batch_no"), rs.getString("movement_type"), rs.getBigDecimal("quantity_delta"), rs.getBigDecimal("unit_cost"),
                        rs.getString("reason"), rs.getString("reference_type"), rs.getString("reference_id"), (Long) rs.getObject("reverses_id"), rs.getBoolean("reversed"),
                        rs.getString("uname"), rs.getTimestamp("posted_at").toInstant())).list();
        return new Page<>(rows, total, lim, off);
    }

    // ---- reservations ----
    @Transactional
    public ReservationOut reserve(ReserveIn in) {
        access.requireAt("inventory.reserve", in.locationId());
        BigDecimal q = positive(in.quantity());
        UUID e = entity.currentEntityId();
        jdbc.sql("INSERT INTO stock_balance(entity_id, location_id, variant_id, batch_id) VALUES (:e,:l,:v,:b) ON CONFLICT (location_id, variant_id, batch_id) DO NOTHING")
                .param("e", e).param("l", in.locationId()).param("v", in.variantId()).param("b", in.batchId()).update();
        var row = jdbc.sql("SELECT on_hand, reserved FROM stock_balance WHERE location_id = :l AND variant_id = :v AND batch_id IS NOT DISTINCT FROM :b FOR UPDATE")
                .param("l", in.locationId()).param("v", in.variantId()).param("b", in.batchId()).query((rs, n) -> new BigDecimal[]{rs.getBigDecimal(1), rs.getBigDecimal(2)}).single();
        if (row[0].subtract(row[1]).compareTo(q) < 0) throw new Errors.Conflict("Only " + row[0].subtract(row[1]).stripTrailingZeros().toPlainString() + " available to reserve.");
        try {
            jdbc.sql("UPDATE stock_balance SET reserved = reserved + :q WHERE location_id = :l AND variant_id = :v AND batch_id IS NOT DISTINCT FROM :b")
                    .param("q", q).param("l", in.locationId()).param("v", in.variantId()).param("b", in.batchId()).update();
        } catch (DataIntegrityViolationException ex) { throw new Errors.Conflict("Not enough available stock to reserve."); }
        Integer ttl = in.ttlMinutes();
        UUID id = jdbc.sql("""
                INSERT INTO stock_reservation(entity_id, location_id, variant_id, batch_id, quantity, reference_type, reference_id, expires_at, created_by)
                VALUES (:e,:l,:v,:b,:q,:rt,:ri, CASE WHEN CAST(:ttl AS int) IS NULL THEN NULL ELSE now() + make_interval(mins => CAST(:ttl AS int)) END, :u) RETURNING id""")
                .param("e", e).param("l", in.locationId()).param("v", in.variantId()).param("b", in.batchId()).param("q", q).param("rt", in.referenceType())
                .param("ri", in.referenceId()).param("ttl", ttl).param("u", access.currentUserId()).query(UUID.class).single();
        audit.record("STOCK_RESERVED", "stock_reservation", id.toString(), in.locationId(), Map.of("variantId", in.variantId().toString(), "qty", q.toPlainString()));
        return reservation(id);
    }

    @Transactional
    public ReservationOut release(UUID id) {
        var r = jdbc.sql("SELECT location_id, variant_id, batch_id, quantity FROM stock_reservation WHERE id = :id AND entity_id = :e AND status = 'ACTIVE' FOR UPDATE")
                .param("id", id).param("e", entity.currentEntityId())
                .query((rs, n) -> new Object[]{rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getObject(3, UUID.class), rs.getBigDecimal(4)}).optional()
                .orElseThrow(() -> new Errors.NotFound("No active reservation with that id."));
        access.requireAt("inventory.reserve", (UUID) r[0]);
        releaseInternal(id, (UUID) r[0], (UUID) r[1], (UUID) r[2], (BigDecimal) r[3], "RELEASED");
        audit.record("STOCK_RESERVATION_RELEASED", "stock_reservation", id.toString(), (UUID) r[0], Map.of());
        return reservation(id);
    }

    /** Releases reservations whose time has passed. Safe to run repeatedly; called by the scheduled job runner. */
    @Transactional
    public int expireReservations() {
        var due = jdbc.sql("SELECT id, location_id, variant_id, batch_id, quantity FROM stock_reservation WHERE status = 'ACTIVE' AND expires_at IS NOT NULL AND expires_at <= now() ORDER BY id FOR UPDATE SKIP LOCKED")
                .query((rs, n) -> new Object[]{rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getObject(3, UUID.class), rs.getObject(4, UUID.class), rs.getBigDecimal(5)}).list();
        for (Object[] d : due) releaseInternal((UUID) d[0], (UUID) d[1], (UUID) d[2], (UUID) d[3], (BigDecimal) d[4], "EXPIRED");
        return due.size();
    }

    private void releaseInternal(UUID id, UUID loc, UUID variant, UUID batch, BigDecimal qty, String status) {
        jdbc.sql("SELECT 1 FROM stock_balance WHERE location_id = :l AND variant_id = :v AND batch_id IS NOT DISTINCT FROM :b FOR UPDATE").param("l", loc).param("v", variant).param("b", batch).query(Integer.class).optional();
        jdbc.sql("UPDATE stock_balance SET reserved = reserved - :q WHERE location_id = :l AND variant_id = :v AND batch_id IS NOT DISTINCT FROM :b").param("q", qty).param("l", loc).param("v", variant).param("b", batch).update();
        jdbc.sql("UPDATE stock_reservation SET status = :s, closed_at = now() WHERE id = :id").param("s", status).param("id", id).update();
    }

    private ReservationOut reservation(UUID id) {
        return jdbc.sql("SELECT id, location_id, variant_id, batch_id, quantity, status, expires_at FROM stock_reservation WHERE id = :id").param("id", id)
                .query((rs, n) -> new ReservationOut(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getObject(3, UUID.class), rs.getObject(4, UUID.class),
                        rs.getBigDecimal(5), rs.getString(6), rs.getTimestamp(7) == null ? null : rs.getTimestamp(7).toInstant())).single();
    }

    private static BigDecimal positive(BigDecimal q) { if (q == null || q.signum() <= 0) throw new Errors.Invalid("Quantity must be greater than zero."); return q; }
}
