package com.abhis.retail.stockops;

import com.abhis.retail.accounting.AccountingService;
import com.abhis.retail.accounting.AccountingService.Line;
import com.abhis.retail.audit.AuditService;
import com.abhis.retail.common.DocumentNumbers;
import com.abhis.retail.common.EntityContext;
import com.abhis.retail.common.Errors;
import com.abhis.retail.core.money.Money;
import com.abhis.retail.identity.AccessService;
import com.abhis.retail.inventory.InventoryDtos.BatchIn;
import com.abhis.retail.inventory.InventoryEngine;
import com.abhis.retail.inventory.InventoryEngine.Posting;
import com.abhis.retail.inventory.InventoryEngine.Type;
import com.abhis.retail.inventory.InventoryService;
import com.abhis.retail.stockops.StockOpsDtos.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.*;

/**
 * Repacking (one bulk input into several packs) and BOM assembly (several components into one product).
 * Value is conserved: the input's cost is spread over the outputs by weight; any cent-level rounding difference is booked to stock losses.
 */
@Service
public class ConversionService {
    private static final String INR = "INR";
    private final JdbcClient jdbc; private final AccessService access; private final AuditService audit; private final EntityContext entity; private final DocumentNumbers numbers;
    private final InventoryEngine engine; private final InventoryService inventory; private final AccountingService accounting; private final SerialService serials; private final BigDecimal wastageTolerancePct;
    public ConversionService(JdbcClient jdbc, AccessService access, AuditService audit, EntityContext entity, DocumentNumbers numbers, InventoryEngine engine, InventoryService inventory,
                             AccountingService accounting, SerialService serials, @Value("${retail.stock.repack-wastage-tolerance-pct:2}") BigDecimal wastageTolerancePct) {
        this.jdbc = jdbc; this.access = access; this.audit = audit; this.entity = entity; this.numbers = numbers; this.engine = engine; this.inventory = inventory;
        this.accounting = accounting; this.serials = serials; this.wastageTolerancePct = wastageTolerancePct;
    }

    private void requirePlain(UUID variantId, String what) {
        if (serials.kindOf(variantId).tracking().equals("SERIAL")) throw new Errors.Invalid(what + " cannot be serial-tracked in a conversion.");
    }

