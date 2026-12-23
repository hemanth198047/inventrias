package com.abhis.retail.sales;

import com.abhis.retail.accounting.AccountingService;
import com.abhis.retail.accounting.AccountingService.Line;
import com.abhis.retail.audit.AuditService;
import com.abhis.retail.common.EntityContext;
import com.abhis.retail.common.Errors;
import com.abhis.retail.identity.AccessService;
import com.abhis.retail.sales.SalesDtos.*;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.*;

@Service
public class TillService {
    private final JdbcClient jdbc; private final AccessService access; private final AuditService audit; private final EntityContext entity; private final AccountingService accounting;
    public TillService(JdbcClient jdbc, AccessService access, AuditService audit, EntityContext entity, AccountingService accounting) { this.jdbc = jdbc; this.access = access; this.audit = audit; this.entity = entity; this.accounting = accounting; }

    @Transactional
    public TillOut createTill(TillIn in) {
        access.requireAt("till.manage", in.locationId());
        UUID id = jdbc.sql("INSERT INTO till(entity_id, location_id, code, name) VALUES (:e,:l,:c,:n) RETURNING id").param("e", entity.currentEntityId()).param("l", in.locationId()).param("c", in.code()).param("n", in.name().trim()).query(UUID.class).single();
        audit.record("TILL_CREATED", "till", id.toString(), in.locationId(), Map.of("code", in.code()));
        return new TillOut(id, in.locationId(), in.code(), in.name().trim(), null);
    }

    public List<TillOut> tills(UUID locationId) {
        access.requireAt("till.operate", locationId);
        return jdbc.sql("SELECT t.id, t.location_id, t.code, t.name, (SELECT s.id FROM till_shift s WHERE s.till_id = t.id AND s.status = 'OPEN') FROM till t WHERE t.location_id = :l AND t.is_active ORDER BY t.code").param("l", locationId)
                .query((rs, n) -> new TillOut(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getString(3), rs.getString(4), rs.getObject(5, UUID.class))).list();
    }

    @Transactional
    public ShiftOut open(OpenShiftIn in) {
        var t = jdbc.sql("SELECT location_id FROM till WHERE id = :t AND entity_id = :e AND is_active").param("t", in.tillId()).param("e", entity.currentEntityId()).query(UUID.class).optional().orElseThrow(() -> new Errors.NotFound("Till not found."));
        access.requireAt("till.operate", t);
        if (in.openingFloat().signum() < 0 || in.openingFloat().stripTrailingZeros().scale() > 2) throw new Errors.Invalid("Opening float must be zero or more with at most 2 decimals.");
        UUID id = jdbc.sql("INSERT INTO till_shift(entity_id, till_id, location_id, opened_by, opening_float) VALUES (:e,:t,:l,:u,:f) RETURNING id")
                .param("e", entity.currentEntityId()).param("t", in.tillId()).param("l", t).param("u", access.currentUserId()).param("f", in.openingFloat()).query(UUID.class).single();   // unique index refuses a second open shift
        audit.record("SHIFT_OPENED", "till_shift", id.toString(), t, Map.of("float", in.openingFloat().toPlainString()));
        return summary(id, true);
    }

    @Transactional
    public ShiftOut cashMove(UUID shiftId, CashMoveIn in) {
        var s = lock(shiftId);
        access.requireAt("till.manage", s.location);
        if (!s.open) throw new Errors.Conflict("That shift is closed.");
        if (!(in.kind().equals("PAY_IN") || in.kind().equals("PAY_OUT"))) throw new Errors.Invalid("Kind must be PAY_IN or PAY_OUT.");
        if (in.amount().signum() <= 0 || in.amount().stripTrailingZeros().scale() > 2) throw new Errors.Invalid("Amount must be positive with at most 2 decimals.");
        if (in.kind().equals("PAY_OUT") && expectedCash(shiftId).compareTo(in.amount()) < 0) throw new Errors.Conflict("The till does not hold that much cash.");
        jdbc.sql("INSERT INTO shift_cash_movement(shift_id, kind, amount, reason, created_by) VALUES (:s,:k,:a,:r,:u)").param("s", shiftId).param("k", in.kind()).param("a", in.amount()).param("r", in.reason().trim()).param("u", access.currentUserId()).update();
        boolean pin = in.kind().equals("PAY_IN");
        accounting.post(new AccountingService.Entry(LocalDate.now(), s.location, "TILL_CASH", shiftId.toString(), in.kind() + ": " + in.reason().trim(),
                pin ? List.of(Line.dr(AccountingService.CASH, in.amount()), Line.cr(AccountingService.EQUITY, in.amount())) : List.of(Line.dr("5900", in.amount()), Line.cr(AccountingService.CASH, in.amount()))));
        audit.record("TILL_" + in.kind(), "till_shift", shiftId.toString(), s.location, Map.of("amount", in.amount().toPlainString(), "reason", in.reason().trim()));
        return summary(shiftId, true);
    }

