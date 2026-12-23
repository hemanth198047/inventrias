package com.abhis.retail.loyalty;

import com.abhis.retail.accounting.AccountingService;
import com.abhis.retail.accounting.AccountingService.Line;
import com.abhis.retail.audit.AuditService;
import com.abhis.retail.common.EntityContext;
import com.abhis.retail.common.Errors;
import com.abhis.retail.identity.AccessService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.LocalDate;
import java.util.*;

/**
 * Points are earned on what a customer actually paid (store credit used is excluded), reversed pro rata on returns, and redeemed into store credit.
 * Redemption cost is booked when redeemed (Dr Loyalty rewards, Cr Store credit), not when points are earned.
 */
@Service
public class LoyaltyService {
    public record Entry(long id, String kind, int points, UUID saleId, String note, Instant at) {}
    public record Account(UUID customerId, long balance, BigDecimal rupeeValue, List<Entry> history) {}
    public record RedeemIn(UUID customerId, int points) {}
    public record AdjustIn(UUID customerId, int points, String reason) {}
    public record RedeemOut(int pointsRedeemed, BigDecimal storeCreditAdded, long balance) {}

    private final JdbcClient jdbc; private final EntityContext entity; private final AccessService access; private final AuditService audit; private final AccountingService accounting;
    private final boolean enabled; private final BigDecimal pointsPer100, rupeesPerPoint; private final int minRedeem;
    public LoyaltyService(JdbcClient jdbc, EntityContext entity, AccessService access, AuditService audit, AccountingService accounting,
                          @Value("${retail.loyalty.enabled:true}") boolean enabled, @Value("${retail.loyalty.points-per-100-rupees:1}") BigDecimal pointsPer100,
                          @Value("${retail.loyalty.rupees-per-point:1}") BigDecimal rupeesPerPoint, @Value("${retail.loyalty.min-redeem-points:50}") int minRedeem) {
        this.jdbc = jdbc; this.entity = entity; this.access = access; this.audit = audit; this.accounting = accounting; this.enabled = enabled; this.pointsPer100 = pointsPer100; this.rupeesPerPoint = rupeesPerPoint; this.minRedeem = minRedeem;
    }

