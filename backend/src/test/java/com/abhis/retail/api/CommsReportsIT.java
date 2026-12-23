package com.abhis.retail.api;

import com.abhis.retail.reports.ReportService;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class CommsReportsIT extends AbstractApiIT {
    @Autowired ReportService reportService;

    static String q(String sql) throws Exception { try (Connection c = db(); Statement s = c.createStatement(); ResultSet rs = s.executeQuery(sql)) { rs.next(); return rs.getString(1); } }
    static void x(String sql) throws Exception { try (Connection c = db(); Statement s = c.createStatement()) { s.execute(sql); } }

    static String loc, item, custConsent, custNoConsent, custNoPhone, lowReport, valReport, salesReport;

    Client owner() throws Exception { Client c = new Client(); c.login("owner", OWNER_PW); return c; }
    Client cashier() throws Exception { Client c = new Client(); assertEquals(200, c.login("ccash", SHOP_PW).statusCode()); return c; }
    String msg(String cust, String channel, String purpose, String key) { return "{\"customerId\":\"" + cust + "\",\"channel\":\"" + channel + "\",\"purpose\":\"" + purpose + "\",\"body\":\"Hello\"" + (key == null ? "" : ",\"dedupeKey\":\"" + key + "\"") + "}"; }

    @Test @Order(1) void setup() throws Exception {
        String entity = q("SELECT id FROM org_entity LIMIT 1");
        x("INSERT INTO location(entity_id, code, name, location_type, state_code) VALUES ('" + entity + "','CR-A','Comms A','STORE','29')");
        loc = q("SELECT id FROM location WHERE code='CR-A'");
        UUID u = UUID.randomUUID();
        x("INSERT INTO app_user(id, username, display_name, password_hash, must_change_password) VALUES ('" + u + "','ccash','ccash','" + new BCryptPasswordEncoder(4).encode(SHOP_PW) + "', false)");
        x("INSERT INTO user_role_assignment(user_id, role_id, location_id) SELECT '" + u + "', r.id, '" + loc + "' FROM role r WHERE r.code='CASHIER'");
        Client o = owner();
        var p = o.post("/api/catalogue/products", "{\"name\":\"Zap^FO0,0^FDX item\",\"itemType\":\"STOCKED\",\"trackingMode\":\"NONE\",\"baseUom\":\"PCS\",\"variants\":[{\"sku\":\"CR-1\",\"standardMrp\":50,\"standardSellingPrice\":45}]}");
        assertEquals(201, p.statusCode(), p.body());
        int i = p.body().indexOf("\"variants\":[{\"id\":\""); item = p.body().substring(i + 19, i + 55);
        for (String[] c : new String[][]{{"Consent Cora", "9100000001", "cora@example.com"}, {"No Consent Nick", "9100000002", "nick@example.com"}}) {
            var r = o.post("/api/sales/customers", "{\"name\":\"" + c[0] + "\",\"phone\":\"" + c[1] + "\",\"email\":\"" + c[2] + "\"}");
            assertEquals(201, r.statusCode(), r.body());
            if (c[0].startsWith("Consent")) custConsent = json(r.body(), "id"); else custNoConsent = json(r.body(), "id");
        }
        custNoPhone = json(o.post("/api/sales/customers", "{\"name\":\"No Phone Pia\"}").body(), "id");
        x("UPDATE customer SET marketing_consent = true, consent_recorded_at = now() WHERE id = '" + custConsent + "'");
    }

    @Test @Order(2) void messageRulesAreEnforcedBeforeQueueing() throws Exception {
        Client o = owner();
        assertEquals(403, cashier().post("/api/comms/messages", msg(custConsent, "SMS", "TRANSACTIONAL", null)).statusCode());
        var t = o.post("/api/comms/messages", msg(custNoConsent, "SMS", "TRANSACTIONAL", "k-1"));
        assertEquals(201, t.statusCode(), t.body()); assertEquals("QUEUED", json(t.body(), "status"), "a receipt-type message needs no marketing consent");
        var m = o.post("/api/comms/messages", msg(custNoConsent, "EMAIL", "MARKETING", null));
        assertEquals("SUPPRESSED", json(m.body(), "status")); assertEquals("NO_MARKETING_CONSENT", json(m.body(), "reason"));
        var dlt = o.post("/api/comms/messages", msg(custConsent, "SMS", "MARKETING", null));
        assertEquals("SUPPRESSED", json(dlt.body(), "status")); assertEquals("DLT_NOT_CONFIRMED", json(dlt.body(), "reason"), "commercial SMS stays blocked until DLT registration is confirmed in config");
        var ok = o.post("/api/comms/messages", msg(custConsent, "EMAIL", "MARKETING", null));
        assertEquals("QUEUED", json(ok.body(), "status"));
        var none = o.post("/api/comms/messages", msg(custNoPhone, "SMS", "TRANSACTIONAL", null));
        assertEquals("NO_ADDRESS", json(none.body(), "reason"));
        var again = o.post("/api/comms/messages", msg(custNoConsent, "SMS", "TRANSACTIONAL", "k-1"));
        assertEquals(json(t.body(), "id"), json(again.body(), "id"), "same dedupe key returns the original message");
        assertEquals(422, o.post("/api/comms/messages", msg(custConsent, "PIGEON", "TRANSACTIONAL", null)).statusCode());
        assertTrue(o.get("/api/comms/provider").body().contains("\"live\":false"));
    }

    @Test @Order(3) void dispatchNeverClaimsRealDelivery() throws Exception {
        var d = owner().post("/api/comms/dispatch", "{}");
        assertEquals(200, d.statusCode(), d.body());
        assertEquals("0", q("SELECT count(*) FROM message_outbox WHERE status = 'SENT'"), "the sandbox must never produce SENT");
        assertEquals("0", q("SELECT count(*) FROM message_outbox WHERE status = 'QUEUED' AND available_at <= now()"));
        assertTrue(Integer.parseInt(q("SELECT count(*) FROM message_outbox WHERE status = 'SANDBOX_ACCEPTED' AND provider = 'sandbox'")) >= 2);
        assertThrows(Exception.class, () -> x("UPDATE message_outbox SET status = 'SANDBOX_ACCEPTED', provider = 'twilio' WHERE status = 'SUPPRESSED'"), "the database refuses a sandbox status attributed to a real provider");
        assertEquals(403, cashier().post("/api/comms/dispatch", "{}").statusCode());
    }

    @Test @Order(4) void reorderSuggestionsAccountForStockAndNeverOrderAnything() throws Exception {
        Client o = owner();
        assertEquals(422, o.put("/api/planning/reorder-rules", "{\"variantId\":\"" + item + "\",\"locationId\":\"" + loc + "\",\"minQty\":10,\"targetQty\":10}").statusCode(), "target must exceed minimum");
        var r = o.put("/api/planning/reorder-rules", "{\"variantId\":\"" + item + "\",\"locationId\":\"" + loc + "\",\"minQty\":5,\"targetQty\":20}");
        assertEquals(200, r.statusCode(), r.body());
        assertEquals(201, o.post("/api/inventory/movements", "{\"locationId\":\"" + loc + "\",\"variantId\":\"" + item + "\",\"type\":\"OPENING\",\"quantity\":3,\"unitCost\":30}").statusCode());
        var s = o.get("/api/planning/suggestions");
        assertTrue(s.body().contains("\"sku\":\"CR-1\"") && s.body().contains("\"suggestedQty\":17"), s.body());
        assertEquals("0", q("SELECT count(*) FROM purchase_order WHERE location_id = '" + loc + "'"), "suggestions must not create orders");
        assertEquals(403, cashier().put("/api/planning/reorder-rules", "{\"variantId\":\"" + item + "\",\"locationId\":\"" + loc + "\",\"minQty\":1,\"targetQty\":2}").statusCode());
    }

    @Test @Order(5) void scheduledReportsProduceCsvAndEmailRecipientsThroughTheOutbox() throws Exception {
        Client o = owner();
        assertEquals(422, o.post("/api/reports/scheduled", "{\"name\":\"bad\",\"kind\":\"LOW_STOCK\",\"frequency\":\"DAILY\",\"recipients\":\"not-an-email\"}").statusCode());
        assertEquals(422, o.post("/api/reports/scheduled", "{\"name\":\"bad\",\"kind\":\"NOPE\",\"frequency\":\"DAILY\"}").statusCode());
        assertEquals(403, cashier().post("/api/reports/scheduled", "{\"name\":\"x\",\"kind\":\"LOW_STOCK\",\"frequency\":\"DAILY\"}").statusCode());
        lowReport = json(o.post("/api/reports/scheduled", "{\"name\":\"Low stock\",\"kind\":\"LOW_STOCK\",\"frequency\":\"DAILY\",\"recipients\":\"Boss@Example.com, buyer@example.com\",\"firstRunAt\":\"2099-01-01T00:00:00Z\"}").body(), "id");
        valReport = json(o.post("/api/reports/scheduled", "{\"name\":\"Valuation\",\"kind\":\"STOCK_VALUATION\",\"frequency\":\"WEEKLY\",\"locationId\":\"" + loc + "\",\"firstRunAt\":\"2099-01-01T00:00:00Z\"}").body(), "id");
        salesReport = json(o.post("/api/reports/scheduled", "{\"name\":\"Sales\",\"kind\":\"SALES_SUMMARY\",\"frequency\":\"WEEKLY\",\"firstRunAt\":\"2099-01-01T00:00:00Z\"}").body(), "id");
        var run = o.post("/api/reports/scheduled/" + lowReport + "/run", "{}");
        assertEquals(200, run.statusCode(), run.body()); assertEquals("OK", json(run.body(), "status"));
        String runId = json(run.body(), "id");
        var csv = o.get("/api/reports/runs/" + runId + "/csv");
        assertEquals(200, csv.statusCode());
        assertTrue(csv.body().startsWith("location,sku,item,available,on_order,min,target,suggested_qty"), csv.body());
        assertTrue(csv.body().contains("CR-1") && csv.body().contains(",17"), csv.body());
        assertEquals("2", q("SELECT count(*) FROM message_outbox WHERE dedupe_key LIKE 'report:" + runId + ":%' AND channel = 'EMAIL'"), "one queued email per recipient");
        assertEquals("boss@example.com,buyer@example.com", q("SELECT recipients FROM scheduled_report WHERE id = '" + lowReport + "'"));
        var val = o.post("/api/reports/scheduled/" + valReport + "/run", "{}");
        assertTrue(o.get("/api/reports/runs/" + json(val.body(), "id") + "/csv").body().contains("CR-1,"), "valuation lists the item");
        var sales = o.post("/api/reports/scheduled/" + salesReport + "/run", "{}");
        assertEquals("OK", json(sales.body(), "status"));
        assertTrue(o.get("/api/reports/runs/" + json(sales.body(), "id") + "/csv").body().startsWith("date,invoices,taxable,gst,total,returns_total"));
    }

    @Test @Order(6) void dueReportsRunOnScheduleAndMoveForward() throws Exception {
        Client o = owner();
        String id = json(o.post("/api/reports/scheduled", "{\"name\":\"Due now\",\"kind\":\"STOCK_VALUATION\",\"frequency\":\"DAILY\",\"firstRunAt\":\"2020-01-01T00:00:00Z\"}").body(), "id");
        assertTrue(reportService.runDue() >= 1);
        assertEquals("1", q("SELECT count(*) FROM report_run WHERE report_id = '" + id + "'"));
        assertEquals("t", q("SELECT next_run_at > now() FROM scheduled_report WHERE id = '" + id + "'"), "a due report moves to a future run, so it cannot loop");
        assertEquals(0, reportService.runDue() - Integer.parseInt(q("SELECT count(*) FROM scheduled_report WHERE is_active AND next_run_at <= now()")));
        assertEquals(204, o.post("/api/reports/scheduled/" + id + "/pause", "{}").statusCode());
        assertEquals("f", q("SELECT is_active FROM scheduled_report WHERE id = '" + id + "'"));
    }

    @Test @Order(7) void labelsUseRealBarcodesOrSkuAndNeverInjectPrinterCommands() throws Exception {
        Client o = owner();
        String body = "{\"locationId\":\"" + loc + "\",\"items\":[{\"variantId\":\"" + item + "\",\"copies\":3}]}";
        var r = o.post("/api/labels/render", body);
        assertEquals(200, r.statusCode(), r.body());
        assertTrue(r.body().contains("\"totalLabels\":3") && r.body().contains("\"symbology\":\"CODE128\""), r.body());
        String zpl = json(r.body(), "zpl");
        assertTrue(zpl.contains("^PQ3") && zpl.contains("MRP Rs 50") && zpl.contains("Our Rs 45"), zpl);
        assertFalse(zpl.contains("Zap^FO0,0"), "the product name must not smuggle printer commands");
        assertEquals(403, cashier().post("/api/labels/render", body).statusCode());
        assertEquals(422, o.post("/api/labels/render", "{\"locationId\":\"" + loc + "\",\"items\":[{\"variantId\":\"" + item + "\",\"copies\":0}]}").statusCode());
    }
}