    @Transactional
    public ShiftOut close(UUID shiftId, CloseShiftIn in) {
        var s = lock(shiftId);
        boolean manager = access.policy().can("till.manage", s.location);
        if (!manager) { access.requireAt("till.operate", s.location); if (!s.openedBy.equals(access.currentUserId())) throw new org.springframework.security.access.AccessDeniedException("not your shift"); }
        if (!s.open) throw new Errors.Conflict("That shift is already closed.");
        if (in.countedCash().signum() < 0 || in.countedCash().stripTrailingZeros().scale() > 2) throw new Errors.Invalid("Counted cash must be zero or more with at most 2 decimals.");
        BigDecimal expected = expectedCash(shiftId), variance = in.countedCash().subtract(expected);
        if (variance.signum() != 0 && (in.note() == null || in.note().trim().length() < 3)) throw new Errors.Invalid("The count differs from the expected cash by " + variance.toPlainString() + ". Add a note explaining it.");
        jdbc.sql("UPDATE till_shift SET status='CLOSED', closed_by=:u, closed_at=now(), counted_cash=:c, expected_cash=:x, variance=:v, close_note=:n WHERE id=:id")
                .param("u", access.currentUserId()).param("c", in.countedCash()).param("x", expected).param("v", variance).param("n", in.note()).param("id", shiftId).update();
        if (variance.signum() != 0) accounting.post(new AccountingService.Entry(LocalDate.now(), s.location, "TILL_CLOSE", shiftId.toString(), "Till variance at close",
                variance.signum() < 0 ? List.of(Line.dr(AccountingService.CASH_SHORT, variance.negate()), Line.cr(AccountingService.CASH, variance.negate())) : List.of(Line.dr(AccountingService.CASH, variance), Line.cr(AccountingService.CASH_SHORT, variance))));
        audit.record("SHIFT_CLOSED", "till_shift", shiftId.toString(), s.location, Map.of("expected", expected.toPlainString(), "counted", in.countedCash().toPlainString(), "variance", variance.toPlainString()));
        return summary(shiftId, true);
    }

    /** Cashiers see the expected cash only after closing (blind count), unless they hold till.manage. */
    public ShiftOut get(UUID id) {
        var s = jdbc.sql("SELECT location_id, opened_by FROM till_shift WHERE id = :i AND entity_id = :e").param("i", id).param("e", entity.currentEntityId()).query((rs, n) -> new Object[]{rs.getObject(1, UUID.class), rs.getObject(2, UUID.class)}).optional().orElseThrow(() -> new Errors.NotFound("Shift not found."));
        access.requireAt("till.operate", (UUID) s[0]);
        return summary(id, access.policy().can("till.manage", (UUID) s[0]));
    }

    private record Locked(UUID location, boolean open, UUID openedBy) {}
    private Locked lock(UUID id) {
        return jdbc.sql("SELECT location_id, status, opened_by FROM till_shift WHERE id = :i AND entity_id = :e FOR UPDATE").param("i", id).param("e", entity.currentEntityId())
                .query((rs, n) -> new Locked(rs.getObject(1, UUID.class), rs.getString(2).equals("OPEN"), rs.getObject(3, UUID.class))).optional().orElseThrow(() -> new Errors.NotFound("Shift not found."));
    }

    BigDecimal expectedCash(UUID shiftId) { return parts(shiftId)[5]; }

    /** [opening, cashSales, cashRefunds, receipts, payIn, expected, payOut] */
    private BigDecimal[] parts(UUID id) {
        BigDecimal opening = jdbc.sql("SELECT opening_float FROM till_shift WHERE id = :i").param("i", id).query(BigDecimal.class).single();
        BigDecimal sales = jdbc.sql("SELECT coalesce(sum(p.amount),0) FROM sale_payment p JOIN sale s ON s.id = p.sale_id WHERE s.shift_id = :i AND p.method = 'CASH'").param("i", id).query(BigDecimal.class).single();
        BigDecimal refunds = jdbc.sql("SELECT coalesce(sum(total),0) FROM sale_return WHERE shift_id = :i AND refund_method = 'CASH'").param("i", id).query(BigDecimal.class).single();
        BigDecimal rec = jdbc.sql("SELECT coalesce(sum(amount),0) FROM customer_receipt WHERE shift_id = :i AND method = 'CASH'").param("i", id).query(BigDecimal.class).single();
        BigDecimal pin = jdbc.sql("SELECT coalesce(sum(amount),0) FROM shift_cash_movement WHERE shift_id = :i AND kind = 'PAY_IN'").param("i", id).query(BigDecimal.class).single();
        BigDecimal pout = jdbc.sql("SELECT coalesce(sum(amount),0) FROM shift_cash_movement WHERE shift_id = :i AND kind = 'PAY_OUT'").param("i", id).query(BigDecimal.class).single();
        return new BigDecimal[]{opening, sales, refunds, rec, pin, opening.add(sales).subtract(refunds).add(rec).add(pin).subtract(pout), pout};
    }

    private ShiftOut summary(UUID id, boolean showExpected) {
        var p = parts(id);
        return jdbc.sql("SELECT s.id, s.till_id, t.code, s.location_id, s.status, s.opened_at, s.counted_cash, s.variance FROM till_shift s JOIN till t ON t.id = s.till_id WHERE s.id = :i").param("i", id)
                .query((rs, n) -> { boolean closed = rs.getString(5).equals("CLOSED"); boolean show = showExpected || closed;
                    return new ShiftOut(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getString(3), rs.getObject(4, UUID.class), rs.getString(5), rs.getTimestamp(6).toInstant(), p[0],
                        show ? p[1] : null, show ? p[2] : null, show ? p[3] : null, show ? p[4] : null, show ? p[6] : null, show ? p[5] : null, rs.getBigDecimal(7), rs.getBigDecimal(8)); }).single();
    }
}
