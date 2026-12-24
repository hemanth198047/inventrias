package com.abhis.retail.sales;

import com.abhis.retail.accounting.AccountingService;
import com.abhis.retail.accounting.AccountingService.Line;
import com.abhis.retail.audit.AuditService;
import com.abhis.retail.common.DocumentNumbers;
import com.abhis.retail.common.EntityContext;
import com.abhis.retail.common.Errors;
import com.abhis.retail.core.money.Money;
import com.abhis.retail.core.security.AccessPolicy;
import com.abhis.retail.core.tax.GstCalculator;
import com.abhis.retail.core.tax.TaxBreakdown;
import com.abhis.retail.identity.AccessService;
import com.abhis.retail.inventory.InventoryEngine;
import com.abhis.retail.inventory.InventoryEngine.Posting;
import com.abhis.retail.inventory.InventoryEngine.Type;
import com.abhis.retail.sales.SalesDtos.*;
import com.abhis.retail.tax.TaxService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.*;

/** Counter sales and returns. Prices are tax-inclusive (MRP-style); a completed sale is immutable and corrected only by a return. */
@Service
public class SaleService {
    private static final Set<String> METHODS = Set.of("CASH", "UPI", "CARD", "CREDIT", "STORE_CREDIT");
    private final JdbcClient jdbc; private final AccessService access; private final AuditService audit; private final EntityContext entity; private final DocumentNumbers numbers;
    private final InventoryEngine engine; private final AccountingService accounting; private final TaxService tax; private final com.abhis.retail.stockops.SerialService serials; private final com.abhis.retail.pricing.PricingService pricing; private final com.abhis.retail.loyalty.LoyaltyService loyalty;
    private final BigDecimal maxCashierDiscountPct; private final boolean roundToRupee; private final int returnWindowDays; private final String upiVpa, upiPayee;

    public SaleService(JdbcClient jdbc, AccessService access, AuditService audit, EntityContext entity, DocumentNumbers numbers, InventoryEngine engine, AccountingService accounting, TaxService tax, com.abhis.retail.stockops.SerialService serials, com.abhis.retail.pricing.PricingService pricing, com.abhis.retail.loyalty.LoyaltyService loyalty,
                       @Value("${retail.pos.max-cashier-discount-pct:10}") BigDecimal maxCashierDiscountPct, @Value("${retail.pos.round-to-rupee:false}") boolean roundToRupee,
                       @Value("${retail.pos.return-window-days:30}") int returnWindowDays, @Value("${retail.pos.upi-vpa:}") String upiVpa, @Value("${retail.pos.upi-payee-name:}") String upiPayee) {
        this.jdbc = jdbc; this.access = access; this.audit = audit; this.entity = entity; this.numbers = numbers; this.engine = engine; this.accounting = accounting; this.tax = tax; this.serials = serials; this.pricing = pricing; this.loyalty = loyalty;
        this.maxCashierDiscountPct = maxCashierDiscountPct; this.roundToRupee = roundToRupee; this.returnWindowDays = returnWindowDays; this.upiVpa = upiVpa; this.upiPayee = upiPayee;
    }

    private record VariantInfo(UUID variantId, String sku, String name, String itemType, String tracking, String lifecycle, BigDecimal mrp, BigDecimal price) {}
    private record Alloc(UUID batchId, BigDecimal qty) {}

