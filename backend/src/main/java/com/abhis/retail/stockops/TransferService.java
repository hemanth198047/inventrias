package com.abhis.retail.stockops;

import com.abhis.retail.accounting.AccountingService;
import com.abhis.retail.accounting.AccountingService.Line;
import com.abhis.retail.audit.AuditService;
import com.abhis.retail.common.DocumentNumbers;
import com.abhis.retail.common.EntityContext;
import com.abhis.retail.common.Errors;
import com.abhis.retail.core.security.AccessPolicy;
import com.abhis.retail.identity.AccessService;
import com.abhis.retail.inventory.InventoryEngine;
import com.abhis.retail.inventory.InventoryEngine.Posting;
import com.abhis.retail.inventory.InventoryEngine.Type;
import com.abhis.retail.stockops.StockOpsDtos.*;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.LocalDate;
import java.util.*;

/** Inter-location transfers: send takes stock out at cost into "in transit"; receive brings the received quantity in; a shortfall is written off with a reason. */
@Service
public class TransferService {
    private final JdbcClient jdbc; private final AccessService access; private final AuditService audit; private final EntityContext entity; private final DocumentNumbers numbers;
    private final InventoryEngine engine; private final AccountingService accounting; private final SerialService serials;
    public TransferService(JdbcClient jdbc, AccessService access, AuditService audit, EntityContext entity, DocumentNumbers numbers, InventoryEngine engine, AccountingService accounting, SerialService serials) {
        this.jdbc = jdbc; this.access = access; this.audit = audit; this.entity = entity; this.numbers = numbers; this.engine = engine; this.accounting = accounting; this.serials = serials;
    }

    @Transactional
    public TransferOut create(TransferIn in) {
        access.requireAt("transfer.create", in.fromLocationId());
        UUID e = entity.currentEntityId();
        if (in.fromLocationId().equals(in.toLocationId())) throw new Errors.Invalid("Choose two different locations.");
        var regs = jdbc.sql("SELECT l.id, coalesce(l.gstin, e.gstin) FROM location l JOIN org_entity e ON e.id = l.entity_id WHERE l.id IN (:a, :b)").param("a", in.fromLocationId()).param("b", in.toLocationId())
                .query((rs, n) -> new Object[]{rs.getObject(1, UUID.class), rs.getString(2)}).list();
        if (regs.size() == 2 && regs.get(0)[1] != null && regs.get(1)[1] != null && !regs.get(0)[1].equals(regs.get(1)[1]))
            throw new Errors.Conflict("These two locations have different GSTINs. Moving goods between registrations is a taxable supply that needs its own invoice or delivery challan, which this screen does not produce. Record it as a purchase and a sale, or ask your accountant.");
        for (UUID l : List.of(in.fromLocationId(), in.toLocationId())) jdbc.sql("SELECT 1 FROM location WHERE id = :l AND entity_id = :e AND is_active").param("l", l).param("e", e).query(Integer.class).optional().orElseThrow(() -> new Errors.Invalid("Choose active locations."));
        String no = numbers.next(e, "TRF", LocalDate.now());
        UUID id = jdbc.sql("INSERT INTO stock_transfer(entity_id, number, from_location, to_location, notes, created_by) VALUES (:e,:n,:f,:t,:no,:u) RETURNING id")
                .param("e", e).param("n", no).param("f", in.fromLocationId()).param("t", in.toLocationId()).param("no", in.notes() == null ? "" : in.notes()).param("u", access.currentUserId()).query(UUID.class).single();
        Set<String> seen = new HashSet<>();
        for (TransferLineIn l : in.lines()) {
            if (l.quantity().signum() <= 0) throw new Errors.Invalid("Quantity must be greater than zero.");
            if (serials.isSerial(l.variantId())) throw new Errors.Invalid("Serial-tracked items cannot be transferred by quantity yet; see known limitations.");
            if (!seen.add(l.variantId() + "|" + l.batchId())) throw new Errors.Invalid("The same item and batch appears twice.");
            jdbc.sql("INSERT INTO stock_transfer_line(transfer_id, variant_id, batch_id, qty_sent) VALUES (:t,:v,:b,:q)").param("t", id).param("v", l.variantId()).param("b", l.batchId()).param("q", l.quantity()).update();
        }
        audit.record("TRANSFER_CREATED", "stock_transfer", id.toString(), in.fromLocationId(), Map.of("number", no));
        return get(id);
    }

