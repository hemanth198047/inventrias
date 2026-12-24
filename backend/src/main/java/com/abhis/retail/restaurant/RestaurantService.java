package com.abhis.retail.restaurant;

import com.abhis.retail.audit.AuditService;
import com.abhis.retail.common.DocumentNumbers;
import com.abhis.retail.common.EntityContext;
import com.abhis.retail.common.Errors;
import com.abhis.retail.identity.AccessService;
import com.abhis.retail.sales.SaleService;
import com.abhis.retail.sales.SalesDtos.*;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.*;

/**
 * Table service. Exists only when retail.features.restaurant=true (off by default).
 * A KOT is the running order for one table; billing turns the items that were not voided into a normal sale, so tax, payments, tills and the books follow the retail rules.
 * Known limitation: menu items are catalogue items. Recipe-based ingredient depletion is not automatic; use stocked items, or a BOM assembly, for what must reduce stock.
 */
@Service
@ConditionalOnProperty(name = "retail.features.restaurant", havingValue = "true")
public class RestaurantService {
    public record TableIn(@NotNull UUID locationId, @NotBlank @Pattern(regexp = "[A-Za-z0-9_-]{1,12}") String code, @Min(1) @Max(50) int seats) {}
    public record TableOut(UUID id, UUID locationId, String code, int seats, UUID openKotId, List<UUID> openKotIds) {}
    public record OpenIn(@NotNull UUID tableId) {}
    public record AddLineIn(@NotNull UUID variantId, @NotNull BigDecimal quantity, @Size(max = 200) String note) {}
    public record LineOut(UUID id, UUID variantId, String sku, String name, BigDecimal quantity, String note, String status, String voidReason) {}
    public record KotOut(UUID id, String number, String status, UUID tableId, String tableCode, UUID locationId, UUID saleId, List<LineOut> lines) {}
    public record StatusIn(@NotBlank String status) {}
    public record VoidIn(@NotBlank @Size(min = 3, max = 200) String reason) {}
    public record MoveIn(@NotNull UUID toTableId, Boolean merge) {}
    public record SplitItem(@NotNull UUID lineId, @NotNull BigDecimal quantity) {}
    public record SplitIn(UUID toTableId, @NotEmpty @Valid List<SplitItem> items) {}
    public record SplitOut(KotOut source, KotOut created) {}
    public record BillIn(@NotNull UUID shiftId, UUID customerId, @NotEmpty @Valid List<PaymentIn> payments) {}

    private static final Map<String, Set<String>> NEXT = Map.of("NEW", Set.of("PREPARING"), "PREPARING", Set.of("READY"), "READY", Set.of("SERVED"));

    private final JdbcClient jdbc; private final AccessService access; private final AuditService audit; private final EntityContext entity; private final DocumentNumbers numbers; private final SaleService sales;
    public RestaurantService(JdbcClient jdbc, AccessService access, AuditService audit, EntityContext entity, DocumentNumbers numbers, SaleService sales) { this.jdbc = jdbc; this.access = access; this.audit = audit; this.entity = entity; this.numbers = numbers; this.sales = sales; }

    @Transactional
    public TableOut createTable(TableIn in) {
        access.requireAt("kot.manage", in.locationId());
        UUID id = jdbc.sql("INSERT INTO dining_table(entity_id, location_id, code, seats) VALUES (:e,:l,:c,:s) RETURNING id").param("e", entity.currentEntityId()).param("l", in.locationId()).param("c", in.code()).param("s", in.seats()).query(UUID.class).single();
        return table(id);
    }
    public List<TableOut> tables(UUID locationId) {
        access.requireAt("kot.use", locationId);
        return jdbc.sql("SELECT id FROM dining_table WHERE entity_id = :e AND location_id = :l AND is_active ORDER BY code").param("e", entity.currentEntityId()).param("l", locationId).query(UUID.class).list().stream().map(this::table).toList();
    }
    private TableOut table(UUID id) {
        return jdbc.sql("SELECT t.id, t.location_id, t.code, t.seats, (SELECT k.id FROM kot k WHERE k.table_id = t.id AND k.status = 'OPEN' ORDER BY k.split_no LIMIT 1), (SELECT coalesce(array_agg(k.id ORDER BY k.split_no), '{}') FROM kot k WHERE k.table_id = t.id AND k.status = 'OPEN') FROM dining_table t WHERE t.id = :i AND t.entity_id = :e").param("i", id).param("e", entity.currentEntityId())
                .query((rs, n) -> new TableOut(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getString(3), rs.getInt(4), rs.getObject(5, UUID.class), java.util.Arrays.asList((UUID[]) rs.getArray(6).getArray()))).optional().orElseThrow(() -> new Errors.NotFound("Table not found."));
    }

