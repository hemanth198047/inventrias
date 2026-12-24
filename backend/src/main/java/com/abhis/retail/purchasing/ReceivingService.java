package com.abhis.retail.purchasing;

import com.abhis.retail.audit.AuditService;
import com.abhis.retail.common.DocumentNumbers;
import com.abhis.retail.common.EntityContext;
import com.abhis.retail.common.Errors;
import com.abhis.retail.core.money.Money;
import com.abhis.retail.identity.AccessService;
import com.abhis.retail.inventory.InventoryEngine;
import com.abhis.retail.inventory.InventoryEngine.Posting;
import com.abhis.retail.inventory.InventoryEngine.Type;
import com.abhis.retail.inventory.InventoryService;
import com.abhis.retail.purchasing.PurchasingDtos.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.*;

@Service
public class ReceivingService {
    private final com.abhis.retail.stockops.SerialService serialUnits;
    private static final Set<String> CHARGE_KINDS = Set.of("FREIGHT", "LOADING", "INSURANCE", "CUSTOMS", "OTHER");
    private final JdbcClient jdbc; private final AccessService access; private final AuditService audit; private final EntityContext entity;
    private final DocumentNumbers numbers; private final InventoryEngine engine; private final InventoryService inventory; private final BigDecimal overReceiptPct; private final com.abhis.retail.accounting.AccountingService accounting;
    public ReceivingService(JdbcClient jdbc, AccessService access, AuditService audit, EntityContext entity, DocumentNumbers numbers, InventoryEngine engine,
                            InventoryService inventory, com.abhis.retail.accounting.AccountingService accounting, com.abhis.retail.stockops.SerialService serialUnits, @Value("${retail.procurement.over-receipt-pct:0}") BigDecimal overReceiptPct) {
        this.jdbc = jdbc; this.access = access; this.audit = audit; this.entity = entity; this.numbers = numbers; this.engine = engine; this.inventory = inventory; this.overReceiptPct = overReceiptPct; this.accounting = accounting; this.serialUnits = serialUnits;
    }

    private record PoLine(UUID id, UUID variantId, BigDecimal ordered, BigDecimal received, BigDecimal unitCost) {}

