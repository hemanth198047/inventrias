package com.abhis.retail.inventory;

import com.abhis.retail.common.EntityContext;
import com.abhis.retail.common.Errors;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * The only code that writes stock_ledger / stock_balance / stock_layer. Callers (manual adjustments, receiving, POS,
 * transfers, counts) must already have checked authorisation. Every call joins the caller's transaction (MANDATORY) so
 * a document and its stock effect commit or fail together.
 *
 * Concurrency: the balance row is locked with SELECT ... FOR UPDATE before it is read, so two sales of the last unit
 * serialise and the second sees zero. The CHECK constraints on stock_balance are an independent backstop.
 */
@Component
public class InventoryEngine {
    public enum Type { OPENING, PURCHASE_RECEIPT, PURCHASE_RETURN, SALE, SALE_RETURN, ADJUSTMENT, WRITE_OFF, TRANSFER_OUT, TRANSFER_IN,
        COUNT_ADJUST, REPACK_OUT, REPACK_IN, REVERSAL }

    public record Posting(UUID locationId, UUID variantId, UUID batchId, Type type, BigDecimal delta, BigDecimal unitCost, String reason,
                          String referenceType, String referenceId, Long reversesId, String idempotencyKey, UUID postedBy, UUID reservationId) {}
    public record Posted(long ledgerId, BigDecimal onHand, BigDecimal avgCost, boolean duplicate) {}

    private final JdbcClient jdbc; private final EntityContext entity;
    public InventoryEngine(JdbcClient jdbc, EntityContext entity) { this.jdbc = jdbc; this.entity = entity; }

    private record Item(String itemType, String trackingMode, boolean expiryTracked, String lifecycle, int scale) {}

    @Transactional(propagation = Propagation.MANDATORY)
    public Posted post(Posting p) { return post(p, false); }

