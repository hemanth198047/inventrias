package com.abhis.retail.api;

import org.junit.jupiter.api.*;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

import java.net.http.HttpResponse;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.*;
import java.util.concurrent.*;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class ProcurementIT extends AbstractApiIT {
    static String q(String sql) throws Exception { try (Connection c = db(); Statement s = c.createStatement(); ResultSet rs = s.executeQuery(sql)) { rs.next(); return rs.getString(1); } }
    static void x(String sql) throws Exception { try (Connection c = db(); Statement s = c.createStatement()) { s.execute(sql); } }

    static String loc, supplierIn, supplierOut, variant, variant2, taxClass, po, poLine, grn, grnLine, bill;

    Client owner() throws Exception { Client c = new Client(); c.login("owner", OWNER_PW); return c; }
    String id(String body, String key) { return json(body, key); }

    @Test @Order(1) void setup() throws Exception {
        String entity = q("SELECT id FROM org_entity LIMIT 1");
        x("INSERT INTO location(entity_id, code, name, location_type, state_code) VALUES ('" + entity + "','PRC-A','Procurement A','STORE','29')");
        loc = q("SELECT id FROM location WHERE code='PRC-A'");
        x("INSERT INTO tax_class(code, name) VALUES ('PRC5','Test five percent')");
        taxClass = q("SELECT id FROM tax_class WHERE code='PRC5'");
        x("INSERT INTO tax_rule(tax_class_id, gst_rate_pct, valid_from, source_reference) VALUES ('" + taxClass + "', 5, '2020-01-01', 'TEST FIXTURE - not a legal reference')");
        Client o = owner();
        for (String sku : new String[]{"PRC-1", "PRC-2"}) {
            var r = o.post("/api/catalogue/products", "{\"name\":\"" + sku + "\",\"itemType\":\"STOCKED\",\"trackingMode\":\"NONE\",\"baseUom\":\"PCS\",\"taxClassId\":\"" + taxClass + "\",\"variants\":[{\"sku\":\"" + sku + "\"}]}");
            assertEquals(201, r.statusCode(), r.body());
            int i = r.body().indexOf("\"variants\":[{\"id\":\""); String vid = r.body().substring(i + 19, i + 55);
            if (sku.equals("PRC-1")) variant = vid; else variant2 = vid;
        }
        var s1 = o.post("/api/purchasing/suppliers", "{\"code\":\"SUP1\",\"name\":\"In-state supplier\",\"stateCode\":\"29\",\"gstin\":\"29ABCDE1234F1Z5\",\"paymentTermsDays\":15}");
        assertEquals(201, s1.statusCode(), s1.body()); supplierIn = id(s1.body(), "id");
        var s2 = o.post("/api/purchasing/suppliers", "{\"code\":\"SUP2\",\"name\":\"Other-state supplier\",\"stateCode\":\"27\"}");
        assertEquals(201, s2.statusCode(), s2.body()); supplierOut = id(s2.body(), "id");
    }

    @Test @Order(2) void supplierValidation() throws Exception {
        Client o = owner();
        assertEquals(422, o.post("/api/purchasing/suppliers", "{\"code\":\"BAD\",\"name\":\"Bad\",\"stateCode\":\"27\",\"gstin\":\"29ABCDE1234F1Z5\"}").statusCode(), "GSTIN state prefix must match state");
        assertEquals(409, o.post("/api/purchasing/suppliers", "{\"code\":\"SUP9\",\"name\":\"Dup gstin\",\"stateCode\":\"29\",\"gstin\":\"29ABCDE1234F1Z5\"}").statusCode(), "duplicate GSTIN refused");
        assertEquals(422, o.post("/api/purchasing/suppliers", "{\"code\":\"SUP8\",\"name\":\"Bad format\",\"stateCode\":\"29\",\"gstin\":\"NOTAGSTIN\"}").statusCode());
    }

    @Test @Order(3) void purchaseOrderTaxIsComputedPerPlaceOfSupply() throws Exception {
        Client o = owner();
        var r = o.post("/api/purchasing/orders", "{\"locationId\":\"" + loc + "\",\"supplierId\":\"" + supplierIn + "\",\"lines\":[{\"variantId\":\"" + variant + "\",\"quantity\":100,\"unitCost\":10.00}]}");
        assertEquals(201, r.statusCode(), r.body());
        assertTrue(r.body().contains("\"grandTotal\":1050.00"), r.body()); assertTrue(r.body().contains("\"status\":\"DRAFT\""));
        po = id(r.body(), "id"); poLine = r.body().substring(r.body().indexOf("\"lines\":[{\"id\":\"") + 16, r.body().indexOf("\"lines\":[{\"id\":\"") + 52);
        assertTrue(r.body().contains("PO/" ));
        var dupItem = o.post("/api/purchasing/orders", "{\"locationId\":\"" + loc + "\",\"supplierId\":\"" + supplierIn + "\",\"lines\":[{\"variantId\":\"" + variant + "\",\"quantity\":1,\"unitCost\":1},{\"variantId\":\"" + variant + "\",\"quantity\":1,\"unitCost\":1}]}");
        assertEquals(422, dupItem.statusCode());
    }

    @Test @Order(4) void cannotReceiveBeforeApprovalThenPartialAndOverReceipt() throws Exception {
        Client o = owner();
        String body = "{\"locationId\":\"" + loc + "\",\"supplierId\":\"" + supplierIn + "\",\"poId\":\"" + po + "\",\"supplierRef\":\"CH-1\",\"lines\":[{\"poLineId\":\"" + poLine + "\",\"variantId\":\"" + variant + "\",\"quantity\":60}],\"charges\":[{\"kind\":\"FREIGHT\",\"amount\":100.00}],\"idempotencyKey\":\"grn-key-1\"}";
        assertEquals(409, o.post("/api/purchasing/receipts", body).statusCode(), "draft order cannot be received");
        var cur = o.get("/api/purchasing/orders/" + po).body();
        String ver = cur.substring(cur.lastIndexOf("\"version\":") + 10).replaceAll("[^0-9].*", "");
        var ap = o.post("/api/purchasing/orders/" + po + "/approve", "{\"version\":" + ver + "}");
        assertEquals(200, ap.statusCode(), ap.body());
        var r = o.post("/api/purchasing/receipts", body);
        assertEquals(201, r.statusCode(), r.body());
        grn = id(r.body(), "id"); grnLine = r.body().substring(r.body().indexOf("\"lines\":[{\"id\":\"") + 16, r.body().indexOf("\"lines\":[{\"id\":\"") + 52);
        assertTrue(r.body().contains("\"landedUnitCost\":11.6667"), "(60x10 + 100 freight)/60 = 11.6667: " + r.body());
        assertEquals("60.000", q("SELECT on_hand FROM stock_balance WHERE variant_id='" + variant + "'"));
        assertEquals("11.6667", q("SELECT avg_cost FROM stock_balance WHERE variant_id='" + variant + "'"));
        assertEquals("PARTIALLY_RECEIVED", q("SELECT status FROM purchase_order WHERE id='" + po + "'"));
        var replay = o.post("/api/purchasing/receipts", body);
        assertEquals(grn, id(replay.body(), "id"), "same key replays the same receipt");
        assertEquals("60.000", q("SELECT on_hand FROM stock_balance WHERE variant_id='" + variant + "'"), "no double posting");
        String over = body.replace("\"quantity\":60", "\"quantity\":41").replace("grn-key-1", "grn-key-2").replace(",\"charges\":[{\"kind\":\"FREIGHT\",\"amount\":100.00}]", "");
        assertEquals(409, o.post("/api/purchasing/receipts", over).statusCode(), "40 remain; 41 exceeds the order");
    }

    @Test @Order(5) void billMatchingFlagsPriceVarianceAndBlocksDuplicates() throws Exception {
        Client o = owner();
        String ok = "{\"supplierId\":\"" + supplierIn + "\",\"locationId\":\"" + loc + "\",\"grnId\":\"" + grn + "\",\"supplierBillNo\":\"INV-100\",\"billDate\":\"" + java.time.LocalDate.now() + "\",\"lines\":[{\"grnLineId\":\"" + grnLine + "\",\"quantity\":60,\"unitPrice\":11.00}]}";
        var r = o.post("/api/purchasing/bills", ok);
        assertEquals(201, r.statusCode(), r.body());
        assertTrue(r.body().contains("\"matchStatus\":\"VARIANCE\""), "11.00 vs agreed 10.00 is 10% > 2% tolerance: " + r.body());
        bill = id(r.body(), "id");
        assertEquals(409, o.post("/api/purchasing/bills", ok.replace("INV-100", "inv-100")).statusCode(), "same supplier bill number (any case) refused");
        assertEquals(409, o.post("/api/purchasing/bills", ok.replace("INV-100", "INV-101")).statusCode(), "receipt line already billed");
        // 60 x 11.00 = 660.00 taxable, 5% = 33.00 -> total 693.00 (intra-state: CGST 16.50 + SGST 16.50)
        assertTrue(r.body().contains("\"total\":693.00"), r.body());
        assertTrue(r.body().contains("\"cgst\":16.50") && r.body().contains("\"sgst\":16.50") && r.body().contains("\"igst\":0.00"), r.body());
    }

    @Test @Order(6) void receiptWithBillCannotBeReversedUntilBillCancelled() throws Exception {
        Client o = owner();
        assertEquals(409, o.post("/api/purchasing/receipts/" + grn + "/reverse", "{\"reason\":\"wrong delivery\"}").statusCode());
    }

    @Test @Order(7) void paymentControlsMatchOverrideOverpayAndConcurrency() throws Exception {
        UUID u = UUID.randomUUID();
        x("INSERT INTO app_user(id, username, display_name, password_hash, must_change_password) VALUES ('" + u + "','acct1','Accountant','" + new BCryptPasswordEncoder(4).encode(SHOP_PW) + "', false)");
        x("INSERT INTO user_role_assignment(user_id, role_id) SELECT '" + u + "', id FROM role WHERE code='ACCOUNTANT'");
        Client a = new Client(); assertEquals(200, a.login("acct1", SHOP_PW).statusCode());
        String pay = "{\"supplierId\":\"" + supplierIn + "\",\"amount\":100.00,\"method\":\"BANK_TRANSFER\",\"allocations\":[{\"billId\":\"" + bill + "\",\"amount\":100.00}]}";
        assertEquals(409, a.post("/api/purchasing/payments", pay).statusCode(), "accountant cannot release a bill with matching differences");
        Client o = owner();
        assertEquals(409, o.post("/api/purchasing/payments", pay.replace("100.00", "700.00")).statusCode(), "overpayment refused");
        assertEquals(422, o.post("/api/purchasing/payments", pay.replace("\"amount\":100.00,", "\"amount\":50.00,")).statusCode(), "allocations must equal payment");
        var ok = o.post("/api/purchasing/payments", pay.replace("}]", ",\"x\":0}]").replace(",\"x\":0", "").replace("\"method\"", "\"idempotencyKey\":\"pay-1\",\"method\""));
        assertEquals(201, ok.statusCode(), ok.body());
        var replay = o.post("/api/purchasing/payments", pay.replace("\"method\"", "\"idempotencyKey\":\"pay-1\",\"method\""));
        assertTrue(replay.body().contains("\"duplicate\":true"));
        assertEquals("100.00", q("SELECT paid FROM supplier_bill WHERE id='" + bill + "'"));
        assertEquals("PART_PAID", q("SELECT status FROM supplier_bill WHERE id='" + bill + "'"));
        // Two simultaneous payments of the remaining 593.00: exactly one may win.
        String rest = "{\"supplierId\":\"" + supplierIn + "\",\"amount\":593.00,\"method\":\"CASH\",\"allocations\":[{\"billId\":\"" + bill + "\",\"amount\":593.00}]}";
        ExecutorService pool = Executors.newFixedThreadPool(2); CountDownLatch go = new CountDownLatch(1);
        List<Future<Integer>> fs = new ArrayList<>();
        for (int i = 0; i < 2; i++) { Client c = owner(); fs.add(pool.submit(() -> { go.await(); return c.post("/api/purchasing/payments", rest).statusCode(); })); }
        go.countDown(); List<Integer> codes = new ArrayList<>(); for (var f : fs) codes.add(f.get(30, TimeUnit.SECONDS)); pool.shutdown();
        Collections.sort(codes); assertEquals(List.of(201, 409), codes, "one payment succeeds, the other is refused");
        assertEquals("693.00", q("SELECT paid FROM supplier_bill WHERE id='" + bill + "'")); assertEquals("PAID", q("SELECT status FROM supplier_bill WHERE id='" + bill + "'"));
    }

    @Test @Order(8) void finishReceivingAndUnbilledReceiptReversal() throws Exception {
        Client o = owner();
        String body = "{\"locationId\":\"" + loc + "\",\"supplierId\":\"" + supplierIn + "\",\"poId\":\"" + po + "\",\"lines\":[{\"poLineId\":\"" + poLine + "\",\"variantId\":\"" + variant + "\",\"quantity\":40}]}";
        var r = o.post("/api/purchasing/receipts", body); assertEquals(201, r.statusCode(), r.body());
        String g2 = id(r.body(), "id");
        assertEquals("RECEIVED", q("SELECT status FROM purchase_order WHERE id='" + po + "'"));
        assertEquals(200, o.post("/api/purchasing/receipts/" + g2 + "/reverse", "{\"reason\":\"delivered to wrong shop\"}").statusCode());
        assertEquals("60.000", q("SELECT on_hand FROM stock_balance WHERE variant_id='" + variant + "'"));
        assertEquals("PARTIALLY_RECEIVED", q("SELECT status FROM purchase_order WHERE id='" + po + "'"));
        assertEquals(409, o.post("/api/purchasing/receipts/" + g2 + "/reverse", "{\"reason\":\"again\"}").statusCode());
        assertEquals("0", q("SELECT count(*) FROM v_stock_reconciliation WHERE on_hand <> ledger_qty"));
    }

    @Test @Order(9) void interStateSupplierGetsIgst() throws Exception {
        Client o = owner();
        var r = o.post("/api/purchasing/orders", "{\"locationId\":\"" + loc + "\",\"supplierId\":\"" + supplierOut + "\",\"lines\":[{\"variantId\":\"" + variant2 + "\",\"quantity\":10,\"unitCost\":100}]}");
        assertEquals(201, r.statusCode(), r.body()); assertTrue(r.body().contains("\"grandTotal\":1050.00"));
        String poId = id(r.body(), "id");
        String ver2 = r.body().substring(r.body().lastIndexOf("\"version\":") + 10).replaceAll("[^0-9].*", "");
        assertEquals(200, o.post("/api/purchasing/orders/" + poId + "/approve", "{\"version\":" + ver2 + "}").statusCode());
        var rc = o.post("/api/purchasing/receipts", "{\"locationId\":\"" + loc + "\",\"supplierId\":\"" + supplierOut + "\",\"lines\":[{\"variantId\":\"" + variant2 + "\",\"quantity\":10,\"unitCost\":100}]}");
        assertEquals(201, rc.statusCode(), rc.body());
        String gl = rc.body().substring(rc.body().indexOf("\"lines\":[{\"id\":\"") + 16, rc.body().indexOf("\"lines\":[{\"id\":\"") + 52);
        var b = o.post("/api/purchasing/bills", "{\"supplierId\":\"" + supplierOut + "\",\"locationId\":\"" + loc + "\",\"supplierBillNo\":\"X-1\",\"billDate\":\"" + java.time.LocalDate.now() + "\",\"lines\":[{\"grnLineId\":\"" + gl + "\",\"quantity\":10,\"unitPrice\":100}]}");
        assertEquals(201, b.statusCode(), b.body());
        assertTrue(b.body().contains("\"igst\":50.00") && b.body().contains("\"cgst\":0.00"), b.body());
        assertTrue(b.body().contains("\"matchStatus\":\"MATCHED\""));
    }

    @Test @Order(10) void purchaseReturnReducesStockAndShowsInPayables() throws Exception {
        Client o = owner();
        var r = o.post("/api/purchasing/returns", "{\"locationId\":\"" + loc + "\",\"supplierId\":\"" + supplierIn + "\",\"reason\":\"damaged cartons\",\"lines\":[{\"variantId\":\"" + variant + "\",\"quantity\":5,\"unitCost\":10.00}]}");
        assertEquals(201, r.statusCode(), r.body()); assertTrue(r.body().contains("\"creditAmount\":50.00"));
        assertEquals("55.000", q("SELECT on_hand FROM stock_balance WHERE variant_id='" + variant + "'"));
        HttpResponse<String> p = o.get("/api/purchasing/payables");
        assertEquals(200, p.statusCode()); assertTrue(p.body().contains("In-state supplier") && p.body().contains("\"returnCredits\":50.00"), p.body());
        assertEquals(409, o.post("/api/purchasing/returns", "{\"locationId\":\"" + loc + "\",\"supplierId\":\"" + supplierIn + "\",\"reason\":\"too many\",\"lines\":[{\"variantId\":\"" + variant + "\",\"quantity\":500,\"unitCost\":10.00}]}").statusCode(), "cannot return stock you do not have");
        assertEquals("0", q("SELECT count(*) FROM v_stock_reconciliation WHERE on_hand <> ledger_qty"));
    }

    @Test @Order(11) void missingTaxClassIsRefusedNotDefaultedToZero() throws Exception {
        Client o = owner();
        var p = o.post("/api/catalogue/products", "{\"name\":\"No tax class\",\"itemType\":\"STOCKED\",\"trackingMode\":\"NONE\",\"baseUom\":\"PCS\",\"variants\":[{\"sku\":\"PRC-NOTAX\"}]}");
        String v = p.body().substring(p.body().indexOf("\"variants\":[{\"id\":\"") + 19, p.body().indexOf("\"variants\":[{\"id\":\"") + 55);
        var r = o.post("/api/purchasing/orders", "{\"locationId\":\"" + loc + "\",\"supplierId\":\"" + supplierIn + "\",\"lines\":[{\"variantId\":\"" + v + "\",\"quantity\":1,\"unitCost\":1}]}");
        assertEquals(422, r.statusCode()); assertTrue(r.body().contains("tax class"));
    }
}