    @Transactional
    public KotOut open(OpenIn in) {
        UUID e = entity.currentEntityId();
        var t = jdbc.sql("SELECT location_id FROM dining_table WHERE id = :i AND entity_id = :e AND is_active").param("i", in.tableId()).param("e", e).query(UUID.class).optional().orElseThrow(() -> new Errors.NotFound("Table not found."));
        access.requireAt("kot.use", t);
        UUID id = jdbc.sql("INSERT INTO kot(entity_id, location_id, table_id, number, created_by) VALUES (:e,:l,:t,:n,:u) RETURNING id")
                .param("e", e).param("l", t).param("t", in.tableId()).param("n", numbers.next(e, "KOT", LocalDate.now())).param("u", access.currentUserId()).query(UUID.class).single();   // unique index: one open order per table
        audit.record("KOT_OPENED", "kot", id.toString(), t, Map.of());
        return get(id);
    }

    @Transactional
    public KotOut addLine(UUID kotId, AddLineIn in) {
        var k = lockKot(kotId);
        access.requireAt("kot.use", k.location);
        if (!k.status.equals("OPEN")) throw new Errors.Conflict("This order is closed.");
        if (in.quantity().signum() <= 0 || in.quantity().scale() > 3) throw new Errors.Invalid("Quantity must be above zero with at most 3 decimals.");
        var v = jdbc.sql("SELECT p.lifecycle_state FROM product_variant v JOIN product p ON p.id = v.product_id WHERE v.id = :v AND v.entity_id = :e").param("v", in.variantId()).param("e", entity.currentEntityId()).query(String.class).optional().orElseThrow(() -> new Errors.NotFound("Item not found."));
        if (!v.equals("ACTIVE")) throw new Errors.Conflict("That item is not on the active menu.");
        jdbc.sql("INSERT INTO kot_line(kot_id, variant_id, quantity, note) VALUES (:k,:v,:q,:n)").param("k", kotId).param("v", in.variantId()).param("q", in.quantity()).param("n", in.note() == null ? "" : in.note().trim()).update();
        return get(kotId);
    }

    @Transactional
    public KotOut setLineStatus(UUID lineId, StatusIn in) {
        var l = jdbc.sql("SELECT l.kot_id, l.status, k.location_id, k.status FROM kot_line l JOIN kot k ON k.id = l.kot_id WHERE l.id = :i AND k.entity_id = :e FOR UPDATE OF l").param("i", lineId).param("e", entity.currentEntityId())
                .query((rs, n) -> new Object[]{rs.getObject(1, UUID.class), rs.getString(2), rs.getObject(3, UUID.class), rs.getString(4)}).optional().orElseThrow(() -> new Errors.NotFound("Item not found."));
        access.requireAt("kot.kitchen", (UUID) l[2]);
        if (!l[3].equals("OPEN")) throw new Errors.Conflict("This order is closed.");
        if (!NEXT.getOrDefault((String) l[1], Set.of()).contains(in.status())) throw new Errors.Conflict("An item cannot go from " + l[1] + " to " + in.status() + ".");
        jdbc.sql("UPDATE kot_line SET status = :s WHERE id = :i").param("s", in.status()).param("i", lineId).update();
        return get((UUID) l[0]);
    }