    @Transactional
    public SaleOut create(SaleIn in) {
        UUID e = entity.currentEntityId();
        if (in.idempotencyKey() != null) {
            var existing = jdbc.sql("SELECT id FROM sale WHERE idempotency_key = :k").param("k", in.idempotencyKey()).query(UUID.class).optional();
            if (existing.isPresent()) { SaleOut o = get(existing.get()); return new SaleOut(o.id(), o.invoiceNo(), o.soldAt(), o.locationId(), o.customerId(), o.customerName(), o.intraState(), o.taxable(), o.cgst(), o.sgst(), o.igst(), o.cess(), o.discountTotal(), o.roundOff(), o.total(), o.tendered(), o.changeGiven(), o.cashier(), o.lines(), o.payments(), true, o.seller(), o.customerGstin()); }
        }
        var shift = jdbc.sql("SELECT location_id, status, opened_by FROM till_shift WHERE id = :s AND entity_id = :e").param("s", in.shiftId()).param("e", e)
                .query((rs, n) -> new Object[]{rs.getObject(1, UUID.class), rs.getString(2), rs.getObject(3, UUID.class)}).optional().orElseThrow(() -> new Errors.NotFound("Shift not found."));
        UUID loc = (UUID) shift[0];
        access.requireAt("sale.create", loc);
        if (!"OPEN".equals(shift[1])) throw new Errors.Conflict("That till shift is closed. Open a shift to bill.");
        if (!shift[2].equals(access.currentUserId()) && !access.policy().can("till.manage", loc)) throw new AccessDeniedException("not your shift");
        String locState = jdbc.sql("SELECT state_code FROM location WHERE id = :l").param("l", loc).query(String.class).single();
        if (locState == null) throw new Errors.Invalid("Set the state on this location before billing; GST type depends on it.");

        record Cust(UUID id, String name, String gstin, String state, BigDecimal limit) {}
        Cust cust = null;
        if (in.customerId() != null) cust = jdbc.sql("SELECT id, name, gstin, state_code, credit_limit FROM customer WHERE id = :c AND entity_id = :e AND is_active FOR UPDATE").param("c", in.customerId()).param("e", e)
                .query((rs, n) -> new Cust(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getString(4), rs.getBigDecimal(5))).optional().orElseThrow(() -> new Errors.Invalid("Choose an active customer."));
        boolean intra = cust == null || cust.gstin() == null || cust.state() == null || cust.state().equals(locState);

        LocalDate today = LocalDate.now();
        String invoiceNo = numbers.nextForLocation(e, loc, "INV", today);
        BigDecimal taxable = BigDecimal.ZERO, cgst = BigDecimal.ZERO, sgst = BigDecimal.ZERO, igst = BigDecimal.ZERO, cess = BigDecimal.ZERO, gross = BigDecimal.ZERO, discTotal = BigDecimal.ZERO, cogs = BigDecimal.ZERO;
        UUID saleId = UUID.randomUUID();
        // The sale row needs its totals, so lines are computed first and inserted after the header.
        record Out(int no, UUID variant, UUID batch, BigDecimal qty, BigDecimal mrp, BigDecimal price, BigDecimal disc, BigDecimal total, TaxService.Rate rate, TaxBreakdown tb, BigDecimal cost, long ledger, List<UUID> serialIds, Integer warrantyMonths, UUID promotionId) {}
        List<Out> outs = new ArrayList<>(); int lineNo = 1, idx = 0;
        Set<UUID> seen = new HashSet<>();
        for (SaleLineIn l : in.lines()) {
            if (l.quantity().signum() <= 0) throw new Errors.Invalid("Quantity must be greater than zero.");
            VariantInfo v = jdbc.sql("""
                    SELECT v.id, v.sku::text, p.name, p.item_type, p.tracking_mode, p.lifecycle_state, v.standard_mrp, v.standard_selling_price FROM product_variant v JOIN product p ON p.id = v.product_id WHERE v.id = :v AND v.entity_id = :e""")
                    .param("v", l.variantId()).param("e", e).query((rs, n) -> new VariantInfo(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getString(4), rs.getString(5), rs.getString(6), rs.getBigDecimal(7), rs.getBigDecimal(8)))
                    .optional().orElseThrow(() -> new Errors.NotFound("Item not found."));
            if (!seen.add(v.variantId())) throw new Errors.Invalid(v.sku() + " appears twice; combine the quantities into one line.");
            if (!v.lifecycle().equals("ACTIVE")) throw new Errors.Conflict(v.sku() + " is " + v.lifecycle().toLowerCase(Locale.ROOT) + " and cannot be sold.");
            boolean serialItem = v.tracking().equals("SERIAL");
            List<String> serialNos = l.serials() == null ? List.of() : l.serials();
            if (serialItem) {
                if (l.quantity().stripTrailingZeros().scale() > 0 || serialNos.size() != l.quantity().intValueExact())
                    throw new Errors.Invalid(v.sku() + " is serial-tracked: scan exactly one serial number per unit sold.");
            } else if (!serialNos.isEmpty()) throw new Errors.Invalid(v.sku() + " is not serial-tracked; remove the serial numbers.");
            boolean stocked = v.itemType().equals("STOCKED") || v.itemType().equals("CONSUMABLE");
            BigDecimal price = l.unitPrice() != null ? l.unitPrice() : v.price();
            if (price == null) throw new Errors.Invalid(v.sku() + " has no selling price. Set one in the catalogue or enter a price.");
            if (price.signum() < 0 || price.stripTrailingZeros().scale() > 4) throw new Errors.Invalid("Price must be zero or more with at most 4 decimals.");
            if (v.price() != null && price.compareTo(v.price()) != 0) {
                if (price.compareTo(v.price()) < 0) access.requireAt("sale.price_override", loc);
            }
            if (v.mrp() != null && price.compareTo(v.mrp()) > 0) throw new Errors.Invalid("The price for " + v.sku() + " is above its MRP (" + v.mrp().toPlainString() + "); that is not allowed on a sale.");
            BigDecimal lineGross = l.quantity().multiply(price).setScale(2, RoundingMode.HALF_UP);
            BigDecimal disc = BigDecimal.ZERO;
            if (l.discountAmount() != null && l.discountPct() != null) throw new Errors.Invalid("Give a discount amount or a percentage, not both.");
            boolean promoDiscount = false;
            if (l.promotionId() != null) {
                if (l.discountAmount() != null || l.discountPct() != null) throw new Errors.Invalid("A promotion and a manual discount cannot be combined on one line.");
                disc = pricing.discountForSale(l.promotionId(), loc, v.variantId(), l.quantity(), lineGross, today); promoDiscount = true;
            }
            if (l.discountAmount() != null) { if (l.discountAmount().signum() < 0 || l.discountAmount().stripTrailingZeros().scale() > 2) throw new Errors.Invalid("Discount must be zero or more with at most 2 decimals."); disc = l.discountAmount(); }
            if (l.discountPct() != null) { if (l.discountPct().signum() < 0 || l.discountPct().compareTo(BigDecimal.valueOf(100)) > 0) throw new Errors.Invalid("Discount percentage must be between 0 and 100."); disc = lineGross.multiply(l.discountPct()).divide(BigDecimal.valueOf(100), 2, RoundingMode.HALF_UP); }
            if (disc.compareTo(lineGross) > 0) throw new Errors.Invalid("The discount is more than the line value.");
            if (!promoDiscount && lineGross.signum() > 0 && disc.multiply(BigDecimal.valueOf(100)).compareTo(lineGross.multiply(maxCashierDiscountPct)) > 0) access.requireAt("sale.discount_override", loc);
            BigDecimal lineTotal = lineGross.subtract(disc);
            TaxService.Rate rate = tax.rateForVariant(v.variantId(), today);

            List<Alloc> allocs = serialItem ? List.of(new Alloc(null, l.quantity())) : stocked ? allocate(loc, v, l.quantity(), today) : List.of(new Alloc(null, l.quantity()));
            List<BigDecimal> weights = allocs.stream().map(Alloc::qty).toList();
            List<Money> totalSplit = Money.ofExact("INR", lineTotal).allocate(weights), discSplit = Money.ofExact("INR", disc).allocate(weights);
            for (int i = 0; i < allocs.size(); i++) {
                Alloc a = allocs.get(i);
                TaxBreakdown tb = GstCalculator.compute(totalSplit.get(i), rate.gstPct(), rate.cessPct(), intra, true);
                BigDecimal cost = BigDecimal.ZERO; long ledger = 0;
                List<UUID> sIds = List.of(); Integer warranty = null;
                if (serialItem) {
                    var issued = serials.issueForSale(loc, v.variantId(), serialNos, invoiceNo, in.idempotencyKey() == null ? null : in.idempotencyKey() + ":" + idx);
                    sIds = issued.ids(); ledger = issued.ledgerId(); warranty = serials.kindOf(v.variantId()).warrantyMonths();
                    cost = jdbc.sql("SELECT unit_cost FROM stock_ledger WHERE id = :i").param("i", ledger).query(BigDecimal.class).single();
                    cogs = cogs.add(a.qty().multiply(cost));
                } else if (stocked) {
                    var posted = engine.post(new Posting(loc, v.variantId(), a.batchId(), Type.SALE, a.qty().negate(), null, null, "SALE", invoiceNo, null, in.idempotencyKey() == null ? null : in.idempotencyKey() + ":" + idx, access.currentUserId(), null));
                    cost = jdbc.sql("SELECT unit_cost FROM stock_ledger WHERE id = :i").param("i", posted.ledgerId()).query(BigDecimal.class).single(); ledger = posted.ledgerId();
                    cogs = cogs.add(a.qty().multiply(cost));
                }
                idx++;
                outs.add(new Out(lineNo++, v.variantId(), a.batchId(), a.qty(), v.mrp(), price, discSplit.get(i).amount(), totalSplit.get(i).amount(), rate, tb, cost, ledger, sIds, warranty, l.promotionId()));
                taxable = taxable.add(tb.taxable().amount()); cgst = cgst.add(tb.cgst().amount()); sgst = sgst.add(tb.sgst().amount()); igst = igst.add(tb.igst().amount()); cess = cess.add(tb.cess().amount());
                gross = gross.add(totalSplit.get(i).amount()); discTotal = discTotal.add(discSplit.get(i).amount());
            }
        }
        BigDecimal total = roundToRupee ? gross.setScale(0, RoundingMode.HALF_UP).setScale(2) : gross, roundOff = total.subtract(gross);

        // ---- payments ----
        BigDecimal cashTendered = BigDecimal.ZERO, nonCash = BigDecimal.ZERO;
        for (PaymentIn p : in.payments()) {
            if (!METHODS.contains(p.method())) throw new Errors.Invalid("Unknown payment method " + p.method() + ".");
            if (p.amount().signum() <= 0 || p.amount().stripTrailingZeros().scale() > 2) throw new Errors.Invalid("Each payment must be positive with at most 2 decimals.");
            if ((p.method().equals("UPI") || p.method().equals("CARD")) && (p.reference() == null || p.reference().trim().length() < 4))
                throw new Errors.Invalid("Enter the " + (p.method().equals("UPI") ? "UPI transaction reference (UTR)" : "card approval code") + " after confirming the payment actually arrived.");
            if (p.method().equals("CASH")) cashTendered = cashTendered.add(p.amount()); else nonCash = nonCash.add(p.amount());
        }
        if (nonCash.compareTo(total) > 0) throw new Errors.Invalid("Non-cash payments (" + nonCash.toPlainString() + ") are more than the bill total (" + total.toPlainString() + ").");
        BigDecimal cashDue = total.subtract(nonCash);
        if (cashTendered.compareTo(cashDue) < 0) throw new Errors.Invalid("Payments are short by " + cashDue.subtract(cashTendered).toPlainString() + ".");
        BigDecimal change = cashTendered.subtract(cashDue);
        BigDecimal credit = sumOf(in.payments(), "CREDIT"), store = sumOf(in.payments(), "STORE_CREDIT");
        if (credit.signum() > 0) {
            if (cust == null) throw new Errors.Invalid("Choose a customer to sell on credit.");
            BigDecimal dues = jdbc.sql("SELECT coalesce(sum(jl.debit - jl.credit),0) FROM journal_line jl JOIN account a ON a.id = jl.account_id WHERE jl.party_type='CUSTOMER' AND jl.party_id = :c AND a.code='1100'").param("c", cust.id()).query(BigDecimal.class).single();
            if (dues.add(credit).compareTo(cust.limit()) > 0) throw new Errors.Conflict("That would take " + cust.name() + " over the credit limit of " + cust.limit().toPlainString() + " (current dues " + dues.toPlainString() + ").");
        }
        if (store.signum() > 0) {
            if (cust == null) throw new Errors.Invalid("Choose a customer to use store credit.");
            BigDecimal bal = jdbc.sql("SELECT coalesce(sum(jl.credit - jl.debit),0) FROM journal_line jl JOIN account a ON a.id = jl.account_id WHERE jl.party_type='CUSTOMER' AND jl.party_id = :c AND a.code='2200'").param("c", cust.id()).query(BigDecimal.class).single();
            if (bal.compareTo(store) < 0) throw new Errors.Conflict("The customer's store credit is only " + bal.toPlainString() + ".");
        }

        jdbc.sql("""
                INSERT INTO sale(id, entity_id, location_id, shift_id, invoice_no, customer_id, intra_state, taxable, cgst, sgst, igst, cess, discount_total, round_off, total, tendered, change_given, cashier_id, idempotency_key, notes)
                VALUES (:id,:e,:l,:s,:n,:c,:i,:t,:cg,:sg,:ig,:ce,:d,:r,:tot,:te,:ch,:u,:k,:no)""")
                .param("id", saleId).param("e", e).param("l", loc).param("s", in.shiftId()).param("n", invoiceNo).param("c", cust == null ? null : cust.id()).param("i", intra).param("t", taxable).param("cg", cgst).param("sg", sgst)
                .param("ig", igst).param("ce", cess).param("d", discTotal).param("r", roundOff).param("tot", total).param("te", cashTendered).param("ch", change).param("u", access.currentUserId()).param("k", in.idempotencyKey()).param("no", in.notes() == null ? "" : in.notes()).update();
        for (Out o : outs) {
            UUID lineId = jdbc.sql("""
                    INSERT INTO sale_line(sale_id, line_no, variant_id, batch_id, quantity, unit_mrp, unit_price, discount, line_total, gst_rate_pct, cess_rate_pct, taxable, cgst, sgst, igst, cess, unit_cost, ledger_id, promotion_id, hsn_sac)
                    VALUES (:s,:n,:v,:b,:q,:m,:p,:d,:lt,:g,:c,:t,:cg,:sg,:ig,:ce,:uc,:l,:pr, (SELECT p.hsn_sac FROM product_variant pv JOIN product p ON p.id = pv.product_id WHERE pv.id = :v)) RETURNING id""")
                    .param("s", saleId).param("n", o.no()).param("v", o.variant()).param("b", o.batch()).param("q", o.qty()).param("m", o.mrp()).param("p", o.price()).param("d", o.disc()).param("lt", o.total()).param("g", o.rate().gstPct()).param("c", o.rate().cessPct())
                    .param("t", o.tb().taxable().amount()).param("cg", o.tb().cgst().amount()).param("sg", o.tb().sgst().amount()).param("ig", o.tb().igst().amount()).param("ce", o.tb().cess().amount()).param("uc", o.cost()).param("l", o.ledger() == 0 ? null : o.ledger()).param("pr", o.promotionId()).query(UUID.class).single();
            if (!o.serialIds().isEmpty()) serials.markSold(o.serialIds(), lineId, o.warrantyMonths());
        }
        List<Line> jl = new ArrayList<>();
        if (cashDue.signum() > 0) { jdbc.sql("INSERT INTO sale_payment(sale_id, method, amount) VALUES (:s,'CASH',:a)").param("s", saleId).param("a", cashDue).update(); jl.add(Line.dr(AccountingService.CASH, cashDue)); }
        for (PaymentIn p : in.payments()) {
            if (p.method().equals("CASH")) continue;
            boolean manual = p.method().equals("UPI") || p.method().equals("CARD");
            jdbc.sql("INSERT INTO sale_payment(sale_id, method, amount, reference, verification) VALUES (:s,:m,:a,:r,:v)").param("s", saleId).param("m", p.method()).param("a", p.amount()).param("r", p.reference() == null ? null : p.reference().trim()).param("v", manual ? "MANUAL_CONFIRMED_BY_CASHIER" : "NONE").update();
            switch (p.method()) {
                case "UPI" -> jl.add(Line.dr(AccountingService.UPI, p.amount()));
                case "CARD" -> jl.add(Line.dr(AccountingService.CARD, p.amount()));
                case "CREDIT" -> jl.add(Line.dr(AccountingService.RECEIVABLE, p.amount()).party("CUSTOMER", cust.id()));
                default -> jl.add(Line.dr(AccountingService.STORE_CREDIT, p.amount()).party("CUSTOMER", cust.id()));
            }
        }
        jl.add(Line.cr(AccountingService.SALES, taxable));
        jl.add(Line.cr(AccountingService.OUTPUT_GST, cgst.add(sgst).add(igst).add(cess)));
        if (roundOff.signum() > 0) jl.add(Line.cr(AccountingService.ROUND_OFF, roundOff)); else if (roundOff.signum() < 0) jl.add(Line.dr(AccountingService.ROUND_OFF, roundOff.negate()));
        accounting.post(new AccountingService.Entry(today, loc, "SALE", saleId.toString(), "Sale " + invoiceNo, jl));
        BigDecimal cogsR = cogs.setScale(2, RoundingMode.HALF_UP);
        accounting.post(new AccountingService.Entry(today, loc, "SALE", saleId.toString(), "Cost of sale " + invoiceNo, List.of(Line.dr(AccountingService.COGS, cogsR), Line.cr(AccountingService.INVENTORY, cogsR))));
        loyalty.earnForSale(saleId, cust == null ? null : cust.id());
        audit.record("SALE_COMPLETED", "sale", saleId.toString(), loc, Map.of("invoice", invoiceNo, "total", total.toPlainString(), "lines", outs.size()));
        return get(saleId);
    }