    @Transactional
    public GrnOut receive(GrnIn in) {
        access.requireAt("purchase.receive", in.locationId());
        UUID e = entity.currentEntityId();
        if (in.idempotencyKey() != null) {
            var dup = jdbc.sql("SELECT id FROM goods_receipt WHERE entity_id = :e AND grn_number = (SELECT reference_id FROM stock_ledger WHERE idempotency_key = :k LIMIT 1)").param("e", e).param("k", in.idempotencyKey() + ":0").query(UUID.class).optional();
            if (dup.isPresent()) return get(dup.get());
        }
        jdbc.sql("SELECT 1 FROM supplier WHERE id = :s AND entity_id = :e AND is_active").param("s", in.supplierId()).param("e", e).query(Integer.class).optional().orElseThrow(() -> new Errors.Invalid("Choose an active supplier."));
        LocalDate date = in.receivedDate() == null ? LocalDate.now() : in.receivedDate();
        if (date.isAfter(LocalDate.now())) throw new Errors.Invalid("Received date cannot be in the future.");
        Map<UUID, PoLine> poLines = new HashMap<>();
        if (in.poId() != null) {
            var po = jdbc.sql("SELECT status, location_id, supplier_id FROM purchase_order WHERE id = :id AND entity_id = :e FOR UPDATE").param("id", in.poId()).param("e", e)
                    .query((rs, n) -> new Object[]{rs.getString(1), rs.getObject(2, UUID.class), rs.getObject(3, UUID.class)}).optional().orElseThrow(() -> new Errors.NotFound("Purchase order not found."));
            if (!(po[0].equals("APPROVED") || po[0].equals("PARTIALLY_RECEIVED"))) throw new Errors.Conflict("Goods can only be received against an approved order that is not yet complete.");
            if (!po[1].equals(in.locationId()) || !po[2].equals(in.supplierId())) throw new Errors.Invalid("The receipt's location and supplier must match the order.");
            jdbc.sql("SELECT id, variant_id, ordered_qty, received_qty, unit_cost FROM purchase_order_line WHERE po_id = :p FOR UPDATE").param("p", in.poId())
                    .query((rs, n) -> new PoLine(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getBigDecimal(3), rs.getBigDecimal(4), rs.getBigDecimal(5))).list().forEach(l -> poLines.put(l.id(), l));
        }
        String grnNumber = numbers.next(e, "GRN", date);
        UUID grnId = jdbc.sql("INSERT INTO goods_receipt(entity_id, location_id, supplier_id, po_id, grn_number, received_date, supplier_ref, notes, posted_by) VALUES (:e,:l,:s,:p,:n,:d,:r,:no,:u) RETURNING id")
                .param("e", e).param("l", in.locationId()).param("s", in.supplierId()).param("p", in.poId()).param("n", grnNumber).param("d", date).param("r", in.supplierRef())
                .param("no", in.notes() == null ? "" : in.notes()).param("u", access.currentUserId()).query(UUID.class).single();

        // Resolve each line (cost, batch) first, so landed-cost allocation sees all lines.
        record Resolved(GrnLineIn in, UUID batchId, BigDecimal cost, PoLine po) {}
        List<Resolved> rs = new ArrayList<>(); Set<String> keys = new HashSet<>();
        for (GrnLineIn l : in.lines()) {
            if (l.quantity().signum() <= 0) throw new Errors.Invalid("Received quantity must be greater than zero.");
            PoLine pl = null; BigDecimal cost = l.unitCost();
            if (in.poId() != null) {
                if (l.poLineId() == null) throw new Errors.Invalid("Each line of a receipt against an order must name the order line.");
                pl = poLines.get(l.poLineId());
                if (pl == null || !pl.variantId().equals(l.variantId())) throw new Errors.Invalid("That line does not belong to the order.");
                BigDecimal maxQty = pl.ordered().multiply(BigDecimal.ONE.add(overReceiptPct.divide(BigDecimal.valueOf(100), 6, RoundingMode.HALF_UP))).setScale(3, RoundingMode.DOWN);
                BigDecimal already = pl.received();
                for (Resolved r : rs) if (r.po() != null && r.po().id().equals(pl.id())) already = already.add(r.in().quantity());
                if (already.add(l.quantity()).compareTo(maxQty) > 0) throw new Errors.Conflict("Receiving that much would exceed the ordered quantity (" + pl.ordered().stripTrailingZeros().toPlainString() + ", " + pl.received().stripTrailingZeros().toPlainString() + " already received).");
                cost = pl.unitCost();
            } else if (cost == null) throw new Errors.Invalid("Enter the unit cost for each line.");
            if (cost.signum() < 0 || cost.stripTrailingZeros().scale() > 4) throw new Errors.Invalid("Cost must be zero or more with at most 4 decimals.");
            boolean serial = serialUnits.isSerial(l.variantId());
            if (serial) {
                if (l.serials() == null || l.serials().isEmpty()) throw new Errors.Invalid("Enter the serial number of every unit received for this item.");
                if (l.quantity().stripTrailingZeros().scale() > 0 || l.quantity().intValueExact() != l.serials().size()) throw new Errors.Invalid("The number of serial numbers (" + l.serials().size() + ") must equal the quantity received (" + l.quantity().stripTrailingZeros().toPlainString() + ").");
                if (l.batchId() != null || l.newBatch() != null) throw new Errors.Invalid("Serial-numbered items do not use batches.");
            } else if (l.serials() != null && !l.serials().isEmpty()) throw new Errors.Invalid("Serial numbers were given for an item that is not serial-tracked.");
            UUID batch = l.batchId();
            if (l.newBatch() != null) { if (batch != null) throw new Errors.Invalid("Choose an existing batch or enter a new one, not both."); batch = inventory.findOrCreateBatch(l.variantId(), l.newBatch()); }
            if (!keys.add(l.variantId() + "|" + batch + "|" + l.poLineId())) throw new Errors.Invalid("The same item and batch appears twice; combine the quantities.");
            rs.add(new Resolved(l, batch, cost, pl));
        }
        List<ChargeIn> charges = in.charges() == null ? List.of() : in.charges();
        BigDecimal chargesTotal = BigDecimal.ZERO;
        for (ChargeIn c : charges) {
            if (!CHARGE_KINDS.contains(c.kind())) throw new Errors.Invalid("Unknown charge type " + c.kind() + ".");
            if (c.amount().signum() <= 0 || c.amount().stripTrailingZeros().scale() > 2) throw new Errors.Invalid("A charge must be positive with at most 2 decimals.");
            chargesTotal = chargesTotal.add(c.amount());
            jdbc.sql("INSERT INTO goods_receipt_charge(grn_id, kind, amount, description) VALUES (:g,:k,:a,:d)").param("g", grnId).param("k", c.kind()).param("a", c.amount()).param("d", c.description()).update();
        }
        // Landed cost: charges are spread over lines in proportion to line value (largest remainder, so nothing is lost to rounding).
        List<BigDecimal> weights = new ArrayList<>();
        for (Resolved r : rs) weights.add(r.cost().multiply(r.in().quantity()));
        BigDecimal weightSum = weights.stream().reduce(BigDecimal.ZERO, BigDecimal::add);
        List<Money> alloc;
        if (chargesTotal.signum() == 0) alloc = rs.stream().map(r -> Money.zero("INR")).toList();
        else if (weightSum.signum() == 0) alloc = Money.ofExact("INR", chargesTotal).allocate(rs.stream().map(r -> r.in().quantity()).toList());
        else alloc = Money.ofExact("INR", chargesTotal).allocate(weights);

        int idx = 0;
        for (int i = 0; i < rs.size(); i++) {
            Resolved r = rs.get(i);
            BigDecimal landed = r.cost().multiply(r.in().quantity()).add(alloc.get(i).amount()).divide(r.in().quantity(), 4, RoundingMode.HALF_UP);
            if (landed.compareTo(r.cost()) < 0) landed = r.cost();
            String lineKey = in.idempotencyKey() == null ? null : in.idempotencyKey() + ":" + idx;
            long ledgerId = r.in().serials() != null && !r.in().serials().isEmpty()
                    ? serialUnits.receiveUnits(in.locationId(), r.in().variantId(), r.in().serials(), landed, Type.PURCHASE_RECEIPT, "GRN", grnNumber, lineKey)
                    : engine.post(new Posting(in.locationId(), r.in().variantId(), r.batchId(), Type.PURCHASE_RECEIPT, r.in().quantity(), landed, null, "GRN", grnNumber, null,
                    lineKey, access.currentUserId(), null)).ledgerId();
            idx++;
            jdbc.sql("INSERT INTO goods_receipt_line(grn_id, po_line_id, variant_id, batch_id, quantity, unit_cost, landed_unit_cost, ledger_id) VALUES (:g,:p,:v,:b,:q,:c,:lc,:l)")
                    .param("g", grnId).param("p", r.in().poLineId()).param("v", r.in().variantId()).param("b", r.batchId()).param("q", r.in().quantity()).param("c", r.cost()).param("lc", landed).param("l", ledgerId).update();
            if (r.po() != null) jdbc.sql("UPDATE purchase_order_line SET received_qty = received_qty + :q WHERE id = :id").param("q", r.in().quantity()).param("id", r.po().id()).update();
        }
        if (in.poId() != null) refreshPoStatus(in.poId());
        audit.record("GRN_POSTED", "goods_receipt", grnId.toString(), in.locationId(), Map.of("number", grnNumber, "lines", rs.size(), "charges", chargesTotal.toPlainString()));
        return get(grnId);
    }