    @Transactional
    public TransferOut send(UUID id) {
        var t = lock(id);
        access.requireAt("transfer.create", t.from);
        if (!t.status.equals("DRAFT")) throw new Errors.Conflict("Only a draft transfer can be sent.");
        var lines = jdbc.sql("SELECT id, variant_id, batch_id, qty_sent FROM stock_transfer_line WHERE transfer_id = :t").param("t", id)
                .query((rs, n) -> new Object[]{rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getObject(3, UUID.class), rs.getBigDecimal(4)}).list();
        BigDecimal value = BigDecimal.ZERO;
        for (Object[] l : lines) {
            var posted = engine.post(new Posting(t.from, (UUID) l[1], (UUID) l[2], Type.TRANSFER_OUT, ((BigDecimal) l[3]).negate(), null, null, "TRANSFER", t.number, null, null, access.currentUserId(), null));
            BigDecimal cost = jdbc.sql("SELECT unit_cost FROM stock_ledger WHERE id = :i").param("i", posted.ledgerId()).query(BigDecimal.class).single();
            jdbc.sql("UPDATE stock_transfer_line SET unit_cost = :c, out_ledger_id = :g WHERE id = :id").param("c", cost).param("g", posted.ledgerId()).param("id", l[0]).update();
            value = value.add(((BigDecimal) l[3]).multiply(cost));
        }
        BigDecimal v = value.setScale(2, RoundingMode.HALF_UP);
        accounting.post(new AccountingService.Entry(LocalDate.now(), t.from, "TRANSFER", id.toString(), "Sent " + t.number, List.of(Line.dr("1210", v), Line.cr(AccountingService.INVENTORY, v))));
        jdbc.sql("UPDATE stock_transfer SET status='IN_TRANSIT', sent_by=:u, sent_at=now() WHERE id=:id").param("u", access.currentUserId()).param("id", id).update();
        audit.record("TRANSFER_SENT", "stock_transfer", id.toString(), t.from, Map.of("number", t.number, "value", v.toPlainString()));
        return get(id);
    }

    @Transactional
    public TransferOut receive(UUID id, ReceiveIn in) {
        var t = lock(id);
        access.requireAt("transfer.receive", t.to);
        if (!t.status.equals("IN_TRANSIT")) throw new Errors.Conflict("Only a transfer in transit can be received.");
        Map<UUID, ReceiveLineIn> given = new HashMap<>();
        for (ReceiveLineIn r : in.lines()) if (given.put(r.lineId(), r) != null) throw new Errors.Invalid("A line appears twice.");
        var lines = jdbc.sql("SELECT id, variant_id, batch_id, qty_sent, unit_cost FROM stock_transfer_line WHERE transfer_id = :t").param("t", id)
                .query((rs, n) -> new Object[]{rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getObject(3, UUID.class), rs.getBigDecimal(4), rs.getBigDecimal(5)}).list();
        if (given.size() != lines.size()) throw new Errors.Invalid("Confirm every line of the transfer, using 0 for anything that did not arrive.");
        BigDecimal inValue = BigDecimal.ZERO, shortValue = BigDecimal.ZERO;
        for (Object[] l : lines) {
            ReceiveLineIn r = given.get((UUID) l[0]);
            if (r == null) throw new Errors.Invalid("Every line of the transfer must be confirmed.");
            BigDecimal sent = (BigDecimal) l[3], cost = (BigDecimal) l[4], got = r.quantityReceived();
            if (got.signum() < 0 || got.compareTo(sent) > 0) throw new Errors.Invalid("Received quantity must be between 0 and the " + sent.stripTrailingZeros().toPlainString() + " sent.");
            if (got.compareTo(sent) < 0 && (r.shortReason() == null || r.shortReason().trim().length() < 3)) throw new Errors.Invalid("Explain the shortfall on each short line.");
            Long ledger = null;
            if (got.signum() > 0) ledger = engine.post(new Posting(t.to, (UUID) l[1], (UUID) l[2], Type.TRANSFER_IN, got, cost, null, "TRANSFER", t.number, null, null, access.currentUserId(), null)).ledgerId();
            jdbc.sql("UPDATE stock_transfer_line SET qty_received = :q, in_ledger_id = :g, short_reason = :r WHERE id = :id").param("q", got).param("g", ledger).param("r", r.shortReason()).param("id", l[0]).update();
            inValue = inValue.add(got.multiply(cost)); shortValue = shortValue.add(sent.subtract(got).multiply(cost));
        }
        BigDecimal iv = inValue.setScale(2, RoundingMode.HALF_UP), sv = shortValue.setScale(2, RoundingMode.HALF_UP);
        accounting.post(new AccountingService.Entry(LocalDate.now(), t.to, "TRANSFER", id.toString(), "Received " + t.number, List.of(Line.dr(AccountingService.INVENTORY, iv), Line.dr(AccountingService.STOCK_LOSS, sv), Line.cr("1210", iv.add(sv)))));
        jdbc.sql("UPDATE stock_transfer SET status='RECEIVED', received_by=:u, received_at=now() WHERE id=:id").param("u", access.currentUserId()).param("id", id).update();
        audit.record("TRANSFER_RECEIVED", "stock_transfer", id.toString(), t.to, Map.of("number", t.number, "shortValue", sv.toPlainString()));
        return get(id);
    }

