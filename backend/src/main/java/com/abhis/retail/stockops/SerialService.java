package com.abhis.retail.stockops;

import com.abhis.retail.accounting.AccountingService;
import com.abhis.retail.accounting.AccountingService.Line;
import com.abhis.retail.audit.AuditService;
import com.abhis.retail.common.EntityContext;
import com.abhis.retail.common.Errors;
import com.abhis.retail.core.device.Imei;
import com.abhis.retail.identity.AccessService;
import com.abhis.retail.inventory.InventoryEngine;
import com.abhis.retail.inventory.InventoryEngine.Posting;
import com.abhis.retail.inventory.InventoryEngine.Type;
import com.abhis.retail.stockops.StockOpsDtos.*;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.*;

/** Serial / IMEI units. Each unit is one row; stock quantity moves by the number of units, so ledger and units cannot drift apart. */
@Service
public class SerialService {
    private final JdbcClient jdbc; private final EntityContext entity; private final InventoryEngine engine; private final AccessService access; private final AuditService audit; private final AccountingService accounting;
    public SerialService(JdbcClient jdbc, EntityContext entity, InventoryEngine engine, AccessService access, AuditService audit, AccountingService accounting) {
        this.jdbc = jdbc; this.entity = entity; this.engine = engine; this.access = access; this.audit = audit; this.accounting = accounting;
    }

    public record Kind(String tracking, String serialKind, Integer warrantyMonths) {}
    public Kind kindOf(UUID variantId) {
        return jdbc.sql("SELECT p.tracking_mode, p.serial_kind, p.warranty_months FROM product_variant v JOIN product p ON p.id = v.product_id WHERE v.id = :v AND v.entity_id = :e").param("v", variantId).param("e", entity.currentEntityId())
                .query((rs, n) -> new Kind(rs.getString(1), rs.getString(2), (Integer) rs.getObject(3))).optional().orElseThrow(() -> new Errors.NotFound("Item not found."));
    }
    public boolean isSerial(UUID variantId) { return kindOf(variantId).tracking().equals("SERIAL"); }

    /** Normalises and validates the serial strings of one movement. IMEI items must be 15 digits with a valid Luhn check digit (format only; this cannot prove a device is genuine). */
    /** Checks serials for an import dry run: same rules as receiving, without writing anything. Returns an error message or null. */
    public String problemWith(UUID variantId, List<String> serials) {
        try {
            for (String s : clean(kindOf(variantId), serials))
                if (jdbc.sql("SELECT EXISTS (SELECT 1 FROM serial_unit WHERE entity_id = :e AND serial = :s)").param("e", entity.currentEntityId()).param("s", s).query(Boolean.class).single())
                    return "Serial " + s + " already exists in the system.";
            return null;
        } catch (Errors.Invalid e) { return e.getMessage(); }
    }

