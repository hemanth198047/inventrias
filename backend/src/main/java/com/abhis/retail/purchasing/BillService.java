package com.abhis.retail.purchasing;

import com.abhis.retail.audit.AuditService;
import com.abhis.retail.common.DocumentNumbers;
import com.abhis.retail.common.EntityContext;
import com.abhis.retail.common.Errors;
import com.abhis.retail.core.security.AccessPolicy;
import com.abhis.retail.identity.AccessService;
import com.abhis.retail.purchasing.PurchasingDtos.*;
import com.abhis.retail.tax.TaxService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.*;

/** Supplier bills with three-way matching (order / receipt / bill) and payments with allocation to bills. */
@Service
public class BillService {
    private static final Set<String> METHODS = Set.of("CASH", "BANK_TRANSFER", "UPI", "CHEQUE", "OTHER");
    private final JdbcClient jdbc; private final AccessService access; private final AuditService audit; private final EntityContext entity;
    private final DocumentNumbers numbers; private final TaxService tax; private final BigDecimal priceTolerancePct; private final com.abhis.retail.accounting.AccountingService accounting;
    public BillService(JdbcClient jdbc, AccessService access, AuditService audit, EntityContext entity, DocumentNumbers numbers, TaxService tax, com.abhis.retail.accounting.AccountingService accounting,
                       @Value("${retail.procurement.price-tolerance-pct:2}") BigDecimal priceTolerancePct) {
        this.jdbc = jdbc; this.access = access; this.audit = audit; this.entity = entity; this.numbers = numbers; this.tax = tax; this.priceTolerancePct = priceTolerancePct; this.accounting = accounting;
    }