    /** Called inside the sale's transaction. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void earnForSale(UUID saleId, UUID customerId) {
        if (!enabled || customerId == null) return;
        BigDecimal paid = jdbc.sql("SELECT coalesce(sum(amount),0) FROM sale_payment WHERE sale_id = :s AND method <> 'STORE_CREDIT'").param("s", saleId).query(BigDecimal.class).single();
        BigDecimal total = jdbc.sql("SELECT total FROM sale WHERE id = :s").param("s", saleId).query(BigDecimal.class).single();
        BigDecimal base = paid.min(total);   // credit sales earn on the amount invoiced as paid-or-owed: CREDIT is a payment line here, so it counts
        int pts = base.multiply(pointsPer100).divide(BigDecimal.valueOf(100), 0, RoundingMode.DOWN).intValueExact();
        if (pts <= 0) return;
        jdbc.sql("INSERT INTO loyalty_ledger(entity_id, customer_id, kind, points, sale_id, note, created_by) VALUES (:e,:c,'EARN',:p,:s,'Sale',:u)")
                .param("e", entity.currentEntityId()).param("c", customerId).param("p", pts).param("s", saleId).param("u", access.currentUserId()).update();
    }

    /** Takes back points in proportion to the refund, never more than were earned on that sale. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void reverseForReturn(UUID saleId, UUID customerId, BigDecimal refund, String creditNote) {
        if (!enabled || customerId == null) return;
        var earned = jdbc.sql("SELECT coalesce(sum(points) FILTER (WHERE kind='EARN'),0), coalesce(sum(points) FILTER (WHERE kind='REVERSAL'),0) FROM loyalty_ledger WHERE sale_id = :s").param("s", saleId)
                .query((rs, n) -> new long[]{rs.getLong(1), rs.getLong(2)}).single();
        if (earned[0] == 0) return;
        BigDecimal total = jdbc.sql("SELECT total FROM sale WHERE id = :s").param("s", saleId).query(BigDecimal.class).single();
        long cumulativeRefund = jdbc.sql("SELECT coalesce(sum(total),0) FROM sale_return WHERE sale_id = :s").param("s", saleId).query(BigDecimal.class).single()
                .multiply(BigDecimal.valueOf(earned[0])).divide(total, 0, RoundingMode.UP).longValue();   // includes this return (already inserted)
        long shouldBeReversed = Math.min(earned[0], cumulativeRefund), already = -earned[1], now = shouldBeReversed - already;
        if (now <= 0) return;
        jdbc.sql("INSERT INTO loyalty_ledger(entity_id, customer_id, kind, points, sale_id, note, created_by) VALUES (:e,:c,'REVERSAL',:p,:s,:n,:u)")
                .param("e", entity.currentEntityId()).param("c", customerId).param("p", (int) -now).param("s", saleId).param("n", "Return " + creditNote).param("u", access.currentUserId()).update();
    }

    @Transactional
    public RedeemOut redeem(RedeemIn in) {
        access.requireAnywhere("loyalty.redeem");
        if (!enabled) throw new Errors.Conflict("The loyalty programme is switched off.");
        if (in.points() < minRedeem) throw new Errors.Invalid("Redeem at least " + minRedeem + " points at a time.");
        UUID e = entity.currentEntityId();
        jdbc.sql("SELECT id FROM customer WHERE id = :c AND entity_id = :e AND is_active FOR UPDATE").param("c", in.customerId()).param("e", e).query(UUID.class).optional().orElseThrow(() -> new Errors.NotFound("Customer not found."));
        long bal = balance(in.customerId());
        if (in.points() > bal) throw new Errors.Conflict("The customer has only " + bal + " points.");
        jdbc.sql("INSERT INTO loyalty_ledger(entity_id, customer_id, kind, points, note, created_by) VALUES (:e,:c,'REDEEM',:p,'Redeemed to store credit',:u)").param("e", e).param("c", in.customerId()).param("p", -in.points()).param("u", access.currentUserId()).update();
        BigDecimal value = rupeesPerPoint.multiply(BigDecimal.valueOf(in.points())).setScale(2, RoundingMode.HALF_UP);
        accounting.post(new AccountingService.Entry(LocalDate.now(), null, "LOYALTY", in.customerId().toString(), "Loyalty redemption", List.of(Line.dr("5440", value), Line.cr(AccountingService.STORE_CREDIT, value).party("CUSTOMER", in.customerId()))));
        audit.record("LOYALTY_REDEEMED", "customer", in.customerId().toString(), null, Map.of("points", in.points(), "value", value.toPlainString()));
        return new RedeemOut(in.points(), value, bal - in.points());
    }

    @Transactional
    public Account adjust(AdjustIn in) {
        access.requireGlobal("loyalty.manage");
        if (in.points() == 0) throw new Errors.Invalid("Enter a non-zero number of points.");
        if (in.reason() == null || in.reason().trim().length() < 3) throw new Errors.Invalid("Give a reason for the adjustment.");
        UUID e = entity.currentEntityId();
        jdbc.sql("SELECT id FROM customer WHERE id = :c AND entity_id = :e FOR UPDATE").param("c", in.customerId()).param("e", e).query(UUID.class).optional().orElseThrow(() -> new Errors.NotFound("Customer not found."));
        if (in.points() < 0 && balance(in.customerId()) + in.points() < 0) throw new Errors.Conflict("That would take the balance below zero.");
        jdbc.sql("INSERT INTO loyalty_ledger(entity_id, customer_id, kind, points, note, created_by) VALUES (:e,:c,'ADJUST',:p,:n,:u)").param("e", e).param("c", in.customerId()).param("p", in.points()).param("n", in.reason().trim()).param("u", access.currentUserId()).update();
        audit.record("LOYALTY_ADJUSTED", "customer", in.customerId().toString(), null, Map.of("points", in.points(), "reason", in.reason().trim()));
        return account(in.customerId());
    }

    long balance(UUID customerId) { return jdbc.sql("SELECT coalesce(sum(points),0) FROM loyalty_ledger WHERE customer_id = :c").param("c", customerId).query(Long.class).single(); }

    public Account account(UUID customerId) {
        access.requireAnywhere("loyalty.read");
        jdbc.sql("SELECT 1 FROM customer WHERE id = :c AND entity_id = :e").param("c", customerId).param("e", entity.currentEntityId()).query(Integer.class).optional().orElseThrow(() -> new Errors.NotFound("Customer not found."));
        var h = jdbc.sql("SELECT id, kind, points, sale_id, note, created_at FROM loyalty_ledger WHERE customer_id = :c ORDER BY id DESC LIMIT 100").param("c", customerId)
                .query((rs, n) -> new Entry(rs.getLong(1), rs.getString(2), rs.getInt(3), rs.getObject(4, UUID.class), rs.getString(5), rs.getTimestamp(6).toInstant())).list();
        long bal = balance(customerId);
        return new Account(customerId, bal, rupeesPerPoint.multiply(BigDecimal.valueOf(bal)).setScale(2, RoundingMode.HALF_UP), h);
    }
}
