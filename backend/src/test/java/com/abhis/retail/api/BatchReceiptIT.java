package com.abhis.retail.api;

import org.junit.jupiter.api.*;
import org.springframework.boot.test.context.SpringBootTest;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.LocalDate;

import static org.junit.jupiter.api.Assertions.*;

/** Receiving batch- and expiry-tracked goods against a purchase order, as the Purchasing screen does it. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class BatchReceiptIT extends AbstractApiIT {
    static String q(String sql) throws Exception { try (Connection c = db(); Statement s = c.createStatement(); ResultSet rs = s.executeQuery(sql)) { rs.next(); return rs.getString(1); } }
    static void x(String sql) throws Exception { try (Connection c = db(); Statement s = c.createStatement()) { s.execute(sql); } }
    Client owner() throws Exception { Client c = new Client(); assertEquals(200, c.login("owner", OWNER_PW).statusCode()); return c; }
    static String loc, supplier, variant, po, poLine;

    @Test @Order(1) void setup() throws Exception {
        String entity = q("SELECT id FROM org_entity LIMIT 1");
        x("INSERT INTO location(entity_id, code, name, location_type, state_code) VALUES ('" + entity + "','BAT-A','Batch A','STORE','29')");
        loc = q("SELECT id FROM location WHERE code='BAT-A'");
        x("INSERT INTO tax_class(code, name) VALUES ('BAT5','Batch test five')");
        String tc = q("SELECT id FROM tax_class WHERE code='BAT5'");
        x("INSERT INTO tax_rule(tax_class_id, gst_rate_pct, valid_from, source_reference) VALUES ('" + tc + "', 5, '2020-01-01', 'TEST FIXTURE - not a legal reference')");
        Client o = owner();
        var p = o.post("/api/catalogue/products", "{\"name\":\"Batch Biscuit\",\"itemType\":\"STOCKED\",\"trackingMode\":\"BATCH\",\"expiryTracked\":true,\"baseUom\":\"PCS\",\"taxClassId\":\"" + tc + "\",\"variants\":[{\"sku\":\"BAT-1\"}]}");
        assertEquals(201, p.statusCode(), p.body());
        int i = p.body().indexOf("\"variants\":[{\"id\":\""); variant = p.body().substring(i + 19, i + 55);
        var s = o.post("/api/purchasing/suppliers", "{\"code\":\"BATS\",\"name\":\"Batch supplier\",\"stateCode\":\"29\"}");
        supplier = json(s.body(), "id");
        var r = o.post("/api/purchasing/orders", "{\"locationId\":\"" + loc + "\",\"supplierId\":\"" + supplier + "\",\"lines\":[{\"variantId\":\"" + variant + "\",\"quantity\":60,\"unitCost\":10.00}]}");
        assertEquals(201, r.statusCode(), r.body());
        po = json(r.body(), "id"); int j = r.body().indexOf("\"lines\":[{\"id\":\""); poLine = r.body().substring(j + 16, j + 52);
        String ver = r.body().substring(r.body().lastIndexOf("\"version\":") + 10).replaceAll("[^0-9].*", "");
        assertEquals(200, o.post("/api/purchasing/orders/" + po + "/approve", "{\"version\":" + ver + "}").statusCode());
    }

    @Test @Order(2) void orderLinesTellTheScreenWhichItemsNeedBatchAndExpiry() throws Exception {
        var r = owner().get("/api/purchasing/orders/" + po);
        assertTrue(r.body().contains("\"trackingMode\":\"BATCH\"") && r.body().contains("\"expiryTracked\":true"), r.body());
    }

    String receipt(String batchJson, String qty, String key) {
        return "{\"locationId\":\"" + loc + "\",\"supplierId\":\"" + supplier + "\",\"poId\":\"" + po + "\",\"idempotencyKey\":\"" + key + "\",\"lines\":[{\"poLineId\":\"" + poLine + "\",\"variantId\":\"" + variant + "\",\"quantity\":" + qty + batchJson + "}]}";
    }

    @Test @Order(3) void receiptIsRefusedWithoutBatchOrWithoutExpiryOrAlreadyExpired() throws Exception {
        Client o = owner();
        assertEquals(422, o.post("/api/purchasing/receipts", receipt("", "10", "b-none")).statusCode(), "batch item needs a batch");
        var noExp = o.post("/api/purchasing/receipts", receipt(",\"newBatch\":{\"batchNo\":\"B1\"}", "10", "b-noexp"));
        assertEquals(422, noExp.statusCode()); assertTrue(noExp.body().contains("expiry date"), noExp.body());
        var old = o.post("/api/purchasing/receipts", receipt(",\"newBatch\":{\"batchNo\":\"B0\",\"expiryDate\":\"" + LocalDate.now().minusDays(1) + "\"}", "10", "b-old"));
        assertEquals(422, old.statusCode()); assertTrue(old.body().contains("expired"), old.body());
        var backwards = o.post("/api/purchasing/receipts", receipt(",\"newBatch\":{\"batchNo\":\"B9\",\"mfgDate\":\"" + LocalDate.now().plusDays(5) + "\",\"expiryDate\":\"" + LocalDate.now().plusDays(1) + "\"}", "10", "b-back"));
        assertEquals(422, backwards.statusCode());
        assertEquals("0", q("SELECT count(*) FROM goods_receipt WHERE po_id = '" + po + "'"), "nothing was written by the refused attempts");
    }

    @Test @Order(4) void batchReceiptPostsStockToThatBatchAndSecondBatchIsSeparate() throws Exception {
        Client o = owner();
        String exp1 = LocalDate.now().plusMonths(6).toString(), exp2 = LocalDate.now().plusMonths(9).toString();
        var a = o.post("/api/purchasing/receipts", receipt(",\"newBatch\":{\"batchNo\":\"B1\",\"expiryDate\":\"" + exp1 + "\"}", "25", "b-ok1"));
        assertEquals(201, a.statusCode(), a.body());
        var b = o.post("/api/purchasing/receipts", receipt(",\"newBatch\":{\"batchNo\":\"B2\",\"expiryDate\":\"" + exp2 + "\"}", "20", "b-ok2"));
        assertEquals(201, b.statusCode(), b.body());
        assertEquals("25.000", q("SELECT on_hand FROM stock_balance sb JOIN batch bt ON bt.id = sb.batch_id WHERE bt.batch_no='B1' AND sb.variant_id='" + variant + "'"));
        assertEquals("20.000", q("SELECT on_hand FROM stock_balance sb JOIN batch bt ON bt.id = sb.batch_id WHERE bt.batch_no='B2' AND sb.variant_id='" + variant + "'"));
        assertEquals(exp1, q("SELECT expiry_date FROM batch WHERE batch_no='B1' AND variant_id='" + variant + "'"));
        // same key replays safely and does not double the stock
        var replay = o.post("/api/purchasing/receipts", receipt(",\"newBatch\":{\"batchNo\":\"B1\",\"expiryDate\":\"" + exp1 + "\"}", "25", "b-ok1"));
        assertTrue(replay.statusCode() == 200 || replay.statusCode() == 201, replay.body());
        assertEquals("25.000", q("SELECT on_hand FROM stock_balance sb JOIN batch bt ON bt.id = sb.batch_id WHERE bt.batch_no='B1' AND sb.variant_id='" + variant + "'"));
        // an existing batch with a different expiry is refused rather than silently changed
        var clash = o.post("/api/purchasing/receipts", receipt(",\"newBatch\":{\"batchNo\":\"B1\",\"expiryDate\":\"" + exp2 + "\"}", "5", "b-clash"));
        assertEquals(409, clash.statusCode(), clash.body());
    }

    /** Regression: a batch with no expiry date used to be refused as "does not belong to this item", even for items that do not expire. */
    @Test @Order(5) void batchItemThatDoesNotExpireAcceptsABatchWithoutADate() throws Exception {
        Client o = owner();
        var p = o.post("/api/catalogue/products", "{\"name\":\"Batch Soap\",\"itemType\":\"STOCKED\",\"trackingMode\":\"BATCH\",\"expiryTracked\":false,\"baseUom\":\"PCS\",\"variants\":[{\"sku\":\"BAT-2\"}]}");
        assertEquals(201, p.statusCode(), p.body());
        int i = p.body().indexOf("\"variants\":[{\"id\":\""); String v = p.body().substring(i + 19, i + 55);
        var r = o.post("/api/inventory/movements", "{\"locationId\":\"" + loc + "\",\"variantId\":\"" + v + "\",\"type\":\"OPENING\",\"quantity\":7,\"unitCost\":5.00,\"newBatch\":{\"batchNo\":\"LOT-1\"}}");
        assertEquals(201, r.statusCode(), r.body());
        assertEquals("7.000", q("SELECT on_hand FROM stock_balance sb JOIN batch bt ON bt.id = sb.batch_id WHERE bt.batch_no='LOT-1' AND sb.variant_id='" + v + "'"));
    }
}