    @Transactional
    public BillOut enter(BillIn in) {
        access.requireAt("purchase.bill", in.locationId());
        UUID e = entity.currentEntityId();
        var sup = jdbc.sql("SELECT state_code, payment_terms_days FROM supplier WHERE id = :s AND entity_id = :e AND is_active").param("s", in.supplierId()).param("e", e)
                .query((rs, n) -> new Object[]{rs.getString(1), rs.getInt(2)}).optional().orElseThrow(() -> new Errors.Invalid("Choose an active supplier."));
        String locState = jdbc.sql("SELECT state_code FROM location WHERE id = :l AND entity_id = :e").param("l", in.locationId()).param("e", e).query(String.class).optional().orElseThrow(() -> new Errors.Invalid("Choose a location."));
        boolean intra = tax.intraState((String) sup[0], locState);
        if (in.billDate().isAfter(LocalDate.now())) throw new Errors.Invalid("Bill date cannot be in the future.");
        LocalDate due = in.dueDate() != null ? in.dueDate() : in.billDate().plusDays((Integer) sup[1]);
        if (due.isBefore(in.billDate())) throw new Errors.Invalid("Due date is before the bill date.");
        if (jdbc.sql("SELECT EXISTS (SELECT 1 FROM supplier_bill WHERE supplier_id = :s AND lower(supplier_bill_no) = lower(:n))").param("s", in.supplierId()).param("n", in.supplierBillNo().trim()).query(Boolean.class).single())
            throw new Errors.Conflict("This supplier's bill number " + in.supplierBillNo().trim() + " has already been entered.");
        BigDecimal other = in.otherCharges() == null ? BigDecimal.ZERO : in.otherCharges(), round = in.roundOff() == null ? BigDecimal.ZERO : in.roundOff();
        if (other.signum() < 0 || other.stripTrailingZeros().scale() > 2) throw new Errors.Invalid("Other charges must be zero or more with at most 2 decimals.");
        if (round.abs().compareTo(BigDecimal.ONE) >= 0 || round.stripTrailingZeros().scale() > 2) throw new Errors.Invalid("Round-off must be less than 1 rupee.");
        if (in.grnId() != null) {
            var g = jdbc.sql("SELECT supplier_id, status FROM goods_receipt WHERE id = :g AND entity_id = :e").param("g", in.grnId()).param("e", e)
                    .query((rs, n) -> new Object[]{rs.getObject(1, UUID.class), rs.getString(2)}).optional().orElseThrow(() -> new Errors.NotFound("Receipt not found."));
            if (!g[0].equals(in.supplierId())) throw new Errors.Invalid("That receipt is from a different supplier.");
            if (!g[1].equals("POSTED")) throw new Errors.Conflict("That receipt was reversed.");
        }
        String billNo = numbers.next(e, "BILL", in.billDate());
        UUID billId = jdbc.sql("""
                INSERT INTO supplier_bill(entity_id, supplier_id, grn_id, bill_number, supplier_bill_no, bill_date, due_date, match_status, taxable, tax_total, other_charges, round_off, total, notes, created_by)
                VALUES (:e,:s,:g,:bn,:sn,:bd,:dd,'UNMATCHED',0,0,:oc,:ro,:oc,:no,:u) RETURNING id""")
                .param("e", e).param("s", in.supplierId()).param("g", in.grnId()).param("bn", billNo).param("sn", in.supplierBillNo().trim()).param("bd", in.billDate()).param("dd", due)
                .param("oc", other).param("ro", round).param("no", in.notes() == null ? "" : in.notes()).param("u", access.currentUserId()).query(UUID.class).single();

        BigDecimal taxable = BigDecimal.ZERO, taxTot = BigDecimal.ZERO; boolean anyUnmatched = false, anyVariance = false;
        for (BillLineIn l : in.lines()) {
            if (l.quantity().signum() <= 0 || l.quantity().stripTrailingZeros().scale() > 3) throw new Errors.Invalid("Quantity must be positive with at most 3 decimals.");
            if (l.unitPrice().signum() < 0 || l.unitPrice().stripTrailingZeros().scale() > 4) throw new Errors.Invalid("Price must be zero or more with at most 4 decimals.");
            UUID variantId = l.variantId(); String note = null;
            if (l.grnLineId() != null) {
                var gl = jdbc.sql("""
                        SELECT gl.variant_id, gl.quantity, gl.unit_cost, g.supplier_id, g.status FROM goods_receipt_line gl JOIN goods_receipt g ON g.id = gl.grn_id
                        WHERE gl.id = :id AND g.entity_id = :e FOR UPDATE OF gl""").param("id", l.grnLineId()).param("e", e)
                        .query((rs, n) -> new Object[]{rs.getObject(1, UUID.class), rs.getBigDecimal(2), rs.getBigDecimal(3), rs.getObject(4, UUID.class), rs.getString(5)}).optional()
                        .orElseThrow(() -> new Errors.NotFound("Receipt line not found."));
                if (!gl[3].equals(in.supplierId())) throw new Errors.Invalid("A receipt line is from a different supplier.");
                if (!"POSTED".equals(gl[4])) throw new Errors.Conflict("A receipt line belongs to a reversed receipt.");
                if (variantId != null && !variantId.equals(gl[0])) throw new Errors.Invalid("Item does not match the receipt line.");
                variantId = (UUID) gl[0];
                if (jdbc.sql("SELECT EXISTS (SELECT 1 FROM supplier_bill_line bl JOIN supplier_bill b ON b.id = bl.bill_id WHERE bl.grn_line_id = :g AND b.status <> 'CANCELLED')").param("g", l.grnLineId()).query(Boolean.class).single())
                    throw new Errors.Conflict("That receipt line has already been billed.");
                BigDecimal rq = (BigDecimal) gl[1], rc = (BigDecimal) gl[2];
                List<String> issues = new ArrayList<>();
                if (l.quantity().compareTo(rq) != 0) issues.add("billed " + l.quantity().stripTrailingZeros().toPlainString() + " vs received " + rq.stripTrailingZeros().toPlainString());
                if (rc.signum() > 0) {
                    BigDecimal diffPct = l.unitPrice().subtract(rc).abs().multiply(BigDecimal.valueOf(100)).divide(rc, 4, RoundingMode.HALF_UP);
                    if (diffPct.compareTo(priceTolerancePct) > 0) issues.add("price " + l.unitPrice().toPlainString() + " vs agreed " + rc.toPlainString() + " (" + diffPct.setScale(1, RoundingMode.HALF_UP) + "%)");
                } else if (l.unitPrice().signum() > 0) issues.add("price " + l.unitPrice().toPlainString() + " vs agreed 0");
                if (!issues.isEmpty()) { anyVariance = true; note = String.join("; ", issues); }
            } else {
                if (variantId == null) throw new Errors.Invalid("Each line needs an item or a receipt line.");
                anyUnmatched = true; note = "not matched to a receipt";
            }
            TaxService.Rate rate = tax.rateForVariant(variantId, in.billDate());
            BigDecimal lineTaxable = l.quantity().multiply(l.unitPrice()).setScale(2, RoundingMode.HALF_UP);
            var b = tax.exclusive(lineTaxable, rate, intra);
            jdbc.sql("""
                    INSERT INTO supplier_bill_line(bill_id, grn_line_id, variant_id, quantity, unit_price, gst_rate_pct, cess_rate_pct, taxable, cgst, sgst, igst, cess, variance_note)
                    VALUES (:b,:g,:v,:q,:p,:gr,:cr,:t,:c,:s,:i,:ce,:n)""")
                    .param("b", billId).param("g", l.grnLineId()).param("v", variantId).param("q", l.quantity()).param("p", l.unitPrice()).param("gr", rate.gstPct()).param("cr", rate.cessPct())
                    .param("t", lineTaxable).param("c", b.cgst().amount()).param("s", b.sgst().amount()).param("i", b.igst().amount()).param("ce", b.cess().amount()).param("n", note).update();
            taxable = taxable.add(lineTaxable); taxTot = taxTot.add(b.totalTax().amount());
        }
        BigDecimal total = taxable.add(taxTot).add(other).add(round);
        if (total.signum() < 0) throw new Errors.Invalid("The bill total cannot be negative.");
        String match = anyUnmatched ? "UNMATCHED" : anyVariance ? "VARIANCE" : "MATCHED";
        jdbc.sql("UPDATE supplier_bill SET taxable=:t, tax_total=:x, total=:tot, match_status=:m WHERE id=:id").param("t", taxable).param("x", taxTot).param("tot", total).param("m", match).param("id", billId).update();
        var A = com.abhis.retail.accounting.AccountingService.class;
        List<com.abhis.retail.accounting.AccountingService.Line> jl = new ArrayList<>();
        jl.add(com.abhis.retail.accounting.AccountingService.Line.dr(com.abhis.retail.accounting.AccountingService.INVENTORY, taxable.add(other)));
        jl.add(com.abhis.retail.accounting.AccountingService.Line.dr(com.abhis.retail.accounting.AccountingService.INPUT_GST, taxTot));
        if (round.signum() > 0) jl.add(com.abhis.retail.accounting.AccountingService.Line.dr(com.abhis.retail.accounting.AccountingService.ROUND_OFF, round));
        if (round.signum() < 0) jl.add(com.abhis.retail.accounting.AccountingService.Line.cr(com.abhis.retail.accounting.AccountingService.ROUND_OFF, round.negate()));
        jl.add(com.abhis.retail.accounting.AccountingService.Line.cr(com.abhis.retail.accounting.AccountingService.PAYABLE, total).party("SUPPLIER", in.supplierId()));
        accounting.post(new com.abhis.retail.accounting.AccountingService.Entry(in.billDate(), in.locationId(), "BILL", billId.toString(), "Supplier bill " + in.supplierBillNo().trim(), jl));
        audit.record("BILL_ENTERED", "supplier_bill", billId.toString(), in.locationId(), Map.of("number", billNo, "match", match, "total", total.toPlainString()));
        return get(billId);
    }