    @Transactional
    public GrnOut reverse(UUID grnId, ReverseGrnIn in) {
        var h = jdbc.sql("SELECT location_id, status, po_id FROM goods_receipt WHERE id = :id AND entity_id = :e FOR UPDATE").param("id", grnId).param("e", entity.currentEntityId())
                .query((rs, n) -> new Object[]{rs.getObject(1, UUID.class), rs.getString(2), rs.getObject(3, UUID.class)}).optional().orElseThrow(() -> new Errors.NotFound("Receipt not found."));
        access.requireAt("purchase.receive", (UUID) h[0]);
        access.requireAt("inventory.reverse", (UUID) h[0]);
        if (!h[1].equals("POSTED")) throw new Errors.Conflict("This receipt was already reversed.");
        if (jdbc.sql("SELECT EXISTS (SELECT 1 FROM supplier_bill WHERE grn_id = :g AND status <> 'CANCELLED') OR EXISTS (SELECT 1 FROM supplier_bill_line bl JOIN goods_receipt_line gl ON gl.id = bl.grn_line_id JOIN supplier_bill b ON b.id = bl.bill_id WHERE gl.grn_id = :g AND b.status <> 'CANCELLED')")
                .param("g", grnId).query(Boolean.class).single()) throw new Errors.Conflict("A supplier bill refers to this receipt. Cancel the bill first.");
        var lines = jdbc.sql("SELECT id, ledger_id, po_line_id, quantity FROM goods_receipt_line WHERE grn_id = :g").param("g", grnId)
                .query((rs, n) -> new Object[]{rs.getObject(1, UUID.class), rs.getLong(2), rs.getObject(3, UUID.class), rs.getBigDecimal(4)}).list();
        for (Object[] l : lines) {
            // Serial units received on this receipt can be taken back only while every one is still in stock here.
            var units = jdbc.sql("SELECT serial, status, location_id FROM serial_unit WHERE entity_id = :e AND received_ledger_id = :l").param("e", entity.currentEntityId()).param("l", l[1])
                    .query((rs, n) -> new Object[]{rs.getString(1), rs.getString(2), rs.getObject(3, UUID.class)}).list();
            for (Object[] u : units) if (!"IN_STOCK".equals(u[1]) || !h[0].equals(u[2]))
                throw new Errors.Conflict("Serial " + u[0] + " from this receipt has been sold, moved or written off, so the receipt cannot be reversed. Return or correct that unit first.");
            if (!units.isEmpty()) jdbc.sql("DELETE FROM serial_unit WHERE entity_id = :e AND received_ledger_id = :l").param("e", entity.currentEntityId()).param("l", l[1]).update();
            inventory.reverseInternal((Long) l[1], "Receipt reversed: " + in.reason().trim(), null, !units.isEmpty());
            if (l[2] != null) jdbc.sql("UPDATE purchase_order_line SET received_qty = received_qty - :q WHERE id = :id").param("q", l[3]).param("id", l[2]).update();
        }
        jdbc.sql("UPDATE goods_receipt SET status='REVERSED', reversed_at=now(), reversed_by=:u, reverse_reason=:r WHERE id=:id").param("u", access.currentUserId()).param("r", in.reason().trim()).param("id", grnId).update();
        if (h[2] != null) refreshPoStatus((UUID) h[2]);
        audit.record("GRN_REVERSED", "goods_receipt", grnId.toString(), (UUID) h[0], Map.of("reason", in.reason().trim()));
        return get(grnId);
    }