    /** Voiding something already being prepared costs food, so it needs the stronger permission. */
    @Transactional
    public KotOut voidLine(UUID lineId, VoidIn in) {
        var l = jdbc.sql("SELECT l.kot_id, l.status, k.location_id, k.status FROM kot_line l JOIN kot k ON k.id = l.kot_id WHERE l.id = :i AND k.entity_id = :e FOR UPDATE OF l").param("i", lineId).param("e", entity.currentEntityId())
                .query((rs, n) -> new Object[]{rs.getObject(1, UUID.class), rs.getString(2), rs.getObject(3, UUID.class), rs.getString(4)}).optional().orElseThrow(() -> new Errors.NotFound("Item not found."));
        access.requireAt("kot.use", (UUID) l[2]);
        if (!l[3].equals("OPEN")) throw new Errors.Conflict("This order is closed.");
        if (l[1].equals("VOID")) throw new Errors.Conflict("Already voided.");
        if (!l[1].equals("NEW")) access.requireAt("kot.void", (UUID) l[2]);
        jdbc.sql("UPDATE kot_line SET status = 'VOID', void_reason = :r WHERE id = :i").param("r", in.reason().trim()).param("i", lineId).update();
        audit.record("KOT_LINE_VOIDED", "kot_line", lineId.toString(), (UUID) l[2], Map.of("reason", in.reason().trim(), "was", (String) l[1]));
        return get((UUID) l[0]);
    }

    /** Bills the open order as an ordinary sale: same tax, price, payment and stock rules as the counter. */
    @Transactional
    public KotOut bill(UUID kotId, BillIn in) {
        var k = lockKot(kotId);
        access.requireAt("kot.use", k.location);
        if (!k.status.equals("OPEN")) throw new Errors.Conflict("This order is already closed.");
        Map<UUID, BigDecimal> qty = new LinkedHashMap<>();
        jdbc.sql("SELECT variant_id, quantity FROM kot_line WHERE kot_id = :k AND status <> 'VOID' ORDER BY created_at").param("k", kotId).query((rs, n) -> new Object[]{rs.getObject(1, UUID.class), rs.getBigDecimal(2)}).list()
                .forEach(r -> qty.merge((UUID) r[0], (BigDecimal) r[1], BigDecimal::add));
        if (qty.isEmpty()) throw new Errors.Invalid("There is nothing to bill; cancel the order instead.");
        var lines = qty.entrySet().stream().map(en -> new SaleLineIn(en.getKey(), en.getValue(), null, null, null, null, null)).toList();
        SaleOut sale = sales.create(new SaleIn(in.shiftId(), in.customerId(), lines, in.payments(), "kot:" + kotId, "Table order " + k.number));
        jdbc.sql("UPDATE kot SET status = 'BILLED', sale_id = :s WHERE id = :k").param("s", sale.id()).param("k", kotId).update();
        audit.record("KOT_BILLED", "kot", kotId.toString(), k.location, Map.of("invoice", sale.invoiceNo()));
        return get(kotId);
    }

    @Transactional
    public KotOut cancel(UUID kotId, VoidIn in) {
        var k = lockKot(kotId);
        access.requireAt("kot.void", k.location);
        if (!k.status.equals("OPEN")) throw new Errors.Conflict("This order is already closed.");
        jdbc.sql("UPDATE kot_line SET status = 'VOID', void_reason = :r WHERE kot_id = :k AND status <> 'VOID'").param("r", "Order cancelled: " + in.reason().trim()).param("k", kotId).update();
        jdbc.sql("UPDATE kot SET status = 'CANCELLED' WHERE id = :k").param("k", kotId).update();
        audit.record("KOT_CANCELLED", "kot", kotId.toString(), k.location, Map.of("reason", in.reason().trim()));
        return get(kotId);
    }

    private UUID targetTable(UUID tableId, UUID location) {
        var t = jdbc.sql("SELECT location_id FROM dining_table WHERE id = :i AND entity_id = :e AND is_active").param("i", tableId).param("e", entity.currentEntityId()).query(UUID.class).optional()
                .orElseThrow(() -> new Errors.NotFound("Table not found."));
        if (!t.equals(location)) throw new Errors.Invalid("Orders can only move between tables of the same location.");
        return tableId;
    }
    private int nextSplit(UUID tableId) { return jdbc.sql("SELECT coalesce(max(split_no) + 1, 0) FROM kot WHERE table_id = :t AND status = 'OPEN'").param("t", tableId).query(Integer.class).single(); }