    @Transactional
    public BillOut cancel(UUID id, String reason) {
        var b = jdbc.sql("SELECT status, paid FROM supplier_bill WHERE id = :id AND entity_id = :e FOR UPDATE").param("id", id).param("e", entity.currentEntityId())
                .query((rs, n) -> new Object[]{rs.getString(1), rs.getBigDecimal(2)}).optional().orElseThrow(() -> new Errors.NotFound("Bill not found."));
        access.requireGlobal("purchase.bill");
        if (reason == null || reason.trim().length() < 3) throw new Errors.Invalid("Give a reason for cancelling.");
        if (((BigDecimal) b[1]).signum() > 0) throw new Errors.Conflict("This bill has payments against it and can't be cancelled.");
        if (!(b[0].equals("OPEN") || b[0].equals("DISPUTED"))) throw new Errors.Conflict("This bill can't be cancelled.");
        jdbc.sql("UPDATE supplier_bill SET status='CANCELLED', version=version+1, notes = notes || :n WHERE id=:id").param("n", "\n[cancelled: " + reason.trim() + "]").param("id", id).update();
        accounting.reverseSource("BILL", id.toString(), "bill cancelled: " + reason.trim());
        audit.record("BILL_CANCELLED", "supplier_bill", id.toString(), null, Map.of("reason", reason.trim()));
        return get(id);
    }

