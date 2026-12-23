package com.abhis.retail.stockops;

import com.abhis.retail.accounting.AccountingService;
import com.abhis.retail.accounting.AccountingService.Line;
import com.abhis.retail.audit.AuditService;
import com.abhis.retail.common.DocumentNumbers;
import com.abhis.retail.common.EntityContext;
import com.abhis.retail.common.Errors;
import com.abhis.retail.identity.AccessService;
import com.abhis.retail.inventory.InventoryEngine;
import com.abhis.retail.inventory.InventoryEngine.Posting;
import com.abhis.retail.inventory.InventoryEngine.Type;
import com.abhis.retail.stockops.StockOpsDtos.*;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.*;

/**
 * Stock counts. A count freezes nothing: sales may continue. At approval the adjustment is counted minus what the system expected NOW
 * (snapshot quantity plus ledger movement since the snapshot), so sales made while counting are not reversed by the count.
 * Counters do not see system quantities until approval (blind count). Serial-tracked items are excluded (their units are the count).
 */
@Service
public class CountService {
    private final JdbcClient jdbc; private final AccessService access; private final AuditService audit; private final EntityContext entity; private final DocumentNumbers numbers; private final InventoryEngine engine; private final AccountingService accounting;
    public CountService(JdbcClient jdbc, AccessService access, AuditService audit, EntityContext entity, DocumentNumbers numbers, InventoryEngine engine, AccountingService accounting) {
        this.jdbc = jdbc; this.access = access; this.audit = audit; this.entity = entity; this.numbers = numbers; this.engine = engine; this.accounting = accounting;
    }

    @Transactional
    public CountOut start(CountStartIn in) {
        access.requireAt("count.run", in.locationId());
        UUID e = entity.currentEntityId();
        long snap = jdbc.sql("SELECT coalesce(max(id),0) FROM stock_ledger").query(Long.class).single();
        UUID id = jdbc.sql("INSERT INTO stock_count(entity_id, location_id, number, snapshot_ledger_id, note, started_by) VALUES (:e,:l,:n,:s,:no,:u) RETURNING id")
                .param("e", e).param("l", in.locationId()).param("n", numbers.next(e, "CNT", LocalDate.now())).param("s", snap).param("no", in.note() == null ? "" : in.note()).param("u", access.currentUserId()).query(UUID.class).single();   // unique index: one open count per location
        jdbc.sql("""
                INSERT INTO stock_count_line(count_id, variant_id, batch_id, system_qty)
                SELECT :c, b.variant_id, b.batch_id, b.on_hand FROM stock_balance b JOIN product_variant v ON v.id = b.variant_id JOIN product p ON p.id = v.product_id
                WHERE b.location_id = :l AND p.tracking_mode <> 'SERIAL' AND (b.on_hand > 0 OR b.reserved > 0)""").param("c", id).param("l", in.locationId()).update();
        audit.record("COUNT_STARTED", "stock_count", id.toString(), in.locationId(), Map.of());
        return get(id);
    }

    @Transactional
    public CountOut enter(UUID id, CountEntriesIn in) {
        var c = lock(id);
        access.requireAt("count.run", c.location);
        if (!c.status.equals("COUNTING")) throw new Errors.Conflict("This count is no longer open for entries.");
        for (CountEntryIn en : in.entries()) {
            if (en.countedQty().signum() < 0 || en.countedQty().stripTrailingZeros().scale() > 3) throw new Errors.Invalid("Counted quantity must be zero or more with at most 3 decimals.");
            var kind = jdbc.sql("SELECT p.tracking_mode FROM product_variant v JOIN product p ON p.id = v.product_id WHERE v.id = :v AND v.entity_id = :e").param("v", en.variantId()).param("e", entity.currentEntityId()).query(String.class).optional().orElseThrow(() -> new Errors.NotFound("Item not found."));
            if (kind.equals("SERIAL")) throw new Errors.Invalid("Serial-tracked items are counted by their units, not here.");
            if (kind.equals("BATCH") && en.batchId() == null) throw new Errors.Invalid("Enter the batch for batch-tracked items.");
            int n = jdbc.sql("UPDATE stock_count_line SET counted_qty = :q WHERE count_id = :c AND variant_id = :v AND batch_id IS NOT DISTINCT FROM :b").param("q", en.countedQty()).param("c", id).param("v", en.variantId()).param("b", en.batchId()).update();
            if (n == 0) jdbc.sql("INSERT INTO stock_count_line(count_id, variant_id, batch_id, system_qty, counted_qty) VALUES (:c,:v,:b,0,:q)").param("c", id).param("v", en.variantId()).param("b", en.batchId()).param("q", en.countedQty()).update();
        }
        return get(id);
    }

    @Transactional
    public CountOut submit(UUID id, CountSubmitIn in) {
        var c = lock(id);
        access.requireAt("count.run", c.location);
        if (!c.status.equals("COUNTING")) throw new Errors.Conflict("This count was already submitted.");
        if (Boolean.TRUE.equals(in.zeroUncounted())) jdbc.sql("UPDATE stock_count_line SET counted_qty = 0 WHERE count_id = :c AND counted_qty IS NULL").param("c", id).update();
        jdbc.sql("UPDATE stock_count SET status='SUBMITTED', submitted_at=now() WHERE id=:c").param("c", id).update();
        audit.record("COUNT_SUBMITTED", "stock_count", id.toString(), c.location, Map.of());
        return get(id);
    }