    /**
     * Moves an open order to another table (the guests changed seats). If that table already has an open order the move is refused unless merge is set,
     * in which case the items join that order and this one is closed empty. Nothing is billed or lost either way.
     */
    @Transactional
    public KotOut move(UUID kotId, MoveIn in) {
        var k = lockKot(kotId);
        access.requireAt("kot.use", k.location);
        if (!k.status.equals("OPEN")) throw new Errors.Conflict("This order is closed.");
        UUID to = targetTable(in.toTableId(), k.location);
        UUID from = jdbc.sql("SELECT table_id FROM kot WHERE id = :k").param("k", kotId).query(UUID.class).single();
        if (from.equals(to)) throw new Errors.Invalid("The order is already on that table.");
        UUID main = jdbc.sql("SELECT id FROM kot WHERE table_id = :t AND status = 'OPEN' AND split_no = 0 FOR UPDATE").param("t", to).query(UUID.class).optional().orElse(null);
        if (main == null) {
            jdbc.sql("UPDATE kot SET table_id = :t, split_no = 0 WHERE id = :k").param("t", to).param("k", kotId).update();
            audit.record("KOT_MOVED", "kot", kotId.toString(), k.location, Map.of("to", to.toString()));
            return get(kotId);
        }
        if (!Boolean.TRUE.equals(in.merge())) throw new Errors.Conflict("That table already has an open order. Choose merge to put these items on it, or pick a free table.");
        jdbc.sql("UPDATE kot_line SET kot_id = :t WHERE kot_id = :s").param("t", main).param("s", kotId).update();
        jdbc.sql("UPDATE kot SET status = 'CANCELLED' WHERE id = :k").param("k", kotId).update();
        audit.record("KOT_MERGED", "kot", kotId.toString(), k.location, Map.of("into", main.toString()));
        return get(main);
    }

    /**
     * Splits chosen items (or part of a line's quantity) off an open order into a new open order, on the same table (a separate bill) or another free table.
     * Items keep their kitchen status; voided items cannot be moved. Both orders are then billed on their own.
     */
    @Transactional
    public SplitOut split(UUID kotId, SplitIn in) {
        var k = lockKot(kotId);
        access.requireAt("kot.use", k.location);
        if (!k.status.equals("OPEN")) throw new Errors.Conflict("This order is closed.");
        UUID e = entity.currentEntityId();
        UUID srcTable = jdbc.sql("SELECT table_id FROM kot WHERE id = :k").param("k", kotId).query(UUID.class).single();
        UUID to = in.toTableId() == null ? srcTable : targetTable(in.toTableId(), k.location);
        Set<UUID> seen = new HashSet<>();
        record Ln(UUID id, UUID variant, BigDecimal qty, String note, String status) {}
        List<Object[]> plan = new ArrayList<>();
        for (SplitItem it : in.items()) {
            if (!seen.add(it.lineId())) throw new Errors.Invalid("The same item is listed twice.");
            if (it.quantity().signum() <= 0 || it.quantity().stripTrailingZeros().scale() > 3) throw new Errors.Invalid("Quantity must be above zero with at most 3 decimals.");
            Ln l = jdbc.sql("SELECT id, variant_id, quantity, note, status FROM kot_line WHERE id = :i AND kot_id = :k FOR UPDATE").param("i", it.lineId()).param("k", kotId)
                    .query((rs, n) -> new Ln(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getBigDecimal(3), rs.getString(4), rs.getString(5))).optional().orElseThrow(() -> new Errors.Invalid("An item does not belong to this order."));
            if (l.status().equals("VOID")) throw new Errors.Invalid("A voided item cannot be moved.");
            if (it.quantity().compareTo(l.qty()) > 0) throw new Errors.Invalid("You cannot move more than the " + l.qty().stripTrailingZeros().toPlainString() + " on the order.");
            plan.add(new Object[]{l, it.quantity()});
        }
        UUID id = jdbc.sql("INSERT INTO kot(entity_id, location_id, table_id, number, split_no, split_from, created_by) VALUES (:e,:l,:t,:n,:s,:f,:u) RETURNING id")
                .param("e", e).param("l", k.location).param("t", to).param("n", numbers.next(e, "KOT", LocalDate.now())).param("s", nextSplit(to)).param("f", kotId).param("u", access.currentUserId()).query(UUID.class).single();
        for (Object[] p : plan) {
            Ln l = (Ln) p[0]; BigDecimal q = (BigDecimal) p[1];
            if (q.compareTo(l.qty()) == 0) jdbc.sql("UPDATE kot_line SET kot_id = :n WHERE id = :i").param("n", id).param("i", l.id()).update();
            else {
                jdbc.sql("UPDATE kot_line SET quantity = quantity - :q WHERE id = :i").param("q", q).param("i", l.id()).update();
                jdbc.sql("INSERT INTO kot_line(kot_id, variant_id, quantity, note, status) VALUES (:k,:v,:q,:n,:s)").param("k", id).param("v", l.variant()).param("q", q).param("n", l.note()).param("s", l.status()).update();
            }
        }
        audit.record("KOT_SPLIT", "kot", kotId.toString(), k.location, Map.of("newOrder", id.toString(), "items", plan.size()));
        return new SplitOut(get(kotId), get(id));
    }