    @Transactional
    public PaymentOut pay(PaymentIn in) {
        access.requireGlobal("purchase.pay");
        UUID e = entity.currentEntityId();
        if (!METHODS.contains(in.method())) throw new Errors.Invalid("Unknown payment method.");
        if (in.amount().signum() <= 0 || in.amount().stripTrailingZeros().scale() > 2) throw new Errors.Invalid("Amount must be positive with at most 2 decimals.");
        if (in.paidOn() != null && in.paidOn().isAfter(LocalDate.now())) throw new Errors.Invalid("Payment date cannot be in the future.");
        if (in.idempotencyKey() != null) {
            var d = jdbc.sql("SELECT id, pay_number, amount, method FROM supplier_payment WHERE idempotency_key = :k").param("k", in.idempotencyKey())
                    .query((rs, n) -> new PaymentOut(rs.getObject(1, UUID.class), rs.getString(2), rs.getBigDecimal(3), rs.getString(4), true)).optional();
            if (d.isPresent()) { if (d.get().amount().compareTo(in.amount()) != 0) throw new Errors.Conflict("That request key was already used for a different payment."); return d.get(); }
        }
        BigDecimal sum = in.allocations().stream().map(AllocationIn::amount).reduce(BigDecimal.ZERO, BigDecimal::add);
        if (sum.compareTo(in.amount()) != 0) throw new Errors.Invalid("The amounts allocated to bills must add up to the payment (" + in.amount().toPlainString() + ").");
        Set<UUID> ids = new HashSet<>();
        String payNo = numbers.next(e, "PAY", in.paidOn() == null ? LocalDate.now() : in.paidOn());
        UUID payId = jdbc.sql("INSERT INTO supplier_payment(entity_id, supplier_id, pay_number, amount, method, reference, paid_on, note, created_by, idempotency_key) VALUES (:e,:s,:n,:a,:m,:r,:d,:no,:u,:k) RETURNING id")
                .param("e", e).param("s", in.supplierId()).param("n", payNo).param("a", in.amount()).param("m", in.method()).param("r", in.reference()).param("d", in.paidOn() == null ? LocalDate.now() : in.paidOn())
                .param("no", in.note() == null ? "" : in.note()).param("u", access.currentUserId()).param("k", in.idempotencyKey()).query(UUID.class).single();
        boolean canOverrideMatch = access.policy().canGlobally("purchase.approve");
        for (AllocationIn a : in.allocations()) {
            if (!ids.add(a.billId())) throw new Errors.Invalid("A bill appears twice in the allocations.");
            if (a.amount().signum() <= 0 || a.amount().stripTrailingZeros().scale() > 2) throw new Errors.Invalid("Each allocation must be positive with at most 2 decimals.");
            var b = jdbc.sql("SELECT supplier_id, status, match_status, total, paid FROM supplier_bill WHERE id = :id AND entity_id = :e FOR UPDATE").param("id", a.billId()).param("e", e)
                    .query((rs, n) -> new Object[]{rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getBigDecimal(4), rs.getBigDecimal(5)}).optional().orElseThrow(() -> new Errors.NotFound("Bill not found."));
            if (!b[0].equals(in.supplierId())) throw new Errors.Invalid("A bill belongs to a different supplier.");
            if (b[1].equals("CANCELLED") || b[1].equals("PAID")) throw new Errors.Conflict("A bill is " + b[1].toString().toLowerCase(Locale.ROOT) + " and can't take a payment.");
            if (!b[2].equals("MATCHED") && !canOverrideMatch) throw new Errors.Conflict("A bill with unresolved matching differences needs someone with purchase approval rights to release payment.");
            BigDecimal remaining = ((BigDecimal) b[3]).subtract((BigDecimal) b[4]);
            if (a.amount().compareTo(remaining) > 0) throw new Errors.Conflict("That is more than the " + remaining.toPlainString() + " still owed on a bill.");
            BigDecimal newPaid = ((BigDecimal) b[4]).add(a.amount());
            jdbc.sql("UPDATE supplier_bill SET paid = :p, status = CASE WHEN :p >= total THEN 'PAID' ELSE 'PART_PAID' END, version = version + 1 WHERE id = :id").param("p", newPaid).param("id", a.billId()).update();
            jdbc.sql("INSERT INTO supplier_payment_allocation(payment_id, bill_id, amount) VALUES (:p,:b,:a)").param("p", payId).param("b", a.billId()).param("a", a.amount()).update();
        }
        String acct = in.method().equals("CASH") ? com.abhis.retail.accounting.AccountingService.CASH : com.abhis.retail.accounting.AccountingService.BANK;
        accounting.post(new com.abhis.retail.accounting.AccountingService.Entry(in.paidOn() == null ? LocalDate.now() : in.paidOn(), null, "SUPPLIER_PAYMENT", payId.toString(), "Payment " + payNo, List.of(
                com.abhis.retail.accounting.AccountingService.Line.dr(com.abhis.retail.accounting.AccountingService.PAYABLE, in.amount()).party("SUPPLIER", in.supplierId()),
                com.abhis.retail.accounting.AccountingService.Line.cr(acct, in.amount()))));
        audit.record("SUPPLIER_PAYMENT", "supplier_payment", payId.toString(), null, Map.of("number", payNo, "amount", in.amount().toPlainString(), "method", in.method()));
        return new PaymentOut(payId, payNo, in.amount(), in.method(), false);
    }