    List<String> clean(Kind k, List<String> raw) {
        List<String> out = new ArrayList<>(); Set<String> seen = new HashSet<>();
        for (String r : raw) {
            String s = r == null ? "" : r.trim().toUpperCase(Locale.ROOT);
            if (s.length() < 3 || s.length() > 40) throw new Errors.Invalid("A serial must be 3 to 40 characters: '" + r + "'.");
            if ("IMEI".equals(k.serialKind()) && Imei.check(s) != Imei.Result.VALID_FORMAT) throw new Errors.Invalid(s + " is not a valid IMEI (15 digits with a correct check digit).");
            if (!seen.add(s)) throw new Errors.Invalid("Serial " + s + " is listed twice.");
            out.add(s);
        }
        return out;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public long receiveUnits(UUID loc, UUID variantId, List<String> serials, BigDecimal unitCost, Type type, String refType, String refId, String idemKey) {
        Kind k = kindOf(variantId);
        if (!k.tracking().equals("SERIAL")) throw new Errors.Invalid("This item is not serial-tracked.");
        List<String> list = clean(k, serials);
        UUID e = entity.currentEntityId();
        for (String s : list) if (jdbc.sql("SELECT EXISTS (SELECT 1 FROM serial_unit WHERE entity_id = :e AND serial = :s)").param("e", e).param("s", s).query(Boolean.class).single())
            throw new Errors.Conflict("Serial " + s + " already exists in the system.");
        var posted = engine.post(new Posting(loc, variantId, null, type, BigDecimal.valueOf(list.size()), unitCost, null, refType, refId, null, idemKey, access.currentUserId(), null), true);
        if (posted.duplicate()) return posted.ledgerId();
        for (String s : list) jdbc.sql("INSERT INTO serial_unit(entity_id, variant_id, serial, status, location_id, cost, received_ledger_id) VALUES (:e,:v,:s,'IN_STOCK',:l,:c,:g)")
                .param("e", e).param("v", variantId).param("s", s).param("l", loc).param("c", unitCost).param("g", posted.ledgerId()).update();
        return posted.ledgerId();
    }

    public record Issued(List<UUID> ids, long ledgerId) {}
    record Unit(UUID id, String serial, String status, UUID location, BigDecimal cost) {}

    /** Takes in-stock units out of stock for a sale. Returns the unit ids (marked sold later, once the sale line exists) and the weighted cost. */
    @Transactional(propagation = Propagation.MANDATORY)
    public Issued issueForSale(UUID loc, UUID variantId, List<String> serials, String invoiceNo, String idemKey) {
        Kind k = kindOf(variantId); List<String> list = clean(k, serials);
        List<UUID> ids = new ArrayList<>(); BigDecimal cost = BigDecimal.ZERO;
        for (String s : list) {
            Unit u = jdbc.sql("SELECT id, serial, status, location_id, cost FROM serial_unit WHERE entity_id = :e AND variant_id = :v AND serial = :s FOR UPDATE").param("e", entity.currentEntityId()).param("v", variantId).param("s", s)
                    .query((rs, n) -> new Unit(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getObject(4, UUID.class), rs.getBigDecimal(5))).optional().orElseThrow(() -> new Errors.NotFound("Serial " + s + " is not known for this item."));
            if (!u.status().equals("IN_STOCK")) throw new Errors.Conflict("Serial " + s + " is " + u.status().toLowerCase(Locale.ROOT).replace('_', ' ') + " and cannot be sold.");
            if (!u.location().equals(loc)) throw new Errors.Conflict("Serial " + s + " is at a different location.");
            ids.add(u.id()); cost = cost.add(u.cost());
        }
        // The ledger cost is the average; the unit's own cost is kept on the unit for margin by serial.
        long ledger = engine.post(new Posting(loc, variantId, null, Type.SALE, BigDecimal.valueOf(list.size()).negate(), null, null, "SALE", invoiceNo, null, idemKey, access.currentUserId(), null), true).ledgerId();
        return new Issued(ids, ledger);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void markSold(List<UUID> ids, UUID saleLineId, Integer warrantyMonths) {
        for (UUID id : ids) jdbc.sql("UPDATE serial_unit SET status='SOLD', location_id=NULL, sale_line_id=:l, sold_at=now(), warranty_until = CASE WHEN CAST(:w AS int) IS NULL THEN NULL ELSE CURRENT_DATE + make_interval(months => CAST(:w AS int)) END WHERE id=:id")
                .param("l", saleLineId).param("w", warrantyMonths).param("id", id).update();
    }

    /** Return of sold units: RESTOCK puts them back in stock at the location; DAMAGED keeps them out of stock. */
    @Transactional(propagation = Propagation.MANDATORY)
    public long returnUnits(UUID loc, UUID saleLineId, UUID variantId, List<String> serials, boolean restock, String creditNote, BigDecimal unitCost) {
        Kind k = kindOf(variantId); List<String> list = clean(k, serials);
        BigDecimal cost = BigDecimal.ZERO; long ledger = 0;
        for (String s : list) {
            Unit u = jdbc.sql("SELECT id, serial, status, location_id, cost FROM serial_unit WHERE entity_id = :e AND variant_id = :v AND serial = :s AND sale_line_id = :l FOR UPDATE").param("e", entity.currentEntityId()).param("v", variantId).param("s", s).param("l", saleLineId)
                    .query((rs, n) -> new Unit(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getObject(4, UUID.class), rs.getBigDecimal(5))).optional().orElseThrow(() -> new Errors.Invalid("Serial " + s + " was not sold on this line."));
            if (restock) jdbc.sql("UPDATE serial_unit SET status='IN_STOCK', location_id=:l, sale_line_id=NULL, sold_at=NULL, warranty_until=NULL WHERE id=:i").param("l", loc).param("i", u.id()).update();
            else jdbc.sql("UPDATE serial_unit SET status='DAMAGED', location_id=NULL, sale_line_id=NULL WHERE id=:i").param("i", u.id()).update();
            cost = cost.add(u.cost());
        }
        if (restock) {
            ledger = engine.post(new Posting(loc, variantId, null, Type.SALE_RETURN, BigDecimal.valueOf(list.size()), unitCost, null, "SALE_RETURN", creditNote, null, null, access.currentUserId(), null), true).ledgerId();
        }
        return ledger;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public long writeOffUnits(UUID loc, UUID variantId, List<String> serials, String reason) {
        Kind k = kindOf(variantId); List<String> list = clean(k, serials);
        for (String s : list) {
            int n = jdbc.sql("UPDATE serial_unit SET status='WRITTEN_OFF', location_id=NULL WHERE entity_id=:e AND variant_id=:v AND serial=:s AND status='IN_STOCK' AND location_id=:l")
                    .param("e", entity.currentEntityId()).param("v", variantId).param("s", s).param("l", loc).update();
            if (n == 0) throw new Errors.Conflict("Serial " + s + " is not in stock at this location.");
        }
        return engine.post(new Posting(loc, variantId, null, Type.WRITE_OFF, BigDecimal.valueOf(list.size()).negate(), null, reason, "MANUAL", null, null, null, access.currentUserId(), null), true).ledgerId();
    }

    public SerialOut lookup(String serial) {
        access.requireAnywhere("serial.read");
        return jdbc.sql("""
                SELECT u.id, u.serial, u.variant_id, v.sku::text, p.name, u.status, u.location_id, u.cost, s.invoice_no, u.sold_at, u.warranty_until
                FROM serial_unit u JOIN product_variant v ON v.id = u.variant_id JOIN product p ON p.id = v.product_id
                LEFT JOIN sale_line sl ON sl.id = u.sale_line_id LEFT JOIN sale s ON s.id = sl.sale_id WHERE u.entity_id = :e AND u.serial = :s""")
                .param("e", entity.currentEntityId()).param("s", serial.trim().toUpperCase(Locale.ROOT))
                .query((rs, n) -> { LocalDate w = rs.getObject(11, LocalDate.class);
                    String ws = w == null ? "NO_WARRANTY_RECORDED" : (w.isBefore(LocalDate.now()) ? "EXPIRED" : "IN_WARRANTY");
                    return new SerialOut(rs.getObject(1, UUID.class), rs.getString(2), rs.getObject(3, UUID.class), rs.getString(4), rs.getString(5), rs.getString(6), rs.getObject(7, UUID.class), rs.getBigDecimal(8), rs.getString(9),
                        rs.getTimestamp(10) == null ? null : rs.getTimestamp(10).toInstant(), w, ws); }).optional().orElseThrow(() -> new Errors.NotFound("No unit with that serial."));
    }

    @Transactional
    public Map<String, Object> receive(SerialReceiveIn in) {
        access.requireAt("inventory.opening", in.locationId());
        long ledger = receiveUnits(in.locationId(), in.variantId(), in.serials(), in.unitCost(), Type.OPENING, "MANUAL", null, null);
        accounting.post(new AccountingService.Entry(LocalDate.now(), in.locationId(), "STOCK", Long.toString(ledger), "opening serial stock", List.of(
                Line.dr(AccountingService.INVENTORY, in.unitCost().multiply(BigDecimal.valueOf(in.serials().size())).setScale(2, java.math.RoundingMode.HALF_UP)),
                Line.cr(AccountingService.EQUITY, in.unitCost().multiply(BigDecimal.valueOf(in.serials().size())).setScale(2, java.math.RoundingMode.HALF_UP)))));
        audit.record("SERIAL_RECEIVED", "stock_ledger", Long.toString(ledger), in.locationId(), Map.of("units", in.serials().size()));
        return Map.of("ledgerId", ledger, "units", in.serials().size());
    }
}