    private void refreshPoStatus(UUID poId) {
        var sums = jdbc.sql("SELECT coalesce(sum(received_qty),0), bool_and(received_qty >= ordered_qty) FROM purchase_order_line WHERE po_id = :p").param("p", poId)
                .query((rs, n) -> new Object[]{rs.getBigDecimal(1), rs.getBoolean(2)}).single();
        String status = ((BigDecimal) sums[0]).signum() == 0 ? "APPROVED" : ((Boolean) sums[1] ? "RECEIVED" : "PARTIALLY_RECEIVED");
        jdbc.sql("UPDATE purchase_order SET status = :s, version = version + 1 WHERE id = :p AND status IN ('APPROVED','PARTIALLY_RECEIVED','RECEIVED')").param("s", status).param("p", poId).update();
    }

    public GrnOut get(UUID id) {
        var h = jdbc.sql("SELECT g.location_id, g.supplier_id, s.name, g.po_id, g.grn_number, g.status, g.supplier_ref, g.received_date FROM goods_receipt g JOIN supplier s ON s.id = g.supplier_id WHERE g.id = :id AND g.entity_id = :e")
                .param("id", id).param("e", entity.currentEntityId()).query((rs, n) -> new Object[]{rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getString(3), rs.getObject(4, UUID.class), rs.getString(5),
                        rs.getString(6), rs.getString(7), rs.getObject(8, LocalDate.class)}).optional().orElseThrow(() -> new Errors.NotFound("Receipt not found."));
        access.requireAt("purchase.read", (UUID) h[0]);
        var lines = jdbc.sql("SELECT l.id, l.variant_id, v.sku::text, p.name, l.batch_id, l.quantity, l.unit_cost, l.landed_unit_cost FROM goods_receipt_line l JOIN product_variant v ON v.id = l.variant_id JOIN product p ON p.id = v.product_id WHERE l.grn_id = :g ORDER BY p.name, v.sku")
                .param("g", id).query((rs, n) -> new GrnLineOut(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getString(3), rs.getString(4), rs.getObject(5, UUID.class), rs.getBigDecimal(6), rs.getBigDecimal(7), rs.getBigDecimal(8))).list();
        BigDecimal ch = jdbc.sql("SELECT coalesce(sum(amount),0) FROM goods_receipt_charge WHERE grn_id = :g").param("g", id).query(BigDecimal.class).single();
        return new GrnOut(id, (String) h[4], (String) h[5], (UUID) h[0], (UUID) h[1], (String) h[2], (UUID) h[3], (String) h[6], (LocalDate) h[7], ch, lines);
    }