    /** Serial-tracked items move only through the serial service, which passes serialAllowed = true after registering the units. */
    @Transactional(propagation = Propagation.MANDATORY)
    public Posted post(Posting p, boolean serialAllowed) {
        UUID e = entity.currentEntityId();
        if (p.idempotencyKey() != null) {
            var existing = jdbc.sql("SELECT id, location_id, variant_id, quantity_delta FROM stock_ledger WHERE idempotency_key = :k").param("k", p.idempotencyKey())
                    .query((rs, n) -> new Object[]{rs.getLong("id"), rs.getObject("location_id", UUID.class), rs.getObject("variant_id", UUID.class), rs.getBigDecimal("quantity_delta")}).optional();
            if (existing.isPresent()) {
                Object[] x = existing.get();
                if (!x[1].equals(p.locationId()) || !x[2].equals(p.variantId()) || ((BigDecimal) x[3]).compareTo(p.delta()) != 0)
                    throw new Errors.Conflict("That request key was already used for a different movement.");
                var bal = balance(p.locationId(), p.variantId(), p.batchId());
                return new Posted((Long) x[0], bal[0], bal[1], true);
            }
        }
        if (p.delta() == null || p.delta().signum() == 0) throw new Errors.Invalid("Quantity cannot be zero.");
        Item item = jdbc.sql("""
                SELECT p.item_type, p.tracking_mode, p.expiry_tracked, p.lifecycle_state, u.quantity_scale
                FROM product_variant v JOIN product p ON p.id = v.product_id JOIN unit_of_measure u ON u.code = p.base_uom
                WHERE v.id = :v AND v.entity_id = :e""").param("v", p.variantId()).param("e", e)
                .query((rs, n) -> new Item(rs.getString(1), rs.getString(2), rs.getBoolean(3), rs.getString(4), rs.getInt(5)))
                .optional().orElseThrow(() -> new Errors.NotFound("Item not found."));
        if (!(item.itemType().equals("STOCKED") || item.itemType().equals("CONSUMABLE"))) throw new Errors.Invalid("This item does not hold stock.");
        if ("ARCHIVED".equals(item.lifecycle())) throw new Errors.Conflict("Archived items cannot move stock.");
        if (item.trackingMode().equals("SERIAL") && !serialAllowed) throw new Errors.Invalid("Serial-tracked items move through serial registration, not by quantity.");
        if (p.delta().stripTrailingZeros().scale() > item.scale()) throw new Errors.Invalid("This item is counted in whole units of its base unit; fractions are not allowed (max " + item.scale() + " decimals).");
        if (item.trackingMode().equals("BATCH") && p.batchId() == null) throw new Errors.Invalid("Choose the batch for this batch-tracked item.");
        if (!item.trackingMode().equals("BATCH") && p.batchId() != null) throw new Errors.Invalid("This item is not batch-tracked.");
        boolean inflow = p.delta().signum() > 0;
        if (p.batchId() != null) {
            // Wrapped in an array: a NULL expiry would otherwise make optional() look like "no such batch".
            LocalDate expiry = jdbc.sql("SELECT expiry_date FROM batch WHERE id = :b AND variant_id = :v AND entity_id = :e").param("b", p.batchId()).param("v", p.variantId()).param("e", e)
                    .query((rs, n) -> new LocalDate[]{rs.getObject(1, LocalDate.class)}).optional().orElseThrow(() -> new Errors.Invalid("That batch does not belong to this item."))[0];
            if (item.expiryTracked() && expiry == null) throw new Errors.Invalid("This item expires, so its batch needs an expiry date.");
            if (inflow && (p.type() == Type.PURCHASE_RECEIPT || p.type() == Type.OPENING) && expiry != null && expiry.isBefore(LocalDate.now())) throw new Errors.Invalid("That batch has already expired and cannot be received into stock.");
        }

        // Lock (creating if needed) the balance row.
        jdbc.sql("INSERT INTO stock_balance(entity_id, location_id, variant_id, batch_id) VALUES (:e,:l,:v,:b) ON CONFLICT (location_id, variant_id, batch_id) DO NOTHING")
                .param("e", e).param("l", p.locationId()).param("v", p.variantId()).param("b", p.batchId()).update();
        var row = jdbc.sql("SELECT on_hand, reserved, avg_cost FROM stock_balance WHERE location_id = :l AND variant_id = :v AND batch_id IS NOT DISTINCT FROM :b FOR UPDATE")
                .param("l", p.locationId()).param("v", p.variantId()).param("b", p.batchId())
                .query((rs, n) -> new BigDecimal[]{rs.getBigDecimal(1), rs.getBigDecimal(2), rs.getBigDecimal(3)}).single();
        BigDecimal onHand = row[0], reserved = row[1], avg = row[2];

        if (p.reservationId() != null) {
            BigDecimal q = jdbc.sql("""
                    UPDATE stock_reservation SET status = 'CONSUMED', closed_at = now()
                    WHERE id = :r AND status = 'ACTIVE' AND location_id = :l AND variant_id = :v AND batch_id IS NOT DISTINCT FROM :b RETURNING quantity""")
                    .param("r", p.reservationId()).param("l", p.locationId()).param("v", p.variantId()).param("b", p.batchId()).query(BigDecimal.class).optional()
                    .orElseThrow(() -> new Errors.Conflict("That reservation is no longer active."));
            reserved = reserved.subtract(q);
            if (reserved.signum() < 0) throw new IllegalStateException("reservation accounting drift");
        }
        BigDecimal newOnHand = onHand.add(p.delta());
        if (newOnHand.signum() < 0) throw new Errors.Conflict("Not enough stock: " + onHand.stripTrailingZeros().toPlainString() + " on hand, " + p.delta().negate().stripTrailingZeros().toPlainString() + " needed.");
        if (newOnHand.compareTo(reserved) < 0) throw new Errors.Conflict("That would use stock that is reserved for open orders (" + reserved.stripTrailingZeros().toPlainString() + " reserved).");

        BigDecimal recordedCost; BigDecimal newAvg = avg;
        if (inflow) {
            BigDecimal c = p.unitCost() != null ? p.unitCost() : avg;
            recordedCost = c.setScale(4, RoundingMode.HALF_UP);
            BigDecimal totalQty = onHand.add(p.delta());
            newAvg = onHand.multiply(avg).add(p.delta().multiply(recordedCost)).divide(totalQty, 4, RoundingMode.HALF_UP);
        } else {
            recordedCost = avg; // outflows leave at the current weighted average
        }
        if (p.type() == Type.OPENING && p.unitCost() == null) throw new Errors.Invalid("Opening stock needs a unit cost so valuation starts correctly.");

        long ledgerId = jdbc.sql("""
                INSERT INTO stock_ledger(entity_id, location_id, variant_id, batch_id, movement_type, quantity_delta, unit_cost, reason,
                                         reference_type, reference_id, reverses_id, idempotency_key, posted_by)
                VALUES (:e,:l,:v,:b,:t,:d,:c,:r,:rt,:ri,:rev,:k,:u) RETURNING id""")
                .param("e", e).param("l", p.locationId()).param("v", p.variantId()).param("b", p.batchId()).param("t", p.type().name())
                .param("d", p.delta()).param("c", recordedCost).param("r", p.reason()).param("rt", p.referenceType()).param("ri", p.referenceId())
                .param("rev", p.reversesId()).param("k", p.idempotencyKey()).param("u", p.postedBy()).query(Long.class).single();

        if (inflow) {
            jdbc.sql("INSERT INTO stock_layer(ledger_id, location_id, variant_id, batch_id, received_at, qty_original, qty_remaining, unit_cost) VALUES (:g,:l,:v,:b,now(),:q,:q,:c)")
                    .param("g", ledgerId).param("l", p.locationId()).param("v", p.variantId()).param("b", p.batchId()).param("q", p.delta()).param("c", recordedCost).update();
        } else if (p.type() != Type.REVERSAL) {   // a reversal withdraws the exact receipt layer first (see withdrawLayerOf)
            consumeLayers(p.locationId(), p.variantId(), p.batchId(), p.delta().negate());
        }
        jdbc.sql("UPDATE stock_balance SET on_hand = :oh, reserved = :rs, avg_cost = :ac, updated_at = now() WHERE location_id = :l AND variant_id = :v AND batch_id IS NOT DISTINCT FROM :b")
                .param("oh", newOnHand).param("rs", reserved).param("ac", newAvg).param("l", p.locationId()).param("v", p.variantId()).param("b", p.batchId()).update();
        return new Posted(ledgerId, newOnHand, newAvg, false);
    }