    private static BigDecimal sumOf(List<PaymentIn> ps, String m) { return ps.stream().filter(p -> p.method().equals(m)).map(PaymentIn::amount).reduce(BigDecimal.ZERO, BigDecimal::add); }

    /** First-expiry-first-out across non-expired batches with available stock. Non-batch items draw from the single balance. */
    private List<Alloc> allocate(UUID loc, VariantInfo v, BigDecimal qty, LocalDate today) {
        if (!v.tracking().equals("BATCH")) return List.of(new Alloc(null, qty));
        var rows = jdbc.sql("""
                SELECT b.batch_id, b.on_hand - b.reserved AS avail FROM stock_balance b JOIN batch bt ON bt.id = b.batch_id
                WHERE b.location_id = :l AND b.variant_id = :v AND b.on_hand - b.reserved > 0 AND (bt.expiry_date IS NULL OR bt.expiry_date >= :d)
                ORDER BY bt.expiry_date NULLS LAST, bt.created_at, bt.id""").param("l", loc).param("v", v.variantId()).param("d", today)
                .query((rs, n) -> new Alloc(rs.getObject(1, UUID.class), rs.getBigDecimal(2))).list();
        List<Alloc> out = new ArrayList<>(); BigDecimal left = qty;
        for (Alloc a : rows) { if (left.signum() == 0) break; BigDecimal take = a.qty().min(left); out.add(new Alloc(a.batchId(), take)); left = left.subtract(take); }
        if (left.signum() > 0) throw new Errors.Conflict("Not enough unexpired stock of " + v.sku() + " (" + qty.subtract(left).stripTrailingZeros().toPlainString() + " available, " + qty.stripTrailingZeros().toPlainString() + " needed).");
        return out;
    }