    @Transactional
    public ReturnOut returnToSupplier(ReturnIn in) {
        access.requireAt("purchase.receive", in.locationId());
        UUID e = entity.currentEntityId();
        jdbc.sql("SELECT 1 FROM supplier WHERE id = :s AND entity_id = :e").param("s", in.supplierId()).param("e", e).query(Integer.class).optional().orElseThrow(() -> new Errors.Invalid("Choose a supplier."));
        String number = numbers.next(e, "PRT", LocalDate.now());
        UUID id = jdbc.sql("INSERT INTO purchase_return(entity_id, location_id, supplier_id, return_number, reason, credit_amount, created_by) VALUES (:e,:l,:s,:n,:r,0,:u) RETURNING id")
                .param("e", e).param("l", in.locationId()).param("s", in.supplierId()).param("n", number).param("r", in.reason().trim()).param("u", access.currentUserId()).query(UUID.class).single();
        BigDecimal credit = BigDecimal.ZERO;
        for (ReturnLineIn l : in.lines()) {
            if (l.quantity().signum() <= 0) throw new Errors.Invalid("Return quantity must be greater than zero.");
            if (l.unitCost().signum() < 0 || l.unitCost().stripTrailingZeros().scale() > 4) throw new Errors.Invalid("Cost must be zero or more with at most 4 decimals.");
            var posted = engine.post(new Posting(in.locationId(), l.variantId(), l.batchId(), Type.PURCHASE_RETURN, l.quantity().negate(), null, null, "PURCHASE_RETURN", number, null, null, access.currentUserId(), null));
            jdbc.sql("INSERT INTO purchase_return_line(return_id, variant_id, batch_id, quantity, unit_cost, ledger_id) VALUES (:r,:v,:b,:q,:c,:l)")
                    .param("r", id).param("v", l.variantId()).param("b", l.batchId()).param("q", l.quantity()).param("c", l.unitCost()).param("l", posted.ledgerId()).update();
            credit = credit.add(l.quantity().multiply(l.unitCost()).setScale(2, RoundingMode.HALF_UP));
        }
        jdbc.sql("UPDATE purchase_return SET credit_amount = :c WHERE id = :id").param("c", credit).param("id", id).update();
        accounting.post(new com.abhis.retail.accounting.AccountingService.Entry(LocalDate.now(), in.locationId(), "PURCHASE_RETURN", id.toString(), "Return " + number, List.of(
                com.abhis.retail.accounting.AccountingService.Line.dr(com.abhis.retail.accounting.AccountingService.PAYABLE, credit).party("SUPPLIER", in.supplierId()),
                com.abhis.retail.accounting.AccountingService.Line.cr(com.abhis.retail.accounting.AccountingService.INVENTORY, credit))));
        audit.record("PURCHASE_RETURN", "purchase_return", id.toString(), in.locationId(), Map.of("number", number, "credit", credit.toPlainString()));
        return new ReturnOut(id, number, credit);
    }
}