    @Transactional
    public ConversionOut repack(RepackIn in) {
        access.requireAt("conversion.post", in.locationId());
        UUID e = entity.currentEntityId();
        if (in.inputQty().signum() <= 0) throw new Errors.Invalid("Input quantity must be greater than zero.");
        requirePlain(in.inputVariantId(), "The input item");
        var inKind = serials.kindOf(in.inputVariantId());
        if (inKind.tracking().equals("BATCH") && in.inputBatchId() == null) throw new Errors.Invalid("Choose the batch being repacked.");
        // weight of every output pack, and wastage
        BigDecimal produced = BigDecimal.ZERO; List<BigDecimal> weights = new ArrayList<>();
        for (ConvOutLineIn o : in.outputs()) {
            if (o.quantity().signum() <= 0 || o.basisQty().signum() <= 0) throw new Errors.Invalid("Output quantity and pack size must be greater than zero.");
            requirePlain(o.variantId(), "An output item");
            BigDecimal w = o.quantity().multiply(o.basisQty()); weights.add(w); produced = produced.add(w);
        }
        BigDecimal wastage = in.inputQty().subtract(produced);
        if (wastage.signum() < 0) throw new Errors.Invalid("Outputs weigh " + produced.stripTrailingZeros().toPlainString() + " but only " + in.inputQty().stripTrailingZeros().toPlainString() + " was taken out.");
        BigDecimal pct = wastage.multiply(BigDecimal.valueOf(100)).divide(in.inputQty(), 4, RoundingMode.HALF_UP);
        if (pct.compareTo(wastageTolerancePct) > 0 && (in.wastageReason() == null || in.wastageReason().trim().length() < 3))
            throw new Errors.Invalid("Wastage is " + pct.setScale(2, RoundingMode.HALF_UP) + "% which is above the " + wastageTolerancePct + "% allowed; give a reason.");
        String no = numbers.next(e, "CNV", LocalDate.now());
        var out = engine.post(new Posting(in.locationId(), in.inputVariantId(), in.inputBatchId(), Type.REPACK_OUT, in.inputQty().negate(), null, null, "CONVERSION", no, null, null, access.currentUserId(), null));
        BigDecimal inCost = jdbc.sql("SELECT unit_cost FROM stock_ledger WHERE id = :i").param("i", out.ledgerId()).query(BigDecimal.class).single();
        Money total = Money.ofRounded(INR, in.inputQty().multiply(inCost), RoundingMode.HALF_UP);
        List<Money> shares = total.allocate(weights);
        UUID cid = jdbc.sql("INSERT INTO stock_conversion(entity_id, location_id, number, kind, wastage_qty, total_cost, note, created_by) VALUES (:e,:l,:n,'REPACK',:w,:t,:no,:u) RETURNING id")
                .param("e", e).param("l", in.locationId()).param("n", no).param("w", wastage).param("t", total.amount()).param("no", note(in.note(), in.wastageReason())).param("u", access.currentUserId()).query(UUID.class).single();
        jdbc.sql("INSERT INTO stock_conversion_line(conversion_id, direction, variant_id, batch_id, quantity, basis_qty, unit_cost, ledger_id) VALUES (:c,'IN',:v,:b,:q,NULL,:uc,:g)")
                .param("c", cid).param("v", in.inputVariantId()).param("b", in.inputBatchId()).param("q", in.inputQty()).param("uc", inCost).param("g", out.ledgerId()).update();
        BigDecimal booked = BigDecimal.ZERO;
        for (int i = 0; i < in.outputs().size(); i++) {
            ConvOutLineIn o = in.outputs().get(i);
            BigDecimal unit = shares.get(i).amount().divide(o.quantity(), 4, RoundingMode.HALF_UP);
            UUID batch = outputBatch(o, in.inputBatchId());
            var p = engine.post(new Posting(in.locationId(), o.variantId(), batch, Type.REPACK_IN, o.quantity(), unit, null, "CONVERSION", no, null, null, access.currentUserId(), null));
            jdbc.sql("INSERT INTO stock_conversion_line(conversion_id, direction, variant_id, batch_id, quantity, basis_qty, unit_cost, ledger_id) VALUES (:c,'OUT',:v,:b,:q,:bq,:uc,:g)")
                    .param("c", cid).param("v", o.variantId()).param("b", batch).param("q", o.quantity()).param("bq", o.basisQty()).param("uc", unit).param("g", p.ledgerId()).update();
            booked = booked.add(o.quantity().multiply(unit).setScale(2, RoundingMode.HALF_UP));
        }
        rounding(in.locationId(), cid, no, total.amount(), booked);
        audit.record("STOCK_REPACK", "stock_conversion", cid.toString(), in.locationId(), Map.of("number", no, "wastage", wastage.toPlainString()));
        return get(cid);
    }

    private static String note(String note, String reason) { return ((note == null ? "" : note.trim()) + (reason == null || reason.isBlank() ? "" : " [wastage: " + reason.trim() + "]")).trim(); }

    private UUID outputBatch(ConvOutLineIn o, UUID inputBatch) {
        var k = serials.kindOf(o.variantId());
        if (!k.tracking().equals("BATCH")) return null;
        if (o.batchId() != null) return o.batchId();
        if (o.newBatch() != null) return inventory.findOrCreateBatch(o.variantId(), o.newBatch());
        if (Boolean.TRUE.equals(o.inheritBatch()) && inputBatch != null) {
            var b = jdbc.sql("SELECT batch_no, mfg_date, expiry_date FROM batch WHERE id = :i").param("i", inputBatch)
                    .query((rs, n) -> new BatchIn(rs.getString(1), rs.getObject(2, LocalDate.class), rs.getObject(3, LocalDate.class), null)).single();
            return inventory.findOrCreateBatch(o.variantId(), b);
        }
        throw new Errors.Invalid("Batch-tracked output needs a batch (existing, new, or inherit from the input).");
    }