    public BillOut get(UUID id) {
        access.requireAnywhere("purchase.read");
        var h = jdbc.sql("SELECT b.*, s.name AS sname FROM supplier_bill b JOIN supplier s ON s.id = b.supplier_id WHERE b.id = :id AND b.entity_id = :e").param("id", id).param("e", entity.currentEntityId())
                .query((rs, n) -> new BillOut(id, rs.getString("bill_number"), rs.getString("supplier_bill_no"), rs.getObject("supplier_id", UUID.class), rs.getString("sname"), rs.getObject("bill_date", LocalDate.class),
                        rs.getObject("due_date", LocalDate.class), rs.getString("status"), rs.getString("match_status"), rs.getBigDecimal("taxable"), rs.getBigDecimal("tax_total"), rs.getBigDecimal("other_charges"),
                        rs.getBigDecimal("round_off"), rs.getBigDecimal("total"), rs.getBigDecimal("paid"), rs.getBigDecimal("total").subtract(rs.getBigDecimal("paid")), List.of(), rs.getInt("version"))).optional()
                .orElseThrow(() -> new Errors.NotFound("Bill not found."));
        var lines = jdbc.sql("SELECT l.id, l.variant_id, v.sku::text, l.quantity, l.unit_price, l.gst_rate_pct, l.taxable, l.cgst, l.sgst, l.igst, l.cess, l.variance_note FROM supplier_bill_line l JOIN product_variant v ON v.id = l.variant_id WHERE l.bill_id = :b ORDER BY v.sku")
                .param("b", id).query((rs, n) -> new BillLineOut(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getString(3), rs.getBigDecimal(4), rs.getBigDecimal(5), rs.getBigDecimal(6), rs.getBigDecimal(7),
                        rs.getBigDecimal(8), rs.getBigDecimal(9), rs.getBigDecimal(10), rs.getBigDecimal(11), rs.getString(12))).list();
        return new BillOut(h.id(), h.billNumber(), h.supplierBillNo(), h.supplierId(), h.supplierName(), h.billDate(), h.dueDate(), h.status(), h.matchStatus(), h.taxable(), h.taxTotal(), h.otherCharges(), h.roundOff(), h.total(), h.paid(), h.outstanding(), lines, h.version());
    }