    @Transactional
    public CountOut approve(UUID id) {
        var c = lock(id);
        access.requireAt("count.approve", c.location);
        if (!c.status.equals("SUBMITTED")) throw new Errors.Conflict("Only a submitted count can be approved.");
        var lines = jdbc.sql("SELECT id, variant_id, batch_id, system_qty, counted_qty FROM stock_count_line WHERE count_id = :c AND counted_qty IS NOT NULL ORDER BY id").param("c", id)
                .query((rs, n) -> new Object[]{rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getObject(3, UUID.class), rs.getBigDecimal(4), rs.getBigDecimal(5)}).list();
        BigDecimal gain = BigDecimal.ZERO, loss = BigDecimal.ZERO;
        for (Object[] l : lines) {
            BigDecimal since = jdbc.sql("SELECT coalesce(sum(quantity_delta),0) FROM stock_ledger WHERE id > :s AND location_id = :loc AND variant_id = :v AND batch_id IS NOT DISTINCT FROM :b")
                    .param("s", c.snapshot).param("loc", c.location).param("v", l[1]).param("b", l[2]).query(BigDecimal.class).single();
            BigDecimal expected = ((BigDecimal) l[3]).add(since), adj = ((BigDecimal) l[4]).subtract(expected);
            jdbc.sql("UPDATE stock_count_line SET adjustment = :a WHERE id = :i").param("a", adj).param("i", l[0]).update();
            if (adj.signum() == 0) continue;
            var posted = engine.post(new Posting(c.location, (UUID) l[1], (UUID) l[2], Type.COUNT_ADJUST, adj, null, "Stock count " + c.number, "COUNT", c.number, null, null, access.currentUserId(), null));
            jdbc.sql("UPDATE stock_count_line SET ledger_id = :g WHERE id = :i").param("g", posted.ledgerId()).param("i", l[0]).update();
            BigDecimal cost = jdbc.sql("SELECT unit_cost FROM stock_ledger WHERE id = :i").param("i", posted.ledgerId()).query(BigDecimal.class).single();
            BigDecimal v = adj.abs().multiply(cost == null ? BigDecimal.ZERO : cost);
            if (adj.signum() > 0) gain = gain.add(v); else loss = loss.add(v);
        }
        BigDecimal g = gain.setScale(2, RoundingMode.HALF_UP), l2 = loss.setScale(2, RoundingMode.HALF_UP);
        accounting.post(new AccountingService.Entry(LocalDate.now(), c.location, "COUNT", id.toString(), "Stock count " + c.number, List.of(
                Line.dr(AccountingService.INVENTORY, g), Line.cr(AccountingService.STOCK_LOSS, g), Line.dr(AccountingService.STOCK_LOSS, l2), Line.cr(AccountingService.INVENTORY, l2))));
        jdbc.sql("UPDATE stock_count SET status='APPROVED', approved_by=:u, approved_at=now() WHERE id=:c").param("u", access.currentUserId()).param("c", id).update();
        audit.record("COUNT_APPROVED", "stock_count", id.toString(), c.location, Map.of("gain", g.toPlainString(), "loss", l2.toPlainString()));
        return get(id);
    }

    @Transactional
    public CountOut cancel(UUID id) {
        var c = lock(id);
        access.requireAt("count.approve", c.location);
        if (!(c.status.equals("COUNTING") || c.status.equals("SUBMITTED"))) throw new Errors.Conflict("That count is finished.");
        jdbc.sql("UPDATE stock_count SET status='CANCELLED' WHERE id=:c").param("c", id).update();
        audit.record("COUNT_CANCELLED", "stock_count", id.toString(), c.location, Map.of());
        return get(id);
    }

    public CountOut get(UUID id) {
        var h = jdbc.sql("SELECT number, status, location_id, note, started_at FROM stock_count WHERE id = :i AND entity_id = :e").param("i", id).param("e", entity.currentEntityId())
                .query((rs, n) -> new Object[]{rs.getString(1), rs.getString(2), rs.getObject(3, UUID.class), rs.getString(4), rs.getTimestamp(5).toInstant()}).optional().orElseThrow(() -> new Errors.NotFound("Count not found."));
        UUID loc = (UUID) h[2];
        access.requireAt("count.run", loc);
        boolean blind = h[1].equals("COUNTING") && !access.policy().can("count.approve", loc);
        var lines = jdbc.sql("SELECT l.id, l.variant_id, v.sku::text, p.name, l.batch_id, b.batch_no, l.system_qty, l.counted_qty, l.adjustment FROM stock_count_line l JOIN product_variant v ON v.id = l.variant_id JOIN product p ON p.id = v.product_id LEFT JOIN batch b ON b.id = l.batch_id WHERE l.count_id = :c ORDER BY p.name, v.sku, b.batch_no")
                .param("c", id).query((rs, n) -> new CountLineOut(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getString(3), rs.getString(4), rs.getObject(5, UUID.class), rs.getString(6), blind ? null : rs.getBigDecimal(7), rs.getBigDecimal(8), rs.getBigDecimal(9))).list();
        return new CountOut(id, (String) h[0], (String) h[1], loc, (String) h[3], (java.time.Instant) h[4], lines);
    }

    private record Locked(String number, String status, UUID location, long snapshot) {}
    private Locked lock(UUID id) {
        return jdbc.sql("SELECT number, status, location_id, snapshot_ledger_id FROM stock_count WHERE id = :i AND entity_id = :e FOR UPDATE").param("i", id).param("e", entity.currentEntityId())
                .query((rs, n) -> new Locked(rs.getString(1), rs.getString(2), rs.getObject(3, UUID.class), rs.getLong(4))).optional().orElseThrow(() -> new Errors.NotFound("Count not found."));
    }
}