    /** Books the cent-level difference between what left and what arrived so inventory in the books equals the stock valuation. */
    private void rounding(UUID loc, UUID cid, String no, BigDecimal consumed, BigDecimal produced) {
        BigDecimal diff = produced.subtract(consumed).setScale(2, RoundingMode.HALF_UP);
        if (diff.signum() == 0) return;
        List<Line> lines = diff.signum() > 0 ? List.of(Line.dr(AccountingService.INVENTORY, diff), Line.cr(AccountingService.STOCK_LOSS, diff))
                : List.of(Line.dr(AccountingService.STOCK_LOSS, diff.negate()), Line.cr(AccountingService.INVENTORY, diff.negate()));
        accounting.post(new AccountingService.Entry(LocalDate.now(), loc, "CONVERSION", cid.toString(), "Conversion rounding " + no, lines));
    }

    // ---- BOM ----
    @Transactional
    public BomOut createBom(BomIn in) {
        access.requireGlobal("bom.manage");
        UUID e = entity.currentEntityId();
        if (in.outputQty().signum() <= 0) throw new Errors.Invalid("Output quantity must be greater than zero.");
        requirePlain(in.outputVariantId(), "The output item");
        Set<UUID> seen = new HashSet<>();
        for (BomLineIn l : in.components()) {
            if (l.quantity().signum() <= 0) throw new Errors.Invalid("Component quantities must be greater than zero.");
            if (l.variantId().equals(in.outputVariantId())) throw new Errors.Invalid("A product cannot be its own component.");
            if (!seen.add(l.variantId())) throw new Errors.Invalid("A component is listed twice.");
            var k = serials.kindOf(l.variantId());
            if (!k.tracking().equals("NONE")) throw new Errors.Invalid("Components must be untracked items for now (batch/serial components are a documented limitation).");
        }
        if (!serials.kindOf(in.outputVariantId()).tracking().equals("NONE")) throw new Errors.Invalid("The assembled item must be untracked for now (documented limitation).");
        UUID id = jdbc.sql("INSERT INTO bom(entity_id, name, output_variant, output_qty) VALUES (:e,:n,:v,:q) RETURNING id").param("e", e).param("n", in.name().trim()).param("v", in.outputVariantId()).param("q", in.outputQty()).query(UUID.class).single();
        for (BomLineIn l : in.components()) jdbc.sql("INSERT INTO bom_line(bom_id, component_variant, quantity) VALUES (:b,:v,:q)").param("b", id).param("v", l.variantId()).param("q", l.quantity()).update();
        audit.record("BOM_CREATED", "bom", id.toString(), null, Map.of("name", in.name()));
        return getBom(id);
    }

    public List<BomOut> listBoms() {
        access.requireAnywhere("conversion.post");
        return jdbc.sql("SELECT id FROM bom WHERE entity_id = :e ORDER BY name").param("e", entity.currentEntityId()).query(UUID.class).list().stream().map(this::getBom).toList();
    }

    public BomOut getBom(UUID id) {
        var h = jdbc.sql("SELECT b.name, b.output_variant, v.sku::text, b.output_qty, b.is_active FROM bom b JOIN product_variant v ON v.id = b.output_variant WHERE b.id = :i AND b.entity_id = :e").param("i", id).param("e", entity.currentEntityId())
                .query((rs, n) -> new Object[]{rs.getString(1), rs.getObject(2, UUID.class), rs.getString(3), rs.getBigDecimal(4), rs.getBoolean(5)}).optional().orElseThrow(() -> new Errors.NotFound("BOM not found."));
        var comps = jdbc.sql("SELECT component_variant, quantity FROM bom_line WHERE bom_id = :b ORDER BY component_variant").param("b", id).query((rs, n) -> new BomLineIn(rs.getObject(1, UUID.class), rs.getBigDecimal(2))).list();
        return new BomOut(id, (String) h[0], (UUID) h[1], (String) h[2], (BigDecimal) h[3], (Boolean) h[4], comps);
    }

