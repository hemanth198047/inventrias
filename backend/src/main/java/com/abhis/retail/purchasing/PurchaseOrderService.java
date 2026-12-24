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

@Service
public class PurchaseOrderService {
    private final JdbcClient jdbc; private final AccessService access; private final AuditService audit; private final EntityContext entity;
    private final DocumentNumbers numbers; private final TaxService tax; private final boolean requireDifferentApprover;
    public PurchaseOrderService(JdbcClient jdbc, AccessService access, AuditService audit, EntityContext entity, DocumentNumbers numbers, TaxService tax,
                                @Value("${retail.procurement.require-different-approver:false}") boolean requireDifferentApprover) {
        this.jdbc = jdbc; this.access = access; this.audit = audit; this.entity = entity; this.numbers = numbers; this.tax = tax; this.requireDifferentApprover = requireDifferentApprover;
    }

    @Transactional
    public PoOut create(PoIn in) {
        access.requireAt("purchase.create", in.locationId());
        UUID e = entity.currentEntityId();
        LocalDate orderDate = in.orderDate() == null ? LocalDate.now() : in.orderDate();
        if (in.expectedDate() != null && in.expectedDate().isBefore(orderDate)) throw new Errors.Invalid("Expected date is before the order date.");
        String supplierState = jdbc.sql("SELECT state_code FROM supplier WHERE id = :s AND entity_id = :e AND is_active").param("s", in.supplierId()).param("e", e).query(String.class).optional()
                .orElseThrow(() -> new Errors.Invalid("Choose an active supplier."));
        String locState = jdbc.sql("SELECT state_code FROM location WHERE id = :l AND entity_id = :e AND is_active").param("l", in.locationId()).param("e", e).query(String.class).optional()
                .orElseThrow(() -> new Errors.Invalid("Choose an active location."));
        boolean intra = tax.intraState(supplierState, locState);
        Set<UUID> seen = new HashSet<>();
        BigDecimal taxableTotal = BigDecimal.ZERO, taxTotal = BigDecimal.ZERO;
        UUID poId = jdbc.sql("INSERT INTO purchase_order(entity_id, location_id, supplier_id, po_number, order_date, expected_date, notes, created_by) VALUES (:e,:l,:s,:n,:od,:ed,:no,:u) RETURNING id")
                .param("e", e).param("l", in.locationId()).param("s", in.supplierId()).param("n", numbers.next(e, "PO", orderDate)).param("od", orderDate).param("ed", in.expectedDate())
                .param("no", in.notes() == null ? "" : in.notes()).param("u", access.currentUserId()).query(UUID.class).single();
        int no = 1;
        for (PoLineIn l : in.lines()) {
            if (!seen.add(l.variantId())) throw new Errors.Invalid("An item can appear only once on a purchase order.");
            requireStocked(l.variantId());
            if (l.quantity().signum() <= 0 || l.quantity().stripTrailingZeros().scale() > 3) throw new Errors.Invalid("Quantity must be positive with at most 3 decimals.");
            if (l.unitCost().signum() < 0 || l.unitCost().stripTrailingZeros().scale() > 4) throw new Errors.Invalid("Cost must be zero or more with at most 4 decimals.");
            TaxService.Rate rate = tax.rateForVariant(l.variantId(), orderDate);
            BigDecimal taxable = l.quantity().multiply(l.unitCost()).setScale(2, RoundingMode.HALF_UP);
            var b = tax.exclusive(taxable, rate, intra);
            BigDecimal lineTax = b.totalTax().amount();
            jdbc.sql("INSERT INTO purchase_order_line(po_id, line_no, variant_id, ordered_qty, unit_cost, gst_rate_pct, cess_rate_pct, taxable, tax_amount) VALUES (:p,:n,:v,:q,:c,:g,:ce,:t,:ta)")
                    .param("p", poId).param("n", no++).param("v", l.variantId()).param("q", l.quantity()).param("c", l.unitCost()).param("g", rate.gstPct()).param("ce", rate.cessPct())
                    .param("t", taxable).param("ta", lineTax).update();
            taxableTotal = taxableTotal.add(taxable); taxTotal = taxTotal.add(lineTax);
        }
        jdbc.sql("UPDATE purchase_order SET taxable_total=:t, tax_total=:x, grand_total=:g WHERE id=:id").param("t", taxableTotal).param("x", taxTotal).param("g", taxableTotal.add(taxTotal)).param("id", poId).update();
        audit.record("PO_CREATED", "purchase_order", poId.toString(), in.locationId(), Map.of("lines", in.lines().size()));
        return get(poId);
    }