    /** FIFO consumption of cost layers. Layers can lag a rounding-free ledger only if data was altered outside the engine. */
    private void consumeLayers(UUID loc, UUID variant, UUID batch, BigDecimal qty) {
        var layers = jdbc.sql("""
                SELECT id, qty_remaining FROM stock_layer WHERE location_id = :l AND variant_id = :v AND batch_id IS NOT DISTINCT FROM :b AND qty_remaining > 0
                ORDER BY received_at, id FOR UPDATE""").param("l", loc).param("v", variant).param("b", batch)
                .query((rs, n) -> new Object[]{rs.getLong(1), rs.getBigDecimal(2)}).list();
        BigDecimal left = qty;
        for (Object[] l : layers) {
            if (left.signum() == 0) break;
            BigDecimal rem = (BigDecimal) l[1];
            BigDecimal take = rem.min(left);
            jdbc.sql("UPDATE stock_layer SET qty_remaining = qty_remaining - :t WHERE id = :id").param("t", take).param("id", l[0]).update();
            left = left.subtract(take);
        }
        if (left.signum() > 0) throw new IllegalStateException("cost layers are out of step with the ledger for " + variant);
    }

    /** Remove stock that came from one specific receipt (used when reversing an inflow): only possible if none of it was used. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void withdrawLayerOf(long ledgerId, BigDecimal qty) {
        int rows = jdbc.sql("UPDATE stock_layer SET qty_remaining = qty_remaining - :q WHERE ledger_id = :g AND qty_remaining >= :q").param("q", qty).param("g", ledgerId).update();
        if (rows == 0) throw new Errors.Conflict("Some of that stock has already been used or sold, so the movement can't be reversed. Post an adjustment instead.");
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void restoreLayer(UUID loc, UUID variant, UUID batch, long ledgerId, BigDecimal qty, BigDecimal cost) {
        jdbc.sql("INSERT INTO stock_layer(ledger_id, location_id, variant_id, batch_id, received_at, qty_original, qty_remaining, unit_cost) VALUES (:g,:l,:v,:b,now(),:q,:q,:c)")
                .param("g", ledgerId).param("l", loc).param("v", variant).param("b", batch).param("q", qty).param("c", cost).update();
    }

    public BigDecimal[] balance(UUID loc, UUID variant, UUID batch) {
        return jdbc.sql("SELECT on_hand, avg_cost FROM stock_balance WHERE location_id = :l AND variant_id = :v AND batch_id IS NOT DISTINCT FROM :b")
                .param("l", loc).param("v", variant).param("b", batch).query((rs, n) -> new BigDecimal[]{rs.getBigDecimal(1), rs.getBigDecimal(2)}).optional()
                .orElse(new BigDecimal[]{BigDecimal.ZERO.setScale(3), BigDecimal.ZERO.setScale(4)});
    }
}