    /** The kitchen display: every active item at the location that has not been served yet, oldest first. */
    public List<Map<String, Object>> kitchenBoard(UUID locationId) {
        access.requireAt("kot.kitchen", locationId);
        return jdbc.sql("""
                SELECT l.id, k.number, t.code, p.name, l.quantity, l.note, l.status, l.created_at FROM kot_line l JOIN kot k ON k.id = l.kot_id JOIN dining_table t ON t.id = k.table_id
                JOIN product_variant v ON v.id = l.variant_id JOIN product p ON p.id = v.product_id WHERE k.entity_id = :e AND k.location_id = :loc AND k.status = 'OPEN' AND l.status IN ('NEW','PREPARING','READY') ORDER BY l.created_at""")
                .param("e", entity.currentEntityId()).param("loc", locationId)
                .query((rs, n) -> { Map<String, Object> m = new LinkedHashMap<>(); m.put("lineId", rs.getObject(1, UUID.class)); m.put("kot", rs.getString(2)); m.put("table", rs.getString(3)); m.put("item", rs.getString(4)); m.put("quantity", rs.getBigDecimal(5)); m.put("note", rs.getString(6)); m.put("status", rs.getString(7)); m.put("at", rs.getTimestamp(8).toInstant()); return m; }).list();
    }

    public KotOut get(UUID id) {
        var h = jdbc.sql("SELECT k.number, k.status, k.table_id, t.code, k.location_id, k.sale_id FROM kot k JOIN dining_table t ON t.id = k.table_id WHERE k.id = :i AND k.entity_id = :e").param("i", id).param("e", entity.currentEntityId())
                .query((rs, n) -> new Object[]{rs.getString(1), rs.getString(2), rs.getObject(3, UUID.class), rs.getString(4), rs.getObject(5, UUID.class), rs.getObject(6, UUID.class)}).optional().orElseThrow(() -> new Errors.NotFound("Order not found."));
        access.requireAt("kot.use", (UUID) h[4]);
        var lines = jdbc.sql("SELECT l.id, l.variant_id, v.sku::text, p.name, l.quantity, l.note, l.status, l.void_reason FROM kot_line l JOIN product_variant v ON v.id = l.variant_id JOIN product p ON p.id = v.product_id WHERE l.kot_id = :k ORDER BY l.created_at, l.id").param("k", id)
                .query((rs, n) -> new LineOut(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getString(3), rs.getString(4), rs.getBigDecimal(5), rs.getString(6), rs.getString(7), rs.getString(8))).list();
        return new KotOut(id, (String) h[0], (String) h[1], (UUID) h[2], (String) h[3], (UUID) h[4], (UUID) h[5], lines);
    }

    private record Locked(String number, String status, UUID location) {}
    private Locked lockKot(UUID id) {
        return jdbc.sql("SELECT number, status, location_id FROM kot WHERE id = :i AND entity_id = :e FOR UPDATE").param("i", id).param("e", entity.currentEntityId())
                .query((rs, n) -> new Locked(rs.getString(1), rs.getString(2), rs.getObject(3, UUID.class))).optional().orElseThrow(() -> new Errors.NotFound("Order not found."));
    }
}
