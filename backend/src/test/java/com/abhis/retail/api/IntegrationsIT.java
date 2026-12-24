package com.abhis.retail.api;

import org.junit.jupiter.api.*;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.LocalDate;
import java.util.HexFormat;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class IntegrationsIT extends AbstractApiIT {
    static final String SECRET = "0123456789abcdef-test-secret";
    static String q(String sql) throws Exception { try (Connection c = db(); Statement s = c.createStatement(); ResultSet rs = s.executeQuery(sql)) { rs.next(); return rs.getString(1); } }
    static void x(String sql) throws Exception { try (Connection c = db(); Statement s = c.createStatement()) { s.execute(sql); } }

    static String loc, item, connection, goodOrder, badSkuOrder, bigOrder;

    Client owner() throws Exception { Client c = new Client(); c.login("owner", OWNER_PW); return c; }
    Client user(String n) throws Exception { Client c = new Client(); assertEquals(200, c.login(n, SHOP_PW).statusCode()); return c; }
    void addUser(String name, String role) throws Exception {
        UUID u = UUID.randomUUID();
        x("INSERT INTO app_user(id, username, display_name, password_hash, must_change_password) VALUES ('" + u + "','" + name + "','" + name + "','" + new BCryptPasswordEncoder(4).encode(SHOP_PW) + "', false)");
        x("INSERT INTO user_role_assignment(user_id, role_id, location_id) SELECT '" + u + "', r.id, '" + loc + "' FROM role r WHERE r.code='" + role + "'");
    }
    static String sign(String secret, String event, String ts, String body) throws Exception {
        Mac m = Mac.getInstance("HmacSHA256"); m.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        return HexFormat.of().formatHex(m.doFinal((event + "." + ts + "." + body).getBytes(StandardCharsets.UTF_8)));
    }
    HttpResponse<String> hook(String code, String event, String ts, String sig, String body) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/integrations/webhooks/" + code)).header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(body));
        if (event != null) b.header("X-Event-Id", event); if (ts != null) b.header("X-Timestamp", ts); if (sig != null) b.header("X-Signature", sig);
        return HttpClient.newHttpClient().send(b.build(), HttpResponse.BodyHandlers.ofString());
    }
    HttpResponse<String> signed(String event, String body) throws Exception {
        String ts = String.valueOf(System.currentTimeMillis() / 1000);
        return hook("shop-sbx", event, ts, sign(SECRET, event, ts, body), body);
    }
    String orderBody(String id, String sku, int qty) { return "{\"orderId\":\"" + id + "\",\"customerName\":\"Web Wanda\",\"lines\":[{\"sku\":\"" + sku + "\",\"quantity\":" + qty + ",\"unitPrice\":105}]}"; }

    @Test @Order(1) void setupAndSandboxOnlyConnections() throws Exception {
        System.setProperty("TEST_CHANNEL_SECRET", SECRET);
        String entity = q("SELECT id FROM org_entity LIMIT 1");
        x("INSERT INTO location(entity_id, code, name, location_type, state_code) VALUES ('" + entity + "','INT-A','Integration A','STORE','29')");
        loc = q("SELECT id FROM location WHERE code='INT-A'");
        addUser("icashier", "CASHIER"); addUser("iacct", "ACCOUNTANT");
        x("INSERT INTO tax_class(code, name) VALUES ('INT5','five int')");
        x("INSERT INTO tax_rule(tax_class_id, gst_rate_pct, valid_from, source_reference) SELECT id, 5, '2020-01-01', 'TEST FIXTURE - not a legal reference' FROM tax_class WHERE code='INT5'");
        Client o = owner();
        var p = o.post("/api/catalogue/products", "{\"name\":\"Channel item\",\"itemType\":\"STOCKED\",\"trackingMode\":\"NONE\",\"baseUom\":\"PCS\",\"taxClassId\":\"" + q("SELECT id FROM tax_class WHERE code='INT5'") + "\",\"variants\":[{\"sku\":\"INT-1\",\"standardMrp\":105,\"standardSellingPrice\":105}]}");
        assertEquals(201, p.statusCode(), p.body());
        int i = p.body().indexOf("\"variants\":[{\"id\":\""); item = p.body().substring(i + 19, i + 55);
        String pid = q("SELECT product_id FROM product_variant WHERE id='" + item + "'");
        assertEquals(200, o.post("/api/catalogue/products/" + pid + "/lifecycle", "{\"to\":\"ACTIVE\",\"version\":" + q("SELECT version FROM product WHERE id='" + pid + "'") + "}").statusCode());
        assertEquals(201, o.post("/api/inventory/movements", "{\"locationId\":\"" + loc + "\",\"variantId\":\"" + item + "\",\"type\":\"OPENING\",\"quantity\":5,\"unitCost\":60}").statusCode());

        String body = "{\"code\":\"shop-sbx\",\"kind\":\"MARKETPLACE\",\"provider\":\"ExampleMarket\",\"locationId\":\"" + loc + "\",\"secretEnv\":\"TEST_CHANNEL_SECRET\"}";
        assertEquals(403, user("icashier").post("/api/integrations/connections", body).statusCode());
        assertEquals(422, o.post("/api/integrations/connections", body.replace("MARKETPLACE", "FAX")).statusCode());
        var c = o.post("/api/integrations/connections", body);
        assertEquals(201, c.statusCode(), c.body());
        assertTrue(c.body().contains("\"mode\":\"SANDBOX\"") && c.body().contains("\"secretConfigured\":true") && c.body().contains("SANDBOX:"), c.body());
        assertFalse(c.body().contains(SECRET), "the secret value must never be returned");
        connection = json(c.body(), "id");
        assertThrows(Exception.class, () -> x("UPDATE integration_connection SET mode = 'LIVE'"), "the database refuses any live mode");
    }

    @Test @Order(2) void webhookSignatureAndReplayRules() throws Exception {
        String body = orderBody("EXT-1", "INT-1", 3);
        String now = String.valueOf(System.currentTimeMillis() / 1000);
        assertEquals(401, hook("shop-sbx", "ev-1", now, null, body).statusCode(), "no signature");
        assertEquals(401, hook("shop-sbx", "ev-1", now, sign("a-different-secret-value", "ev-1", now, body), body).statusCode(), "wrong secret");
        assertEquals(401, hook("shop-sbx", "ev-1", now, sign(SECRET, "ev-1", now, body), body.replace("EXT-1", "EXT-2")).statusCode(), "body changed after signing");
        String old = String.valueOf(System.currentTimeMillis() / 1000 - 3600);
        assertEquals(401, hook("shop-sbx", "ev-1", old, sign(SECRET, "ev-1", old, body), body).statusCode(), "stale timestamp");
        assertEquals(401, hook("nope", "ev-1", now, sign(SECRET, "ev-1", now, body), body).statusCode(), "unknown connection");
        assertEquals("0", q("SELECT count(*) FROM channel_order"), "nothing recorded from rejected calls");
        String ledgerBefore = q("SELECT count(*) FROM stock_ledger");
        var ok = signed("ev-1", body);
        assertEquals(200, ok.statusCode(), ok.body()); assertTrue(ok.body().contains("ORDER_RECORDED"));
        goodOrder = json(ok.body(), "orderId");
        var replay = signed("ev-1", body);
        assertTrue(replay.body().contains("DUPLICATE_IGNORED"), replay.body());
        var sameOrderNewEvent = signed("ev-2", body);
        assertTrue(sameOrderNewEvent.body().contains("DUPLICATE_IGNORED"), sameOrderNewEvent.body());
        assertEquals("1", q("SELECT count(*) FROM channel_order WHERE external_id='EXT-1'"));
        assertEquals(ledgerBefore, q("SELECT count(*) FROM stock_ledger"), "a webhook never moves stock");
        assertEquals("0.000", q("SELECT coalesce(sum(reserved),0) FROM stock_balance WHERE variant_id='" + item + "'"), "and never reserves it either");
        var junk = signed("ev-3", "not json");
        assertEquals(422, junk.statusCode(), junk.body());
        assertEquals("0", q("SELECT count(*) FROM webhook_event WHERE event_id='ev-3'"), "a malformed call leaves no trace, so the sender can fix and retry");
    }

    @Test @Order(3) void peopleDecideOrdersAndReservationsAreAllOrNothing() throws Exception {
        Client o = owner();
        var bad = signed("ev-4", orderBody("EXT-BAD", "NO-SUCH-SKU", 1));
        badSkuOrder = json(bad.body(), "orderId");
        assertEquals("NEEDS_ATTENTION", q("SELECT status FROM channel_order WHERE id='" + badSkuOrder + "'"));
        assertEquals(409, o.post("/api/integrations/orders/" + badSkuOrder + "/accept", "{}").statusCode(), "unmapped SKU cannot be accepted");
        assertEquals(422, o.post("/api/integrations/orders/" + badSkuOrder + "/reject", "{\"reason\":\"\"}").statusCode());
        assertEquals("REJECTED", json(o.post("/api/integrations/orders/" + badSkuOrder + "/reject", "{\"reason\":\"unknown product\"}").body(), "status"));
        assertEquals(403, user("icashier").post("/api/integrations/orders/" + goodOrder + "/accept", "{}").statusCode());
        var acc = o.post("/api/integrations/orders/" + goodOrder + "/accept", "{}");
        assertEquals(200, acc.statusCode(), acc.body()); assertEquals("ACCEPTED", json(acc.body(), "status"));
        assertEquals("3.000", q("SELECT sum(reserved) FROM stock_balance WHERE variant_id='" + item + "'"));
        assertEquals(409, o.post("/api/integrations/orders/" + goodOrder + "/accept", "{}").statusCode(), "decide once");
        var big = signed("ev-5", "{\"orderId\":\"EXT-BIG\",\"lines\":[{\"sku\":\"INT-1\",\"quantity\":2},{\"sku\":\"INT-1\",\"quantity\":9}]}");
        bigOrder = json(big.body(), "orderId");
        assertEquals(409, o.post("/api/integrations/orders/" + bigOrder + "/accept", "{}").statusCode(), "only 2 left, 11 wanted");
        assertEquals("3.000", q("SELECT sum(reserved) FROM stock_balance WHERE variant_id='" + item + "'"), "the failed accept left no partial reservation");
        assertEquals("RECEIVED", q("SELECT status FROM channel_order WHERE id='" + bigOrder + "'"));
    }

    @Test @Order(4) void stockPushIsOnlyEverRecordedNeverSent() throws Exception {
        var r = owner().post("/api/integrations/connections/" + connection + "/stock-push", "{}");
        assertEquals(200, r.statusCode(), r.body());
        assertTrue(r.body().contains("SANDBOX") && r.body().contains("\"sku\":\"INT-1\"") && r.body().contains("\"quantity\":2.000"), "5 on hand less 3 reserved: " + r.body());
        assertEquals("0", q("SELECT count(*) FROM stock_push_log WHERE status <> 'SANDBOX_RECORDED'"));
        assertThrows(Exception.class, () -> x("INSERT INTO stock_push_log(connection_id, variant_id, sku, quantity, status) VALUES ('" + connection + "','" + item + "','INT-1',1,'SENT')"));
        assertEquals(403, user("icashier").post("/api/integrations/connections/" + connection + "/stock-push", "{}").statusCode());
    }

    @Test @Order(5) void accountingExportsBalanceAndLabelThemselvesHonestly() throws Exception {
        Client o = owner();
        String till = json(o.post("/api/sales/tills", "{\"locationId\":\"" + loc + "\",\"code\":\"INT1\",\"name\":\"Export till\"}").body(), "id");
        String shift = json(o.post("/api/sales/shifts", "{\"tillId\":\"" + till + "\",\"openingFloat\":0}").body(), "id");
        var s = o.post("/api/sales/invoices", "{\"shiftId\":\"" + shift + "\",\"lines\":[{\"variantId\":\"" + item + "\",\"quantity\":2}],\"payments\":[{\"method\":\"CASH\",\"amount\":210}]}");
        assertEquals(201, s.statusCode(), s.body());
        String saleId = json(s.body(), "id"), invoice = json(s.body(), "invoiceNo");
        String lineId = s.body().substring(s.body().indexOf("\"lines\":[{\"id\":\"") + 16, s.body().indexOf("\"lines\":[{\"id\":\"") + 52);
        assertEquals(201, o.post("/api/sales/returns", "{\"saleId\":\"" + saleId + "\",\"shiftId\":\"" + shift + "\",\"reason\":\"one back\",\"refundMethod\":\"CASH\",\"lines\":[{\"saleLineId\":\"" + lineId + "\",\"quantity\":1,\"disposition\":\"RESTOCK\"}]}").statusCode());
        LocalDate from = LocalDate.now().minusDays(3), to = LocalDate.now().plusDays(1);
        var gst = user("iacct").get("/api/integrations/exports/gst-sales-register.csv?from=" + from + "&to=" + to);
        assertEquals(200, gst.statusCode(), gst.body());
        assertTrue(gst.headers().firstValue("X-Notice").orElse("").contains("Not a GST return"));
        assertTrue(gst.body().startsWith("type,seller_gstin,seller_state,location,document_no,date,customer,customer_gstin,supply,hsn_sac,gst_rate_pct,taxable,cgst,sgst,igst,cess,total"));
        assertTrue(gst.body().contains("," + invoice + ",") && gst.body().contains("INV,") && gst.body().contains(",200.00,5.00,5.00,0.00,0.00,210.00"), gst.body());
        assertTrue(gst.body().contains("CN,") && gst.body().contains(",-100.00,-2.50,-2.50,0.00,0.00,-105.00"), "the return appears as a credit-note row: " + gst.body());
        var jr = user("iacct").get("/api/integrations/exports/journal.csv?from=" + from + "&to=" + to);
        assertEquals(200, jr.statusCode());
        BigDecimal dr = BigDecimal.ZERO, cr = BigDecimal.ZERO;
        String[] rows = jr.body().split("\r\n");
        assertTrue(rows.length > 4);
        for (int i = 1; i < rows.length; i++) { String[] f = rows[i].split(",(?=(?:[^\"]*\"[^\"]*\")*[^\"]*$)"); dr = dr.add(new BigDecimal(f[7])); cr = cr.add(new BigDecimal(f[8])); }
        assertEquals(0, dr.compareTo(cr), "the exported journal balances: debits " + dr + " credits " + cr);
        assertEquals(403, user("icashier").get("/api/integrations/exports/journal.csv?from=" + from + "&to=" + to).statusCode());
        assertEquals(422, user("iacct").get("/api/integrations/exports/journal.csv?from=2020-01-01&to=2026-01-01").statusCode(), "range capped at a year");
    }
}
