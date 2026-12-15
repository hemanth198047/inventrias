package com.abhis.retail.api;

import com.abhis.retail.common.Errors;
import com.abhis.retail.inventory.InventoryEngine;
import com.abhis.retail.inventory.InventoryEngine.Posting;
import com.abhis.retail.inventory.InventoryEngine.Type;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.net.http.HttpResponse;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class InventoryIT extends AbstractApiIT {
    @Autowired InventoryEngine engine;
    @Autowired TransactionTemplate tx;

    static UUID locA, locB, variantPlain, variantBatch, variantFrac;
    static String entity;

    static String q(String sql) throws Exception { try (Connection c = db(); Statement s = c.createStatement(); ResultSet rs = s.executeQuery(sql)) { rs.next(); return rs.getString(1); } }
    static void x(String sql) throws Exception { try (Connection c = db(); Statement s = c.createStatement()) { s.execute(sql); } }
    static BigDecimal bd(String s) { return new BigDecimal(s); }

    String product(Client c, String sku, String tracking, boolean expiry, String uom) throws Exception {
        String body = "{\"name\":\"" + sku + " item\",\"itemType\":\"STOCKED\",\"trackingMode\":\"" + tracking + "\",\"expiryTracked\":" + expiry + ",\"baseUom\":\"" + uom + "\","
                + "\"variants\":[{\"sku\":\"" + sku + "\",\"standardMrp\":100,\"standardSellingPrice\":90}]}";
        var r = c.post("/api/catalogue/products", body);
        assertEquals(201, r.statusCode(), r.body());
        int i = r.body().indexOf("\"variants\":[{\"id\":\"");
        return r.body().substring(i + 19, i + 19 + 36);
    }
    String move(UUID loc, UUID var, String type, String qty, String cost, String reason, String extra) {
        return "{\"locationId\":\"" + loc + "\",\"variantId\":\"" + var + "\",\"type\":\"" + type + "\",\"quantity\":" + qty
                + (cost == null ? "" : ",\"unitCost\":" + cost) + (reason == null ? "" : ",\"reason\":\"" + reason + "\"") + (extra == null ? "" : "," + extra) + "}";
    }
    void assertReconciled() throws Exception {
        assertEquals("0", q("SELECT count(*) FROM v_stock_reconciliation WHERE on_hand <> ledger_qty"), "balance must equal ledger sum");
    }

    @Test @Order(1) void setup() throws Exception {
        Client o = new Client(); o.login("owner", OWNER_PW);
        entity = q("SELECT id FROM org_entity LIMIT 1");
        x("INSERT INTO location(entity_id, code, name, location_type) VALUES ('" + entity + "','INV-A','Inventory A','STORE'),('" + entity + "','INV-B','Inventory B','STORE')");
        locA = UUID.fromString(q("SELECT id FROM location WHERE code='INV-A'")); locB = UUID.fromString(q("SELECT id FROM location WHERE code='INV-B'"));
        variantPlain = UUID.fromString(product(o, "INV-PLAIN", "NONE", false, "PCS"));
        variantBatch = UUID.fromString(product(o, "INV-BATCH", "BATCH", true, "PCS"));
        variantFrac = UUID.fromString(product(o, "INV-KG", "NONE", false, "KG"));
    }

    @Test @Order(2) void openingStockNeedsCostAndPostsToLedger() throws Exception {
        Client o = new Client(); o.login("owner", OWNER_PW);
        assertEquals(422, o.post("/api/inventory/movements", move(locA, variantPlain, "OPENING", "10", null, null, null)).statusCode(), "opening needs a cost");
        var r = o.post("/api/inventory/movements", move(locA, variantPlain, "OPENING", "10", "50", null, "\"idempotencyKey\":\"open-1\""));
        assertEquals(201, r.statusCode(), r.body());
        var again = o.post("/api/inventory/movements", move(locA, variantPlain, "OPENING", "10", "50", null, "\"idempotencyKey\":\"open-1\""));
        assertTrue(again.body().contains("\"duplicate\":true"), "replaying the same request key must not double-post");
        assertEquals("10.000", q("SELECT on_hand FROM stock_balance WHERE location_id='" + locA + "' AND variant_id='" + variantPlain + "'"));
        assertEquals(422, o.post("/api/inventory/movements", move(locA, variantPlain, "OPENING", "-1", "50", null, null)).statusCode());
        assertReconciled();
    }

    @Test @Order(3) void cannotOversellAndAdjustmentsNeedReason() throws Exception {
        Client o = new Client(); o.login("owner", OWNER_PW);
        assertEquals(422, o.post("/api/inventory/movements", move(locA, variantPlain, "WRITE_OFF", "1", null, null, null)).statusCode(), "reason required");
        var over = o.post("/api/inventory/movements", move(locA, variantPlain, "WRITE_OFF", "11", null, "damaged in transit", null));
        assertEquals(409, over.statusCode()); assertTrue(over.body().contains("Not enough stock"));
        assertEquals(201, o.post("/api/inventory/movements", move(locA, variantPlain, "WRITE_OFF", "2", null, "damaged in transit", null)).statusCode());
        assertEquals("8.000", q("SELECT on_hand FROM stock_balance WHERE location_id='" + locA + "' AND variant_id='" + variantPlain + "'"));
        assertEquals(422, o.post("/api/inventory/movements", move(locA, variantPlain, "OPENING", "1.5", "5", null, null)).statusCode(), "PCS cannot be fractional");
        assertReconciled();
    }

    @Test @Order(4) void fractionalUnitsWorkForKg() throws Exception {
        Client o = new Client(); o.login("owner", OWNER_PW);
        assertEquals(201, o.post("/api/inventory/movements", move(locA, variantFrac, "OPENING", "60", "40", null, null)).statusCode());
        assertEquals(201, o.post("/api/inventory/movements", move(locA, variantFrac, "ADJUSTMENT", "-0.250", null, "sample opened", null)).statusCode());
        assertEquals("59.750", q("SELECT on_hand FROM stock_balance WHERE variant_id='" + variantFrac + "'"));
        assertEquals(422, o.post("/api/inventory/movements", move(locA, variantFrac, "ADJUSTMENT", "-0.0001", null, "too fine", null)).statusCode());
    }

    @Test @Order(5) void fifoAndAverageValuationDivergeCorrectly() throws Exception {
        // Opening 8 left @50 from earlier tests. Receive 10 @70 -> avg = (8*50+10*70)/18 = 61.1111; sell 12 FIFO: 8@50 + 4@70 consumed.
        tx.executeWithoutResult(s -> engine.post(new Posting(locA, variantPlain, null, Type.PURCHASE_RECEIPT, bd("10"), bd("70"), null, "TEST", "GRN-1", null, "grn-1", null, null)));
        assertEquals("61.1111", q("SELECT avg_cost FROM stock_balance WHERE variant_id='" + variantPlain + "'"));
        tx.executeWithoutResult(s -> engine.post(new Posting(locA, variantPlain, null, Type.SALE, bd("-12"), null, null, "TEST", "S-1", null, "sale-1", null, null)));
        assertEquals("6.000", q("SELECT on_hand FROM stock_balance WHERE variant_id='" + variantPlain + "'"));
        assertEquals("420.00", q("SELECT round(sum(qty_remaining*unit_cost),2) FROM stock_layer WHERE variant_id='" + variantPlain + "'"), "FIFO: 6 units left at 70");
        assertEquals("366.67", q("SELECT round(on_hand*avg_cost,2) FROM stock_balance WHERE variant_id='" + variantPlain + "'"), "average: 6 x 61.1111");
        assertEquals("61.1111", q("SELECT unit_cost FROM stock_ledger WHERE idempotency_key='sale-1'"), "sale leaves at the average cost");
        assertReconciled();
    }

    @Test @Order(6) void lastUnitCannotBeSoldTwiceUnderConcurrency() throws Exception {
        tx.executeWithoutResult(s -> engine.post(new Posting(locB, variantPlain, null, Type.OPENING, bd("5"), bd("10"), null, "TEST", null, null, "conc-open", null, null)));
        int threads = 24; ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch go = new CountDownLatch(1); AtomicInteger ok = new AtomicInteger(), refused = new AtomicInteger(), other = new AtomicInteger();
        List<Future<?>> fs = new ArrayList<>();
        for (int i = 0; i < threads; i++) {
            final int n = i;
            fs.add(pool.submit(() -> {
                try { go.await();
                    tx.executeWithoutResult(s -> engine.post(new Posting(locB, variantPlain, null, Type.SALE, bd("-1"), null, null, "TEST", "C-" + n, null, "conc-" + n, null, null)));
                    ok.incrementAndGet();
                } catch (Errors.Conflict e) { refused.incrementAndGet(); } catch (Throwable t) { other.incrementAndGet(); t.printStackTrace(); }
                return null;
            }));
        }
        go.countDown(); for (Future<?> f : fs) f.get(60, TimeUnit.SECONDS); pool.shutdown();
        assertEquals(5, ok.get(), "exactly the 5 units on hand can be sold");
        assertEquals(threads - 5, refused.get());
        assertEquals(0, other.get());
        assertEquals("0.000", q("SELECT on_hand FROM stock_balance WHERE location_id='" + locB + "' AND variant_id='" + variantPlain + "'"));
        assertEquals("0.000", q("SELECT coalesce(sum(qty_remaining),0) FROM stock_layer WHERE location_id='" + locB + "' AND variant_id='" + variantPlain + "'"));
        assertReconciled();
    }

    @Test @Order(7) void reversalRestoresStockOnceAndOnlyIfUnused() throws Exception {
        Client o = new Client(); o.login("owner", OWNER_PW);
        var w = o.post("/api/inventory/movements", move(locA, variantPlain, "WRITE_OFF", "1", null, "dropped", null));
        String id = json(w.body(), "ledgerId");
        String before = q("SELECT on_hand FROM stock_balance WHERE location_id='" + locA + "' AND variant_id='" + variantPlain + "'");
        assertEquals(422, o.post("/api/inventory/movements/" + id + "/reverse", "{\"reason\":\"x\"}").statusCode(), "reason required");
        assertEquals(201, o.post("/api/inventory/movements/" + id + "/reverse", "{\"reason\":\"found it again\"}").statusCode());
        assertEquals(new BigDecimal(before).add(BigDecimal.ONE).toPlainString().replaceAll("^(\\d+)$", "$1.000"), q("SELECT on_hand FROM stock_balance WHERE location_id='" + locA + "' AND variant_id='" + variantPlain + "'"));
        assertEquals(409, o.post("/api/inventory/movements/" + id + "/reverse", "{\"reason\":\"again please\"}").statusCode(), "second reversal refused");
        // reversing a receipt whose stock has been partly sold is refused
        String grn = q("SELECT id FROM stock_ledger WHERE idempotency_key='grn-1'");
        assertEquals(409, o.post("/api/inventory/movements/" + grn + "/reverse", "{\"reason\":\"wrong supplier\"}").statusCode());
        assertReconciled();
    }

    @Test @Order(8) void ledgerCannotBeEditedOrDeletedAtDatabaseLevel() throws Exception {
        try (Connection c = db(); Statement s = c.createStatement()) {
            assertThrows(java.sql.SQLException.class, () -> s.execute("UPDATE stock_ledger SET quantity_delta = 99"));
            assertThrows(java.sql.SQLException.class, () -> s.execute("DELETE FROM stock_ledger"));
            assertThrows(java.sql.SQLException.class, () -> s.execute("TRUNCATE stock_ledger"));
            assertThrows(java.sql.SQLException.class, () -> s.execute("UPDATE stock_balance SET on_hand = -1"), "negative balance refused by CHECK");
        }
    }

    @Test @Order(9) void batchAndExpiryRules() throws Exception {
        Client o = new Client(); o.login("owner", OWNER_PW);
        assertEquals(422, o.post("/api/inventory/movements", move(locA, variantBatch, "OPENING", "5", "20", null, null)).statusCode(), "batch required");
        String expired = ",\"newBatch\":{\"batchNo\":\"OLD\",\"expiryDate\":\"2020-01-01\"}";
        assertEquals(422, o.post("/api/inventory/movements", move(locA, variantBatch, "OPENING", "5", "20", null, expired.substring(1))).statusCode(), "expired batch refused");
        String noExpiry = "\"newBatch\":{\"batchNo\":\"B1\"}";
        assertEquals(422, o.post("/api/inventory/movements", move(locA, variantBatch, "OPENING", "5", "20", null, noExpiry)).statusCode(), "expiring item needs expiry date");
        String good = "\"newBatch\":{\"batchNo\":\"B1\",\"expiryDate\":\"2099-01-01\",\"mrp\":100}";
        assertEquals(201, o.post("/api/inventory/movements", move(locA, variantBatch, "OPENING", "5", "20", null, good)).statusCode());
        assertEquals(201, o.post("/api/inventory/movements", move(locA, variantBatch, "OPENING", "3", "22", null, good)).statusCode());
        assertEquals("1", q("SELECT count(*) FROM batch WHERE variant_id='" + variantBatch + "'"), "same batch number+MRP is reused, not duplicated");
        assertEquals("8.000", q("SELECT on_hand FROM stock_balance WHERE variant_id='" + variantBatch + "'"));
        assertEquals(422, o.post("/api/inventory/movements", move(locA, variantPlain, "OPENING", "1", "5", null, good)).statusCode(), "batch on a non-batch item refused");
    }

    @Test @Order(10) void reservationsProtectStockFromOtherSales() throws Exception {
        Client o = new Client(); o.login("owner", OWNER_PW);
        String stockBefore = q("SELECT on_hand FROM stock_balance WHERE location_id='" + locA + "' AND variant_id='" + variantPlain + "'");
        BigDecimal onHand = bd(stockBefore);
        var res = o.post("/api/inventory/reservations", "{\"locationId\":\"" + locA + "\",\"variantId\":\"" + variantPlain + "\",\"quantity\":" + onHand.subtract(BigDecimal.ONE) + "}");
        assertEquals(201, res.statusCode(), res.body());
        String rid = json(res.body(), "id");
        var blocked = o.post("/api/inventory/movements", move(locA, variantPlain, "WRITE_OFF", "2", null, "should be blocked", null));
        assertEquals(409, blocked.statusCode(), blocked.body()); assertTrue(blocked.body().contains("reserved"));
        assertEquals(409, o.post("/api/inventory/reservations", "{\"locationId\":\"" + locA + "\",\"variantId\":\"" + variantPlain + "\",\"quantity\":2}").statusCode());
        assertEquals(409, o.post("/api/catalogue/products/" + q("SELECT product_id FROM product_variant WHERE id='" + variantPlain + "'") + "/lifecycle", "{\"to\":\"ARCHIVED\",\"version\":0}").statusCode());
        assertEquals(200, o.post("/api/inventory/reservations/" + rid + "/release", "{}").statusCode());
        assertEquals(201, o.post("/api/inventory/movements", move(locA, variantPlain, "WRITE_OFF", "2", null, "now allowed", null)).statusCode());
        assertEquals("0.000", q("SELECT reserved FROM stock_balance WHERE location_id='" + locA + "' AND variant_id='" + variantPlain + "'"));
        assertReconciled();
    }

    @Test @Order(11) void locationScopeIsEnforcedForReadsAndWrites() throws Exception {
        UUID uid = UUID.randomUUID();
        x("INSERT INTO app_user(id, username, display_name, password_hash, must_change_password) VALUES ('" + uid + "','whA','Warehouse A','" + new BCryptPasswordEncoder(4).encode(SHOP_PW) + "', false)");
        x("INSERT INTO user_role_assignment(user_id, role_id, location_id) SELECT '" + uid + "', r.id, '" + locA + "' FROM role r WHERE r.code='WAREHOUSE'");
        Client w = new Client(); assertEquals(200, w.login("whA", SHOP_PW).statusCode());
        assertEquals(200, w.get("/api/inventory/stock?locationId=" + locA).statusCode());
        assertEquals(403, w.get("/api/inventory/stock?locationId=" + locB).statusCode());
        String all = w.get("/api/inventory/stock").body();
        assertFalse(all.contains(locB.toString()), "unscoped listing silently limited to permitted locations");
        assertEquals(201, w.post("/api/inventory/movements", move(locA, variantPlain, "ADJUSTMENT", "1", null, "recount", null)).statusCode());
        assertEquals(403, w.post("/api/inventory/movements", move(locB, variantPlain, "ADJUSTMENT", "1", null, "recount", null)).statusCode());
        assertEquals(403, w.post("/api/inventory/movements/" + q("SELECT max(id) FROM stock_ledger") + "/reverse", "{\"reason\":\"not allowed\"}").statusCode(), "warehouse has no reverse permission");
    }

    @Test @Order(12) void stockListShowsBothValuations() throws Exception {
        Client o = new Client(); o.login("owner", OWNER_PW);
        HttpResponse<String> r = o.get("/api/inventory/stock?locationId=" + locA + "&q=INV-PLAIN");
        assertEquals(200, r.statusCode());
        assertTrue(r.body().contains("valueFifo") && r.body().contains("valueAvg") && r.body().contains("available"));
        assertEquals(200, o.get("/api/inventory/ledger?variantId=" + variantPlain).statusCode());
    }
}