    // ---------------- returns ----------------
    @Transactional
    public ReturnOut takeReturn(ReturnIn in) {
        UUID e = entity.currentEntityId();
        var s = jdbc.sql("SELECT location_id, sold_at, customer_id, intra_state, invoice_no FROM sale WHERE id = :i AND entity_id = :e").param("i", in.saleId()).param("e", e)
                .query((rs, n) -> new Object[]{rs.getObject(1, UUID.class), rs.getTimestamp(2).toInstant(), rs.getObject(3, UUID.class), rs.getBoolean(4), rs.getString(5)}).optional().orElseThrow(() -> new Errors.NotFound("Sale not found."));
        UUID loc = (UUID) s[0]; UUID customerId = (UUID) s[2]; boolean intra = (Boolean) s[3];
        access.requireAt("sale.return", loc);
        if (ChronoUnit.DAYS.between((Instant) s[1], Instant.now()) > returnWindowDays) access.requireAt("sale.return_override", loc);
        String method = in.refundMethod();
        if (!Set.of("CASH", "UPI", "STORE_CREDIT", "REDUCE_DUES").contains(method)) throw new Errors.Invalid("Unknown refund method.");
        if ((method.equals("STORE_CREDIT") || method.equals("REDUCE_DUES")) && customerId == null) throw new Errors.Invalid("That refund method needs the sale to have a customer.");
        if (method.equals("UPI") && (in.refundReference() == null || in.refundReference().trim().length() < 4)) throw new Errors.Invalid("Enter the UPI reference of the refund you sent.");
        UUID shiftId = null;
        if (method.equals("CASH")) {
            if (in.shiftId() == null) throw new Errors.Invalid("Cash refunds are paid from an open till shift.");
            var sh = jdbc.sql("SELECT location_id, status, opened_by FROM till_shift WHERE id = :s AND entity_id = :e FOR UPDATE").param("s", in.shiftId()).param("e", e).query((rs, n) -> new Object[]{rs.getObject(1, UUID.class), rs.getString(2), rs.getObject(3, UUID.class)}).optional().orElseThrow(() -> new Errors.NotFound("Shift not found."));
            if (!sh[0].equals(loc) || !"OPEN".equals(sh[1])) throw new Errors.Conflict("That shift is closed or belongs to another location.");
            if (!sh[2].equals(access.currentUserId()) && !access.policy().can("till.manage", loc)) throw new AccessDeniedException("not your shift");
            shiftId = in.shiftId();
        }
        String cnNo = numbers.nextForLocation(e, loc, "CN", LocalDate.now());
        UUID retId = jdbc.sql("INSERT INTO sale_return(entity_id, location_id, sale_id, shift_id, credit_note_no, reason, refund_method, refund_reference, total, created_by) VALUES (:e,:l,:s,:sh,:n,:r,:m,:ref,0.01,:u) RETURNING id")
                .param("e", e).param("l", loc).param("s", in.saleId()).param("sh", shiftId).param("n", cnNo).param("r", in.reason().trim()).param("m", method).param("ref", in.refundReference()).param("u", access.currentUserId()).query(UUID.class).single();
        BigDecimal total = BigDecimal.ZERO, taxableT = BigDecimal.ZERO, taxT = BigDecimal.ZERO, restockCost = BigDecimal.ZERO; Set<UUID> seen = new HashSet<>();
        for (ReturnLineIn l : in.lines()) {
            if (!seen.add(l.saleLineId())) throw new Errors.Invalid("A line appears twice in the return.");
            if (!(l.disposition().equals("RESTOCK") || l.disposition().equals("DAMAGED"))) throw new Errors.Invalid("Disposition must be RESTOCK or DAMAGED.");
            var sl = jdbc.sql("SELECT * FROM sale_line WHERE id = :i AND sale_id = :s FOR UPDATE").param("i", l.saleLineId()).param("s", in.saleId()).query((rs, n) -> new Object[]{
                    rs.getObject("variant_id", UUID.class), rs.getObject("batch_id", UUID.class), rs.getBigDecimal("quantity"), rs.getBigDecimal("returned_qty"), rs.getBigDecimal("line_total"), rs.getBigDecimal("ret_total"),
                    rs.getBigDecimal("gst_rate_pct"), rs.getBigDecimal("cess_rate_pct"), rs.getBigDecimal("taxable"), rs.getBigDecimal("cgst"), rs.getBigDecimal("sgst"), rs.getBigDecimal("igst"), rs.getBigDecimal("cess"),
                    rs.getBigDecimal("ret_taxable"), rs.getBigDecimal("ret_cgst"), rs.getBigDecimal("ret_sgst"), rs.getBigDecimal("ret_igst"), rs.getBigDecimal("ret_cess"), rs.getBigDecimal("unit_cost")}).optional()
                    .orElseThrow(() -> new Errors.NotFound("That line is not on this sale."));
            BigDecimal sold = (BigDecimal) sl[2], already = (BigDecimal) sl[3], lt = (BigDecimal) sl[4], retTotal = (BigDecimal) sl[5];
            if (l.quantity().signum() <= 0) throw new Errors.Invalid("Return quantity must be greater than zero.");
            if (l.quantity().compareTo(sold.subtract(already)) > 0) throw new Errors.Conflict("Only " + sold.subtract(already).stripTrailingZeros().toPlainString() + " of that line can still be returned.");
            boolean last = l.quantity().compareTo(sold.subtract(already)) == 0;
            BigDecimal refund, rTax, rCg, rSg, rIg, rCe;
            if (last) {
                refund = lt.subtract(retTotal); rCg = ((BigDecimal) sl[9]).subtract((BigDecimal) sl[14]); rSg = ((BigDecimal) sl[10]).subtract((BigDecimal) sl[15]); rIg = ((BigDecimal) sl[11]).subtract((BigDecimal) sl[16]); rCe = ((BigDecimal) sl[12]).subtract((BigDecimal) sl[17]);
                rTax = ((BigDecimal) sl[8]).subtract((BigDecimal) sl[13]);
            } else {
                refund = lt.multiply(l.quantity()).divide(sold, 2, RoundingMode.HALF_UP);
                TaxBreakdown tb = GstCalculator.compute(Money.ofExact("INR", refund), (BigDecimal) sl[6], (BigDecimal) sl[7], intra, true);
                rTax = tb.taxable().amount(); rCg = tb.cgst().amount(); rSg = tb.sgst().amount(); rIg = tb.igst().amount(); rCe = tb.cess().amount();
            }
            long ledger = 0;
            if (serials.isSerial((UUID) sl[0])) {
                List<String> sn = l.serials() == null ? List.of() : l.serials();
                if (l.quantity().stripTrailingZeros().scale() > 0 || sn.size() != l.quantity().intValueExact()) throw new Errors.Invalid("Scan the serial number of each unit being returned.");
                boolean restock = l.disposition().equals("RESTOCK");
                ledger = serials.returnUnits(loc, l.saleLineId(), (UUID) sl[0], sn, restock, cnNo, (BigDecimal) sl[18]);
                if (restock) restockCost = restockCost.add(l.quantity().multiply((BigDecimal) sl[18]));
            } else if (l.disposition().equals("RESTOCK") && isStocked((UUID) sl[0])) {
                var posted = engine.post(new Posting(loc, (UUID) sl[0], (UUID) sl[1], Type.SALE_RETURN, l.quantity(), (BigDecimal) sl[18], null, "SALE_RETURN", cnNo, null, null, access.currentUserId(), null));
                ledger = posted.ledgerId(); restockCost = restockCost.add(l.quantity().multiply((BigDecimal) sl[18]));
            }
            jdbc.sql("UPDATE sale_line SET returned_qty = returned_qty + :q, ret_total = ret_total + :t, ret_taxable = ret_taxable + :tx, ret_cgst = ret_cgst + :cg, ret_sgst = ret_sgst + :sg, ret_igst = ret_igst + :ig, ret_cess = ret_cess + :ce WHERE id = :id")
                    .param("q", l.quantity()).param("t", refund).param("tx", rTax).param("cg", rCg).param("sg", rSg).param("ig", rIg).param("ce", rCe).param("id", l.saleLineId()).update();
            jdbc.sql("INSERT INTO sale_return_line(return_id, sale_line_id, quantity, disposition, total, ledger_id) VALUES (:r,:l,:q,:d,:t,:g)").param("r", retId).param("l", l.saleLineId()).param("q", l.quantity()).param("d", l.disposition()).param("t", refund).param("g", ledger == 0 ? null : ledger).update();
            total = total.add(refund); taxableT = taxableT.add(rTax); taxT = taxT.add(rCg).add(rSg).add(rIg).add(rCe);
        }
        if (total.signum() <= 0) throw new Errors.Invalid("Nothing to refund.");
        if (method.equals("REDUCE_DUES")) {
            BigDecimal dues = jdbc.sql("SELECT coalesce(sum(jl.debit - jl.credit),0) FROM journal_line jl JOIN account a ON a.id = jl.account_id WHERE jl.party_type='CUSTOMER' AND jl.party_id = :c AND a.code='1100'").param("c", customerId).query(BigDecimal.class).single();
            if (dues.compareTo(total) < 0) throw new Errors.Conflict("The customer owes only " + dues.toPlainString() + "; refund the rest as cash or store credit.");
        }
        jdbc.sql("UPDATE sale_return SET total = :t WHERE id = :id").param("t", total).param("id", retId).update();
        List<Line> jl = new ArrayList<>();
        jl.add(Line.dr(AccountingService.SALES_RETURNS, taxableT));
        jl.add(Line.dr(AccountingService.OUTPUT_GST, taxT));
        switch (method) {
            case "CASH" -> jl.add(Line.cr(AccountingService.CASH, total));
            case "UPI" -> jl.add(Line.cr(AccountingService.BANK, total));
            case "STORE_CREDIT" -> jl.add(Line.cr(AccountingService.STORE_CREDIT, total).party("CUSTOMER", customerId));
            default -> jl.add(Line.cr(AccountingService.RECEIVABLE, total).party("CUSTOMER", customerId));
        }
        accounting.post(new AccountingService.Entry(LocalDate.now(), loc, "SALE_RETURN", retId.toString(), "Return " + cnNo + " against " + s[4], jl));
        BigDecimal rc = restockCost.setScale(2, RoundingMode.HALF_UP);
        accounting.post(new AccountingService.Entry(LocalDate.now(), loc, "SALE_RETURN", retId.toString(), "Stock back for " + cnNo, List.of(Line.dr(AccountingService.INVENTORY, rc), Line.cr(AccountingService.COGS, rc))));
        loyalty.reverseForReturn(in.saleId(), customerId, total, cnNo);
        audit.record("SALE_RETURN", "sale_return", retId.toString(), loc, Map.of("creditNote", cnNo, "total", total.toPlainString(), "method", method));
        return new ReturnOut(retId, cnNo, total, method);
    }