    public Page<BillOut> list(UUID supplierId, String status, boolean openOnly, int limit, int offset) {
        access.requireAnywhere("purchase.read");
        int lim = Math.max(1, Math.min(limit, 100)), off = Math.max(0, offset);
        StringBuilder w = new StringBuilder(" WHERE b.entity_id = :e"); Map<String, Object> m = new HashMap<>(); m.put("e", entity.currentEntityId());
        if (supplierId != null) { w.append(" AND b.supplier_id = :s"); m.put("s", supplierId); }
        if (status != null && !status.isBlank()) { w.append(" AND b.status = :st"); m.put("st", status); }
        if (openOnly) w.append(" AND b.status IN ('OPEN','PART_PAID','DISPUTED')");
        long total = jdbc.sql("SELECT count(*) FROM supplier_bill b" + w).params(m).query(Long.class).single();
        m.put("lim", lim); m.put("off", off);
        List<UUID> ids = jdbc.sql("SELECT b.id FROM supplier_bill b" + w + " ORDER BY b.due_date, b.id LIMIT :lim OFFSET :off").params(m).query(UUID.class).list();
        return new Page<>(ids.stream().map(this::get).toList(), total, lim, off);
    }

    /** Payables by supplier: what was billed, paid and is overdue today, with return credits shown separately and netted. */
    public List<PayableRow> payables() {
        access.requireAnywhere("purchase.read");
        return jdbc.sql("""
                SELECT s.id, s.name,
                  coalesce(sum(b.total) FILTER (WHERE b.status <> 'CANCELLED'), 0) AS billed,
                  coalesce(sum(b.paid)  FILTER (WHERE b.status <> 'CANCELLED'), 0) AS paid,
                  coalesce(sum(b.total - b.paid) FILTER (WHERE b.status <> 'CANCELLED' AND b.due_date < CURRENT_DATE), 0) AS overdue,
                  coalesce((SELECT sum(r.credit_amount) FROM purchase_return r WHERE r.supplier_id = s.id), 0) AS credits
                FROM supplier s LEFT JOIN supplier_bill b ON b.supplier_id = s.id
                WHERE s.entity_id = :e GROUP BY s.id, s.name HAVING coalesce(sum(b.total) FILTER (WHERE b.status <> 'CANCELLED'), 0) <> 0 OR coalesce((SELECT sum(r.credit_amount) FROM purchase_return r WHERE r.supplier_id = s.id), 0) <> 0
                ORDER BY s.name""").param("e", entity.currentEntityId())
                .query((rs, n) -> { BigDecimal billed = rs.getBigDecimal(3), paid = rs.getBigDecimal(4), cr = rs.getBigDecimal(6);
                    return new PayableRow(rs.getObject(1, UUID.class), rs.getString(2), billed, paid, billed.subtract(paid), rs.getBigDecimal(5), cr, billed.subtract(paid).subtract(cr)); }).list();
    }
}