    @Transactional
    public PoOut approve(UUID id, int version) {
        var po = lockHeader(id);
        access.requireAt("purchase.approve", po.location);
        if (!po.status.equals("DRAFT")) throw new Errors.Conflict("Only a draft order can be approved.");
        if (requireDifferentApprover && access.currentUserId().equals(po.createdBy)) throw new Errors.Conflict("Policy requires a different person to approve this order.");
        int rows = jdbc.sql("UPDATE purchase_order SET status='APPROVED', approved_by=:u, approved_at=now(), version=version+1 WHERE id=:id AND version=:v").param("u", access.currentUserId()).param("id", id).param("v", version).update();
        if (rows == 0) throw new Errors.Conflict("This order was changed by someone else. Reload and try again.");
        audit.record("PO_APPROVED", "purchase_order", id.toString(), po.location, Map.of());
        return get(id);
    }

    @Transactional
    public PoOut cancel(UUID id, String reason) {
        var po = lockHeader(id);
        access.requireAt("purchase.approve", po.location);
        if (reason == null || reason.trim().length() < 3) throw new Errors.Invalid("Give a reason for cancelling.");
        if (!(po.status.equals("DRAFT") || po.status.equals("APPROVED"))) throw new Errors.Conflict("Only orders with nothing received can be cancelled. Close a part-received order instead.");
        jdbc.sql("UPDATE purchase_order SET status='CANCELLED', version=version+1, notes = notes || :n WHERE id=:id").param("n", "\n[cancelled: " + reason.trim() + "]").param("id", id).update();
        audit.record("PO_CANCELLED", "purchase_order", id.toString(), po.location, Map.of("reason", reason.trim()));
        return get(id);
    }

    @Transactional
    public PoOut close(UUID id, String reason) {
        var po = lockHeader(id);
        access.requireAt("purchase.approve", po.location);
        if (reason == null || reason.trim().length() < 3) throw new Errors.Invalid("Give a reason for closing the balance.");
        if (!po.status.equals("PARTIALLY_RECEIVED")) throw new Errors.Conflict("Only a part-received order can be closed short.");
        jdbc.sql("UPDATE purchase_order SET status='CLOSED', version=version+1, notes = notes || :n WHERE id=:id").param("n", "\n[closed short: " + reason.trim() + "]").param("id", id).update();
        audit.record("PO_CLOSED", "purchase_order", id.toString(), po.location, Map.of("reason", reason.trim()));
        return get(id);
    }

    public Page<PoSummary> list(String status, UUID supplierId, int limit, int offset) {
        AccessPolicy.Scope scope = access.policy().scopeFor("purchase.read");
        if (scope.isEmpty()) throw new AccessDeniedException("missing purchase.read");
        int lim = Math.max(1, Math.min(limit, 100)), off = Math.max(0, offset);
        StringBuilder w = new StringBuilder(" WHERE po.entity_id = :e"); Map<String, Object> m = new HashMap<>(); m.put("e", entity.currentEntityId());
        if (!scope.allLocations()) { w.append(" AND po.location_id IN (:locs)"); m.put("locs", scope.locations()); }
        if (status != null && !status.isBlank()) { w.append(" AND po.status = :st"); m.put("st", status); }
        if (supplierId != null) { w.append(" AND po.supplier_id = :sup"); m.put("sup", supplierId); }
        long total = jdbc.sql("SELECT count(*) FROM purchase_order po" + w).params(m).query(Long.class).single();
        m.put("lim", lim); m.put("off", off);
        var items = jdbc.sql("SELECT po.id, po.po_number, po.status, s.name, po.order_date, po.grand_total FROM purchase_order po JOIN supplier s ON s.id = po.supplier_id" + w + " ORDER BY po.created_at DESC, po.id LIMIT :lim OFFSET :off")
                .params(m).query((rs, n) -> new PoSummary(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getString(4), rs.getObject(5, LocalDate.class), rs.getBigDecimal(6))).list();
        return new Page<>(items, total, lim, off);
    }