    private boolean isStocked(UUID variantId) { return jdbc.sql("SELECT p.item_type IN ('STOCKED','CONSUMABLE') FROM product_variant v JOIN product p ON p.id = v.product_id WHERE v.id = :v").param("v", variantId).query(Boolean.class).single(); }

    @Transactional
    public ReceiptOut receipt(ReceiptIn in) {
        UUID e = entity.currentEntityId();
        access.requireAt("sale.create", in.locationId());
        if (!Set.of("CASH", "UPI", "CARD").contains(in.method())) throw new Errors.Invalid("Unknown payment method.");
        if (in.amount().signum() <= 0 || in.amount().stripTrailingZeros().scale() > 2) throw new Errors.Invalid("Amount must be positive with at most 2 decimals.");
        if (!in.method().equals("CASH") && (in.reference() == null || in.reference().trim().length() < 4)) throw new Errors.Invalid("Enter the payment reference after confirming the money arrived.");
        jdbc.sql("SELECT id FROM customer WHERE id = :c AND entity_id = :e FOR UPDATE").param("c", in.customerId()).param("e", e).query(UUID.class).optional().orElseThrow(() -> new Errors.NotFound("Customer not found."));
        BigDecimal dues = jdbc.sql("SELECT coalesce(sum(jl.debit - jl.credit),0) FROM journal_line jl JOIN account a ON a.id = jl.account_id WHERE jl.party_type='CUSTOMER' AND jl.party_id = :c AND a.code='1100'").param("c", in.customerId()).query(BigDecimal.class).single();
        if (in.amount().compareTo(dues) > 0) throw new Errors.Conflict("The customer owes only " + dues.toPlainString() + ".");
        if (in.method().equals("CASH")) {
            if (in.shiftId() == null) throw new Errors.Invalid("Cash is received into an open till shift.");
            var sh = jdbc.sql("SELECT location_id, status, opened_by FROM till_shift WHERE id = :s AND entity_id = :e").param("s", in.shiftId()).param("e", e).query((rs, n) -> new Object[]{rs.getObject(1, UUID.class), rs.getString(2), rs.getObject(3, UUID.class)}).optional().orElseThrow(() -> new Errors.NotFound("Shift not found."));
            if (!sh[0].equals(in.locationId()) || !"OPEN".equals(sh[1])) throw new Errors.Conflict("That shift is closed or belongs to another location.");
            if (!sh[2].equals(access.currentUserId()) && !access.policy().can("till.manage", in.locationId())) throw new AccessDeniedException("not your shift");
        }
        String no = numbers.next(e, "RCT", LocalDate.now());
        UUID id = jdbc.sql("INSERT INTO customer_receipt(entity_id, customer_id, location_id, shift_id, receipt_no, amount, method, reference, created_by) VALUES (:e,:c,:l,:s,:n,:a,:m,:r,:u) RETURNING id")
                .param("e", e).param("c", in.customerId()).param("l", in.locationId()).param("s", in.method().equals("CASH") ? in.shiftId() : null).param("n", no).param("a", in.amount()).param("m", in.method()).param("r", in.reference()).param("u", access.currentUserId()).query(UUID.class).single();
        String acct = in.method().equals("CASH") ? AccountingService.CASH : in.method().equals("UPI") ? AccountingService.UPI : AccountingService.CARD;
        accounting.post(new AccountingService.Entry(LocalDate.now(), in.locationId(), "CUSTOMER_RECEIPT", id.toString(), "Receipt " + no, List.of(Line.dr(acct, in.amount()), Line.cr(AccountingService.RECEIVABLE, in.amount()).party("CUSTOMER", in.customerId()))));
        audit.record("CUSTOMER_RECEIPT", "customer_receipt", id.toString(), in.locationId(), Map.of("amount", in.amount().toPlainString(), "method", in.method()));
        return new ReceiptOut(id, no, in.amount());
    }