    @Transactional
    public TransferOut cancel(UUID id) {
        var t = lock(id);
        access.requireAt("transfer.create", t.from);
        if (!t.status.equals("DRAFT")) throw new Errors.Conflict("Only a draft transfer can be cancelled; one in transit must be received (use 0 for lost lines).");
        jdbc.sql("UPDATE stock_transfer SET status='CANCELLED' WHERE id=:id").param("id", id).update();
        audit.record("TRANSFER_CANCELLED", "stock_transfer", id.toString(), t.from, Map.of());
        return get(id);
    }

    public Page<TransferOut> list(String status, int limit, int offset) {
        AccessPolicy.Scope scope = access.policy().scopeFor("transfer.read");
        if (scope.isEmpty()) throw new AccessDeniedException("missing transfer.read");
        int lim = Math.max(1, Math.min(limit, 100)), off = Math.max(0, offset);
        StringBuilder w = new StringBuilder(" WHERE entity_id = :e"); Map<String, Object> m = new HashMap<>(); m.put("e", entity.currentEntityId());
        if (!scope.allLocations()) { w.append(" AND (from_location IN (:locs) OR to_location IN (:locs))"); m.put("locs", scope.locations()); }
        if (status != null && !status.isBlank()) { w.append(" AND status = :s"); m.put("s", status); }
        long total = jdbc.sql("SELECT count(*) FROM stock_transfer" + w).params(m).query(Long.class).single();
        m.put("lim", lim); m.put("off", off);
        List<UUID> ids = jdbc.sql("SELECT id FROM stock_transfer" + w + " ORDER BY created_at DESC, id LIMIT :lim OFFSET :off").params(m).query(UUID.class).list();
        return new Page<>(ids.stream().map(this::getUnchecked).toList(), total, lim, off);
    }

    public TransferOut get(UUID id) {
        TransferOut o = getUnchecked(id);
        AccessPolicy p = access.policy();
        if (!p.can("transfer.read", o.fromLocationId()) && !p.can("transfer.read", o.toLocationId())) throw new AccessDeniedException("missing transfer.read");
        return o;
    }
    private TransferOut getUnchecked(UUID id) {
        var h = jdbc.sql("SELECT number, status, from_location, to_location, notes, sent_at, received_at, version FROM stock_transfer WHERE id = :i AND entity_id = :e").param("i", id).param("e", entity.currentEntityId())
                .query((rs, n) -> new Object[]{rs.getString(1), rs.getString(2), rs.getObject(3, UUID.class), rs.getObject(4, UUID.class), rs.getString(5), rs.getTimestamp(6), rs.getTimestamp(7), rs.getInt(8)}).optional().orElseThrow(() -> new Errors.NotFound("Transfer not found."));
        var lines = jdbc.sql("SELECT l.id, l.variant_id, v.sku::text, p.name, l.batch_id, l.qty_sent, l.qty_received, l.unit_cost, l.short_reason FROM stock_transfer_line l JOIN product_variant v ON v.id = l.variant_id JOIN product p ON p.id = v.product_id WHERE l.transfer_id = :t ORDER BY p.name, v.sku")
                .param("t", id).query((rs, n) -> new TransferLineOut(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getString(3), rs.getString(4), rs.getObject(5, UUID.class), rs.getBigDecimal(6), rs.getBigDecimal(7), rs.getBigDecimal(8), rs.getString(9))).list();
        return new TransferOut(id, (String) h[0], (String) h[1], (UUID) h[2], (UUID) h[3], (String) h[4], h[5] == null ? null : ((java.sql.Timestamp) h[5]).toInstant(), h[6] == null ? null : ((java.sql.Timestamp) h[6]).toInstant(), lines, (Integer) h[7]);
    }

    private record Locked(String number, String status, UUID from, UUID to) {}
    private Locked lock(UUID id) {
        return jdbc.sql("SELECT number, status, from_location, to_location FROM stock_transfer WHERE id = :i AND entity_id = :e FOR UPDATE").param("i", id).param("e", entity.currentEntityId())
                .query((rs, n) -> new Locked(rs.getString(1), rs.getString(2), rs.getObject(3, UUID.class), rs.getObject(4, UUID.class))).optional().orElseThrow(() -> new Errors.NotFound("Transfer not found."));
    }
}