    @Transactional
    public ConversionOut assemble(AssembleIn in) {
        access.requireAt("conversion.post", in.locationId());
        UUID e = entity.currentEntityId();
        BomOut bom = getBom(in.bomId());
        if (!bom.active()) throw new Errors.Conflict("That BOM is inactive.");
        if (in.batches().signum() <= 0 || in.batches().stripTrailingZeros().scale() > 0) throw new Errors.Invalid("Number of batches must be a whole number above zero.");
        String no = numbers.next(e, "CNV", LocalDate.now());
        UUID cid = jdbc.sql("INSERT INTO stock_conversion(entity_id, location_id, number, kind, bom_id, total_cost, note, created_by) VALUES (:e,:l,:n,'ASSEMBLE',:b,0,:no,:u) RETURNING id")
                .param("e", e).param("l", in.locationId()).param("n", no).param("b", bom.id()).param("no", in.note() == null ? "" : in.note().trim()).param("u", access.currentUserId()).query(UUID.class).single();
        BigDecimal total = BigDecimal.ZERO;
        for (BomLineIn c : bom.components()) {
            BigDecimal q = c.quantity().multiply(in.batches());
            var p = engine.post(new Posting(in.locationId(), c.variantId(), null, Type.REPACK_OUT, q.negate(), null, null, "CONVERSION", no, null, null, access.currentUserId(), null));
            BigDecimal uc = jdbc.sql("SELECT unit_cost FROM stock_ledger WHERE id = :i").param("i", p.ledgerId()).query(BigDecimal.class).single();
            jdbc.sql("INSERT INTO stock_conversion_line(conversion_id, direction, variant_id, quantity, unit_cost, ledger_id) VALUES (:c,'IN',:v,:q,:uc,:g)").param("c", cid).param("v", c.variantId()).param("q", q).param("uc", uc).param("g", p.ledgerId()).update();
            total = total.add(q.multiply(uc));
        }
        Money cost = Money.ofRounded(INR, total, RoundingMode.HALF_UP);
        BigDecimal outQty = bom.outputQty().multiply(in.batches());
        BigDecimal unit = cost.amount().divide(outQty, 4, RoundingMode.HALF_UP);
        var p = engine.post(new Posting(in.locationId(), bom.outputVariantId(), null, Type.REPACK_IN, outQty, unit, null, "CONVERSION", no, null, null, access.currentUserId(), null));
        jdbc.sql("INSERT INTO stock_conversion_line(conversion_id, direction, variant_id, quantity, basis_qty, unit_cost, ledger_id) VALUES (:c,'OUT',:v,:q,1,:uc,:g)").param("c", cid).param("v", bom.outputVariantId()).param("q", outQty).param("uc", unit).param("g", p.ledgerId()).update();
        jdbc.sql("UPDATE stock_conversion SET total_cost = :t WHERE id = :c").param("t", cost.amount()).param("c", cid).update();
        rounding(in.locationId(), cid, no, cost.amount(), outQty.multiply(unit).setScale(2, RoundingMode.HALF_UP));
        audit.record("STOCK_ASSEMBLE", "stock_conversion", cid.toString(), in.locationId(), Map.of("number", no, "bom", bom.name()));
        return get(cid);
    }

    public ConversionOut get(UUID id) {
        var h = jdbc.sql("SELECT number, kind, wastage_qty, total_cost, location_id FROM stock_conversion WHERE id = :i AND entity_id = :e").param("i", id).param("e", entity.currentEntityId())
                .query((rs, n) -> new Object[]{rs.getString(1), rs.getString(2), rs.getBigDecimal(3), rs.getBigDecimal(4), rs.getObject(5, UUID.class)}).optional().orElseThrow(() -> new Errors.NotFound("Conversion not found."));
        access.requireAt("conversion.post", (UUID) h[4]);
        var lines = jdbc.sql("SELECT l.direction, l.variant_id, v.sku::text, l.quantity, l.unit_cost FROM stock_conversion_line l JOIN product_variant v ON v.id = l.variant_id WHERE l.conversion_id = :c ORDER BY l.direction DESC, v.sku")
                .param("c", id).query((rs, n) -> new ConvLineOut(rs.getString(1), rs.getObject(2, UUID.class), rs.getString(3), rs.getBigDecimal(4), rs.getBigDecimal(5))).list();
        return new ConversionOut(id, (String) h[0], (String) h[1], (BigDecimal) h[2], (BigDecimal) h[3], lines);
    }
}