    /** UPI payment link for a QR. It only carries the request: displaying it confirms nothing. The cashier confirms receipt and enters the reference. */
    public UpiPayload upiPayload(BigDecimal amount, String note) {
        if (upiVpa == null || upiVpa.isBlank()) throw new Errors.Conflict("No UPI ID is configured (retail.pos.upi-vpa). Ask the owner to set it.");
        if (amount == null || amount.signum() <= 0 || amount.stripTrailingZeros().scale() > 2) throw new Errors.Invalid("Amount must be positive with at most 2 decimals.");
        String p = "upi://pay?pa=" + URLEncoder.encode(upiVpa, StandardCharsets.UTF_8) + "&pn=" + URLEncoder.encode(upiPayee == null || upiPayee.isBlank() ? "Shop" : upiPayee, StandardCharsets.UTF_8)
                + "&am=" + amount.setScale(2, RoundingMode.UNNECESSARY).toPlainString() + "&cu=INR" + (note == null || note.isBlank() ? "" : "&tn=" + URLEncoder.encode(note.trim(), StandardCharsets.UTF_8));
        return new UpiPayload(p, "Showing this code does not mean the customer has paid. Confirm the credit in your bank/UPI app, then enter its reference.");
    }

    // ---------------- reads ----------------
    public SaleOut get(UUID id) {
        var o = jdbc.sql("SELECT s.location_id, s.invoice_no, s.sold_at, s.customer_id, c.name AS cname, s.intra_state, s.taxable, s.cgst, s.sgst, s.igst, s.cess, s.discount_total, s.round_off, s.total, s.tendered, s.change_given, u.username::text AS uname FROM sale s LEFT JOIN customer c ON c.id = s.customer_id JOIN app_user u ON u.id = s.cashier_id WHERE s.id = :i AND s.entity_id = :e")
                .param("i", id).param("e", entity.currentEntityId()).query((rs, n) -> new Object[]{rs.getObject(1, UUID.class), rs.getString(2), rs.getTimestamp(3).toInstant(), rs.getObject(4, UUID.class), rs.getString(5), rs.getBoolean(6), rs.getBigDecimal(7), rs.getBigDecimal(8), rs.getBigDecimal(9),
                        rs.getBigDecimal(10), rs.getBigDecimal(11), rs.getBigDecimal(12), rs.getBigDecimal(13), rs.getBigDecimal(14), rs.getBigDecimal(15), rs.getBigDecimal(16), rs.getString(17)}).optional().orElseThrow(() -> new Errors.NotFound("Sale not found."));
        access.requireAt("sale.read", (UUID) o[0]);
        var lines = jdbc.sql("SELECT l.id, l.line_no, l.variant_id, v.sku::text, p.name, l.batch_id, b.batch_no, l.quantity, l.unit_mrp, l.unit_price, l.discount, l.line_total, l.gst_rate_pct, l.taxable, l.returned_qty, l.hsn_sac FROM sale_line l JOIN product_variant v ON v.id = l.variant_id JOIN product p ON p.id = v.product_id LEFT JOIN batch b ON b.id = l.batch_id WHERE l.sale_id = :i ORDER BY l.line_no")
                .param("i", id).query((rs, n) -> new SaleLineOut(rs.getObject(1, UUID.class), rs.getInt(2), rs.getObject(3, UUID.class), rs.getString(4), rs.getString(5), rs.getObject(6, UUID.class), rs.getString(7), rs.getBigDecimal(8), rs.getBigDecimal(9), rs.getBigDecimal(10), rs.getBigDecimal(11), rs.getBigDecimal(12), rs.getBigDecimal(13), rs.getBigDecimal(14), rs.getBigDecimal(15), rs.getString(16))).list();
        var pays = jdbc.sql("SELECT method, amount, reference, verification FROM sale_payment WHERE sale_id = :i ORDER BY method").param("i", id).query((rs, n) -> new SalePaymentOut(rs.getString(1), rs.getBigDecimal(2), rs.getString(3), rs.getString(4))).list();
        return new SaleOut(id, (String) o[1], (Instant) o[2], (UUID) o[0], (UUID) o[3], (String) o[4], (Boolean) o[5], (BigDecimal) o[6], (BigDecimal) o[7], (BigDecimal) o[8], (BigDecimal) o[9], (BigDecimal) o[10], (BigDecimal) o[11], (BigDecimal) o[12], (BigDecimal) o[13], (BigDecimal) o[14], (BigDecimal) o[15], (String) o[16], lines, pays, false, seller((UUID) o[0]), o[3] == null ? null : jdbc.sql("SELECT gstin FROM customer WHERE id = :c").param("c", o[3]).query((rs, n) -> new String[]{rs.getString(1)}).optional().map(a -> a[0]).orElse(null));
    }