    public PoOut get(UUID id) {
        var h = jdbc.sql("SELECT po.*, s.name AS sname FROM purchase_order po JOIN supplier s ON s.id = po.supplier_id WHERE po.id = :id AND po.entity_id = :e")
                .param("id", id).param("e", entity.currentEntityId()).query((rs, n) -> new Object[]{rs.getObject("location_id", UUID.class), rs.getObject("supplier_id", UUID.class), rs.getString("sname"),
                        rs.getString("po_number"), rs.getString("status"), rs.getObject("order_date", LocalDate.class), rs.getObject("expected_date", LocalDate.class), rs.getString("notes"),
                        rs.getBigDecimal("taxable_total"), rs.getBigDecimal("tax_total"), rs.getBigDecimal("grand_total"), rs.getInt("version")}).optional()
                .orElseThrow(() -> new Errors.NotFound("Purchase order not found."));
        access.requireAt("purchase.read", (UUID) h[0]);
        var lines = jdbc.sql("""
                SELECT l.id, l.line_no, l.variant_id, v.sku::text, p.name, l.ordered_qty, l.received_qty, l.unit_cost, l.gst_rate_pct, l.cess_rate_pct, l.taxable, l.tax_amount, p.tracking_mode, p.expiry_tracked
                FROM purchase_order_line l JOIN product_variant v ON v.id = l.variant_id JOIN product p ON p.id = v.product_id WHERE l.po_id = :id ORDER BY l.line_no""").param("id", id)
                .query((rs, n) -> new PoLineOut(rs.getObject(1, UUID.class), rs.getInt(2), rs.getObject(3, UUID.class), rs.getString(4), rs.getString(5), rs.getBigDecimal(6), rs.getBigDecimal(7),
                        rs.getBigDecimal(8), rs.getBigDecimal(9), rs.getBigDecimal(10), rs.getBigDecimal(11), rs.getBigDecimal(12), rs.getString(13), rs.getBoolean(14))).list();
        return new PoOut(id, (String) h[3], (String) h[4], (UUID) h[0], (UUID) h[1], (String) h[2], (LocalDate) h[5], (LocalDate) h[6], (String) h[7], (BigDecimal) h[8], (BigDecimal) h[9], (BigDecimal) h[10], lines, (Integer) h[11]);
    }

    private record Head(UUID location, String status, UUID createdBy) {}
    private Head lockHeader(UUID id) {
        return jdbc.sql("SELECT location_id, status, created_by FROM purchase_order WHERE id = :id AND entity_id = :e FOR UPDATE").param("id", id).param("e", entity.currentEntityId())
                .query((rs, n) -> new Head(rs.getObject(1, UUID.class), rs.getString(2), rs.getObject(3, UUID.class))).optional().orElseThrow(() -> new Errors.NotFound("Purchase order not found."));
    }
    private void requireStocked(UUID variantId) {
        String t = jdbc.sql("SELECT p.item_type FROM product_variant v JOIN product p ON p.id = v.product_id WHERE v.id = :v AND v.entity_id = :e").param("v", variantId).param("e", entity.currentEntityId())
                .query(String.class).optional().orElseThrow(() -> new Errors.NotFound("Item not found."));
        if (!(t.equals("STOCKED") || t.equals("CONSUMABLE"))) throw new Errors.Invalid("Only stocked items can be ordered.");
    }
}