    private Seller seller(UUID locationId) {
        return jdbc.sql("SELECT coalesce(l.gstin, e.gstin), coalesce(nullif(e.legal_name, ''), e.name), concat_ws(', ', nullif(l.address_line1, ''), nullif(l.address_line2, ''), nullif(l.city, ''), nullif(l.postal_code, '')), coalesce(l.state_code, e.state_code), l.name FROM location l JOIN org_entity e ON e.id = l.entity_id WHERE l.id = :l")
                .param("l", locationId).query((rs, n) -> new Seller(rs.getString(2), rs.getString(1), rs.getString(3), rs.getString(4), rs.getString(5))).optional().orElse(null);
    }

    static String statusOf(BigDecimal total, BigDecimal returned, BigDecimal onCredit) {
        if (returned.signum() > 0 && returned.compareTo(total) >= 0) return "RETURNED";
        if (returned.signum() > 0) return "PART_RETURNED";
        return onCredit.signum() > 0 ? "ON_CREDIT" : "PAID";
    }

    /** The invoice as the invoice screen prints it: recipient, credit notes with proportional tax, and credit left open. */
    public InvoiceDocument document(UUID id) {
        SaleOut sale = get(id);   // checks sale.read at the sale's location
        Recipient to = sale.customerId() == null ? null : jdbc.sql("SELECT name, phone, gstin, state_code, address FROM customer WHERE id = :c AND entity_id = :e").param("c", sale.customerId()).param("e", entity.currentEntityId())
                .query((rs, n) -> new Recipient(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4), rs.getString(5))).optional().orElse(null);
        List<CreditNoteOut> notes = new ArrayList<>();
        var heads = jdbc.sql("SELECT id, credit_note_no, returned_at, reason, refund_method, total FROM sale_return WHERE sale_id = :s ORDER BY returned_at, id").param("s", id)
                .query((rs, n) -> new Object[]{rs.getObject(1, UUID.class), rs.getString(2), rs.getTimestamp(3).toInstant(), rs.getString(4), rs.getString(5), rs.getBigDecimal(6)}).list();
        BigDecimal returned = BigDecimal.ZERO;
        for (Object[] h : heads) {
            var lines = jdbc.sql("SELECT v.sku::text, p.name, sl.hsn_sac, sl.gst_rate_pct, rl.quantity, rl.total, sl.taxable, sl.line_total FROM sale_return_line rl JOIN sale_line sl ON sl.id = rl.sale_line_id JOIN product_variant v ON v.id = sl.variant_id JOIN product p ON p.id = v.product_id WHERE rl.return_id = :r ORDER BY sl.line_no")
                    .param("r", h[0]).query((rs, n) -> {
                        BigDecimal tot = rs.getBigDecimal(6), lineTaxable = rs.getBigDecimal(7), lineTotal = rs.getBigDecimal(8);
                        BigDecimal taxable = lineTotal.signum() == 0 ? BigDecimal.ZERO : tot.multiply(lineTaxable).divide(lineTotal, 2, RoundingMode.HALF_UP);
                        return new CreditNoteLine(rs.getString(1), rs.getString(2), rs.getString(3), rs.getBigDecimal(4), rs.getBigDecimal(5), taxable, tot.subtract(taxable), tot); }).list();
            BigDecimal tot = (BigDecimal) h[5], tx = lines.stream().map(CreditNoteLine::taxable).reduce(BigDecimal.ZERO, BigDecimal::add);
            notes.add(new CreditNoteOut((UUID) h[0], (String) h[1], (Instant) h[2], (String) h[3], (String) h[4], tx, tot.subtract(tx), tot, lines));
            returned = returned.add(tot);
        }
        BigDecimal onCredit = sale.payments().stream().filter(p -> "CREDIT".equals(p.method())).map(SalePaymentOut::amount).reduce(BigDecimal.ZERO, BigDecimal::add);
        return new InvoiceDocument(sale, to, notes, onCredit, returned, statusOf(sale.total(), returned, onCredit));
    }

    public Page<SaleSummary> list(String q, UUID customerId, LocalDate from, LocalDate to, int limit, int offset) {
        AccessPolicy.Scope scope = access.policy().scopeFor("sale.read");
        if (scope.isEmpty()) throw new AccessDeniedException("missing sale.read");
        int lim = Math.max(1, Math.min(limit, 100)), off = Math.max(0, offset);
        StringBuilder w = new StringBuilder(" WHERE s.entity_id = :e"); Map<String, Object> m = new HashMap<>(); m.put("e", entity.currentEntityId());
        if (!scope.allLocations()) { w.append(" AND s.location_id IN (:locs)"); m.put("locs", scope.locations()); }
        if (q != null && !q.isBlank()) { w.append(" AND (s.invoice_no ILIKE :q ESCAPE '\\' OR c.name ILIKE :q ESCAPE '\\' OR c.phone ILIKE :q ESCAPE '\\')"); m.put("q", "%" + q.trim().replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%"); }
        if (customerId != null) { w.append(" AND s.customer_id = :c"); m.put("c", customerId); }
        if (from != null) { w.append(" AND s.sold_at >= :f"); m.put("f", java.sql.Timestamp.valueOf(from.atStartOfDay())); }
        if (to != null) { w.append(" AND s.sold_at < :t"); m.put("t", java.sql.Timestamp.valueOf(to.plusDays(1).atStartOfDay())); }
        long total = jdbc.sql("SELECT count(*) FROM sale s LEFT JOIN customer c ON c.id = s.customer_id" + w).params(m).query(Long.class).single();
        m.put("lim", lim); m.put("off", off);
        var items = jdbc.sql("SELECT s.id, s.invoice_no, s.sold_at, c.name, s.total, u.username::text, l.name, c.phone, "
                + "coalesce((SELECT sum(r.total) FROM sale_return r WHERE r.sale_id = s.id), 0), coalesce((SELECT sum(p.amount) FROM sale_payment p WHERE p.sale_id = s.id AND p.method = 'CREDIT'), 0) "
                + "FROM sale s LEFT JOIN customer c ON c.id = s.customer_id JOIN app_user u ON u.id = s.cashier_id JOIN location l ON l.id = s.location_id" + w + " ORDER BY s.sold_at DESC, s.id LIMIT :lim OFFSET :off")
                .params(m).query((rs, n) -> { BigDecimal tot = rs.getBigDecimal(5), ret = rs.getBigDecimal(9), cr = rs.getBigDecimal(10);
                    return new SaleSummary(rs.getObject(1, UUID.class), rs.getString(2), rs.getTimestamp(3).toInstant(), rs.getString(4), tot, rs.getString(6), rs.getString(7), rs.getString(8), ret, cr, statusOf(tot, ret, cr)); }).list();
        return new Page<>(items, total, lim, off);
    }

    public UUID idByInvoice(String invoiceNo) {
        return jdbc.sql("SELECT id FROM sale WHERE entity_id = :e AND invoice_no = :n").param("e", entity.currentEntityId()).param("n", invoiceNo.trim()).query(UUID.class).optional().orElseThrow(() -> new Errors.NotFound("No sale with that invoice number."));
    }
}
