package com.abhis.retail.api;

import org.junit.jupiter.api.*;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class StockOpsIT extends AbstractApiIT {
    static String q(String sql) throws Exception { try (Connection c = db(); Statement s = c.createStatement(); ResultSet rs = s.executeQuery(sql)) { rs.next(); return rs.getString(1); } }
    static void x(String sql) throws Exception { try (Connection c = db(); Statement s = c.createStatement()) { s.execute(sql); } }
    static BigDecimal bd(String s) { return new BigDecimal(s); }

    static String locA, locB, plain, serialV, bag, p1, p2, p5, c1, c2, box, till, shift, transferId, countId;
    static final String IMEI1 = "490154203237518", IMEI2 = "356938035643809", IMEI3 = "352099001761481";

    Client owner() throws Exception { Client c = new Client(); c.login("owner", OWNER_PW); return c; }
    String variantOf(String body) { int i = body.indexOf("\"variants\":[{\"id\":\""); return body.substring(i + 19, i + 55); }
    String product(Client c, String sku, String uom, String tracking, String extra) throws Exception {
        var r = c.post("/api/catalogue/products", "{\"name\":\"" + sku + " item\",\"itemType\":\"STOCKED\",\"trackingMode\":\"" + tracking + "\",\"baseUom\":\"" + uom + "\"" + (extra == null ? "" : "," + extra)
                + ",\"variants\":[{\"sku\":\"" + sku + "\",\"standardMrp\":1000,\"standardSellingPrice\":1000}]}");
        assertEquals(201, r.statusCode(), r.body());
        return variantOf(r.body());
    }
    String bal(String variant, String loc) throws Exception { return q("SELECT coalesce(sum(on_hand),0) FROM stock_balance WHERE variant_id='" + variant + "' AND location_id='" + loc + "'"); }
    String gl(String code, String loc) throws Exception { return q("SELECT coalesce(sum(jl.debit - jl.credit),0) FROM journal_line jl JOIN journal_entry je ON je.id = jl.entry_id JOIN account a ON a.id = jl.account_id WHERE a.code='" + code + "' AND je.location_id='" + loc + "'"); }
    String open(Client o, String loc, String v, String qty, String cost) throws Exception {
        var r = o.post("/api/inventory/movements", "{\"locationId\":\"" + loc + "\",\"variantId\":\"" + v + "\",\"type\":\"OPENING\",\"quantity\":" + qty + ",\"unitCost\":" + cost + "}");
        assertEquals(201, r.statusCode(), r.body()); return r.body();
    }
    String xfer(String from, String to, String v, String qty) { return "{\"fromLocationId\":\"" + from + "\",\"toLocationId\":\"" + to + "\",\"lines\":[{\"variantId\":\"" + v + "\",\"quantity\":" + qty + "}]}"; }

    @Test @Order(1) void setup() throws Exception {
        String entity = q("SELECT id FROM org_entity LIMIT 1");
        x("INSERT INTO location(entity_id, code, name, location_type, state_code) VALUES ('" + entity + "','OPS-A','Ops A','STORE','29'),('" + entity + "','OPS-B','Ops B','STORE','29')");
        locA = q("SELECT id FROM location WHERE code='OPS-A'"); locB = q("SELECT id FROM location WHERE code='OPS-B'");
        x("INSERT INTO tax_class(code, name) VALUES ('OPS18','eighteen ops')");
        x("INSERT INTO tax_rule(tax_class_id, gst_rate_pct, valid_from, source_reference) SELECT id, 18, '2020-01-01', 'TEST FIXTURE - not a legal reference' FROM tax_class WHERE code='OPS18'");
        String t18 = q("SELECT id FROM tax_class WHERE code='OPS18'");
        Client o = owner();
        plain = product(o, "OPS-PLAIN", "PCS", "NONE", null);
        serialV = product(o, "OPS-PHONE", "PCS", "SERIAL", "\"serialKind\":\"IMEI\",\"warrantyMonths\":12,\"taxClassId\":\"" + t18 + "\"");
        bag = product(o, "OPS-BAG", "KG", "NONE", null);
        p1 = product(o, "OPS-1KG", "PCS", "NONE", null); p2 = product(o, "OPS-2KG", "PCS", "NONE", null); p5 = product(o, "OPS-5KG", "PCS", "NONE", null);
        c1 = product(o, "OPS-C1", "PCS", "NONE", null); c2 = product(o, "OPS-C2", "PCS", "NONE", null); box = product(o, "OPS-BOX", "PCS", "NONE", null);
        String pid = q("SELECT product_id FROM product_variant WHERE id='" + serialV + "'");
        assertEquals(200, o.post("/api/catalogue/products/" + pid + "/lifecycle", "{\"to\":\"ACTIVE\",\"version\":" + q("SELECT version FROM product WHERE id='" + pid + "'") + "}").statusCode());
        open(o, locA, plain, "20", "10");
        var bad = o.post("/api/catalogue/products", "{\"name\":\"bad serial\",\"itemType\":\"STOCKED\",\"trackingMode\":\"NONE\",\"baseUom\":\"PCS\",\"serialKind\":\"IMEI\",\"variants\":[{\"sku\":\"OPS-BAD\"}]}");
        assertEquals(422, bad.statusCode(), "serial kind only makes sense for serial-tracked items: " + bad.body());
    }

    @Test @Order(2) void transferGoesThroughInTransitAndBooksShortage() throws Exception {
        Client o = owner();
        assertEquals(422, o.post("/api/stock-ops/transfers", xfer(locA, locA, plain, "1")).statusCode(), "same location");
        var c = o.post("/api/stock-ops/transfers", xfer(locA, locB, plain, "5"));
        assertEquals(201, c.statusCode(), c.body()); transferId = json(c.body(), "id");
        assertEquals("20.000", bal(plain, locA), "draft transfer moves nothing");
        var s = o.post("/api/stock-ops/transfers/" + transferId + "/send", "{}");
        assertEquals(200, s.statusCode(), s.body());
        assertTrue(s.body().contains("IN_TRANSIT"));
        assertEquals("15.000", bal(plain, locA)); assertEquals("0", bal(plain, locB));
        assertEquals(0, bd("50").compareTo(bd(gl("1210", locA))), "stock in transit is valued at cost");
        assertEquals(409, o.post("/api/stock-ops/transfers/" + transferId + "/send", "{}").statusCode(), "cannot send twice");
        String lineId = json(s.body().substring(s.body().indexOf("\"lines\"")), "id");
        assertEquals(422, o.post("/api/stock-ops/transfers/" + transferId + "/receive", "{\"lines\":[{\"lineId\":\"" + lineId + "\",\"quantityReceived\":4}]}").statusCode(), "a shortfall needs a reason");
        assertEquals(422, o.post("/api/stock-ops/transfers/" + transferId + "/receive", "{\"lines\":[{\"lineId\":\"" + lineId + "\",\"quantityReceived\":6}]}").statusCode(), "cannot receive more than sent");
        var r = o.post("/api/stock-ops/transfers/" + transferId + "/receive", "{\"lines\":[{\"lineId\":\"" + lineId + "\",\"quantityReceived\":4,\"shortReason\":\"one box damaged on the road\"}]}");
        assertEquals(200, r.statusCode(), r.body());
        assertTrue(r.body().contains("RECEIVED"));
        assertEquals("4.000", bal(plain, locB));
        assertEquals(0, bd("0").compareTo(bd(gl("1210", locA)).add(bd(gl("1210", locB)))), "nothing left in transit");
        assertEquals(0, bd("10").compareTo(bd(gl("5100", locB))), "the lost unit is a stock loss at the receiving location");
        assertEquals(0, bd(gl("1200", locB)).compareTo(bd(q("SELECT coalesce(sum(on_hand*avg_cost),0) FROM stock_balance WHERE location_id='" + locB + "'")).setScale(2)), "books equal stock valuation at destination");
        assertEquals(409, o.post("/api/stock-ops/transfers/" + transferId + "/cancel", "{}").statusCode());
    }

    @Test @Order(3) void blindCountAdjustsOnlyWhatChangedAgainstExpectation() throws Exception {
        UUID u = UUID.randomUUID();
        x("INSERT INTO app_user(id, username, display_name, password_hash, must_change_password) VALUES ('" + u + "','wh1','wh1','" + new BCryptPasswordEncoder(4).encode(SHOP_PW) + "', false)");
        x("INSERT INTO user_role_assignment(user_id, role_id, location_id) SELECT '" + u + "', r.id, '" + locA + "' FROM role r WHERE r.code='WAREHOUSE'");
        Client w = new Client(); assertEquals(200, w.login("wh1", SHOP_PW).statusCode());
        var s = w.post("/api/stock-ops/counts", "{\"locationId\":\"" + locA + "\"}");
        assertEquals(201, s.statusCode(), s.body()); countId = json(s.body(), "id");
        assertFalse(s.body().contains("\"systemQty\":15"), "counters must not see system quantities: " + s.body());
        assertEquals(409, w.post("/api/stock-ops/counts", "{\"locationId\":\"" + locA + "\"}").statusCode(), "one open count per location");
        // someone writes off one unit while the count is going on
        assertEquals(201, owner().post("/api/inventory/movements", "{\"locationId\":\"" + locA + "\",\"variantId\":\"" + plain + "\",\"type\":\"WRITE_OFF\",\"quantity\":1,\"reason\":\"broken during count\"}").statusCode());
        var e = w.put("/api/stock-ops/counts/" + countId + "/entries", "{\"entries\":[{\"variantId\":\"" + plain + "\",\"countedQty\":13}]}");
        assertEquals(200, e.statusCode(), e.body());
        assertEquals(200, w.post("/api/stock-ops/counts/" + countId + "/submit", "{}").statusCode());
        assertEquals(403, w.post("/api/stock-ops/counts/" + countId + "/approve", "{}").statusCode(), "a counter cannot approve their own count");
        var a = owner().post("/api/stock-ops/counts/" + countId + "/approve", "{}");
        assertEquals(200, a.statusCode(), a.body());
        assertEquals("13.000", bal(plain, locA), "counted 13; the write-off during the count is not applied twice");
        assertEquals("-1.000", q("SELECT adjustment FROM stock_count_line WHERE count_id='" + countId + "' AND variant_id='" + plain + "'"), "adjustment is counted minus expected-now (14), i.e. -1");
        assertEquals(409, owner().post("/api/stock-ops/counts/" + countId + "/approve", "{}").statusCode(), "approve once");
    }

    @Test @Order(4) void serialUnitsImeiRulesSaleWarrantyAndReturn() throws Exception {
        Client o = owner();
        var bad = o.post("/api/stock-ops/serials/receive", "{\"locationId\":\"" + locA + "\",\"variantId\":\"" + serialV + "\",\"serials\":[\"490154203237519\"],\"unitCost\":600}");
        assertEquals(422, bad.statusCode(), "bad Luhn digit must be refused: " + bad.body());
        assertEquals(422, o.post("/api/stock-ops/serials/receive", "{\"locationId\":\"" + locA + "\",\"variantId\":\"" + serialV + "\",\"serials\":[\"" + IMEI1 + "\",\"" + IMEI1 + "\"],\"unitCost\":600}").statusCode(), "same serial twice");
        assertEquals(422, o.post("/api/inventory/movements", "{\"locationId\":\"" + locA + "\",\"variantId\":\"" + serialV + "\",\"type\":\"OPENING\",\"quantity\":2,\"unitCost\":600}").statusCode(), "quantity-only stock for a serial item is refused");
        var ok = o.post("/api/stock-ops/serials/receive", "{\"locationId\":\"" + locA + "\",\"variantId\":\"" + serialV + "\",\"serials\":[\"" + IMEI1 + "\",\"" + IMEI2 + "\",\"" + IMEI3 + "\"],\"unitCost\":600}");
        assertEquals(201, ok.statusCode(), ok.body());
        assertEquals("3.000", bal(serialV, locA));
        assertEquals(409, o.post("/api/stock-ops/serials/receive", "{\"locationId\":\"" + locB + "\",\"variantId\":\"" + serialV + "\",\"serials\":[\"" + IMEI2 + "\"],\"unitCost\":600}").statusCode(), "a serial exists once");
        var tr = o.post("/api/stock-ops/transfers", xfer(locA, locB, serialV, "1"));
        assertEquals(422, tr.statusCode(), "serial transfers are a documented limitation");

        var tl = o.post("/api/sales/tills", "{\"locationId\":\"" + locA + "\",\"code\":\"OT1\",\"name\":\"Ops till\"}"); till = json(tl.body(), "id");
        var sh = o.post("/api/sales/shifts", "{\"tillId\":\"" + till + "\",\"openingFloat\":0}");
        assertEquals(201, sh.statusCode(), sh.body()); shift = json(sh.body(), "id");
        String line = "{\"variantId\":\"" + serialV + "\",\"quantity\":1,\"serials\":[\"" + IMEI1 + "\"]}";
        String pay = "[{\"method\":\"CASH\",\"amount\":1000}]";
        assertEquals(422, o.post("/api/sales/invoices", "{\"shiftId\":\"" + shift + "\",\"lines\":[{\"variantId\":\"" + serialV + "\",\"quantity\":1}],\"payments\":" + pay + "}").statusCode(), "must scan a serial");
        assertEquals(422, o.post("/api/sales/invoices", "{\"shiftId\":\"" + shift + "\",\"lines\":[{\"variantId\":\"" + serialV + "\",\"quantity\":2,\"serials\":[\"" + IMEI1 + "\"]}],\"payments\":" + pay + "}").statusCode(), "count must match");
        var s = o.post("/api/sales/invoices", "{\"shiftId\":\"" + shift + "\",\"lines\":[" + line + "],\"payments\":" + pay + "}");
        assertEquals(201, s.statusCode(), s.body());
        String saleId = json(s.body(), "id");
        String lineId = s.body().substring(s.body().indexOf("\"lines\":[{\"id\":\"") + 16, s.body().indexOf("\"lines\":[{\"id\":\"") + 52);
        assertEquals("2.000", bal(serialV, locA));
        var info = o.get("/api/stock-ops/serials/" + IMEI1);
        assertEquals(200, info.statusCode(), info.body());
        assertTrue(info.body().contains("\"status\":\"SOLD\"") && info.body().contains("IN_WARRANTY"), info.body());
        assertEquals(String.valueOf(java.time.LocalDate.now().plusMonths(12)), q("SELECT warranty_until FROM serial_unit WHERE serial='" + IMEI1 + "'"));
        var again = o.post("/api/sales/invoices", "{\"shiftId\":\"" + shift + "\",\"lines\":[" + line + "],\"payments\":" + pay + "}");
        assertEquals(409, again.statusCode(), "a sold unit cannot be sold again: " + again.body());
        assertEquals("2.000", bal(serialV, locA), "the refused sale must not move stock");
        var wrong = o.post("/api/sales/returns", "{\"saleId\":\"" + saleId + "\",\"shiftId\":\"" + shift + "\",\"reason\":\"changed mind\",\"refundMethod\":\"CASH\",\"lines\":[{\"saleLineId\":\"" + lineId + "\",\"quantity\":1,\"disposition\":\"RESTOCK\",\"serials\":[\"" + IMEI2 + "\"]}]}");
        assertEquals(422, wrong.statusCode(), "cannot return a serial that was not on this sale: " + wrong.body());
        var ret = o.post("/api/sales/returns", "{\"saleId\":\"" + saleId + "\",\"shiftId\":\"" + shift + "\",\"reason\":\"changed mind\",\"refundMethod\":\"CASH\",\"lines\":[{\"saleLineId\":\"" + lineId + "\",\"quantity\":1,\"disposition\":\"RESTOCK\",\"serials\":[\"" + IMEI1 + "\"]}]}");
        assertEquals(201, ret.statusCode(), ret.body());
        assertEquals("IN_STOCK", q("SELECT status FROM serial_unit WHERE serial='" + IMEI1 + "'"));
        assertEquals("3.000", bal(serialV, locA));
        assertEquals(404, o.get("/api/stock-ops/serials/000000000000000").statusCode());
    }

    @Test @Order(5) void repackConservesValueAndRequiresReasonForWastage() throws Exception {
        Client o = owner();
        open(o, locA, bag, "70", "100");
        String out1 = "{\"variantId\":\"" + p1 + "\",\"quantity\":20,\"basisQty\":1}", out2 = "{\"variantId\":\"" + p2 + "\",\"quantity\":10,\"basisQty\":2}", out5 = "{\"variantId\":\"" + p5 + "\",\"quantity\":4,\"basisQty\":5}";
        var over = o.post("/api/stock-ops/repack", "{\"locationId\":\"" + locA + "\",\"inputVariantId\":\"" + bag + "\",\"inputQty\":50,\"outputs\":[" + out1 + "," + out2 + "," + out5 + "]}");
        assertEquals(422, over.statusCode(), "cannot make 60 kg of packs out of 50 kg: " + over.body());
        assertEquals("70.000", bal(bag, locA), "a refused repack moves nothing");
        var r = o.post("/api/stock-ops/repack", "{\"locationId\":\"" + locA + "\",\"inputVariantId\":\"" + bag + "\",\"inputQty\":60,\"outputs\":[" + out1 + "," + out2 + "," + out5 + "]}");
        assertEquals(201, r.statusCode(), r.body());
        assertEquals("10.000", bal(bag, locA)); assertEquals("20.000", bal(p1, locA)); assertEquals("10.000", bal(p2, locA)); assertEquals("4.000", bal(p5, locA));
        assertEquals("100.0000", q("SELECT avg_cost FROM stock_balance WHERE variant_id='" + p1 + "' AND location_id='" + locA + "'"), "1 kg pack costs 100/kg");
        assertEquals("200.0000", q("SELECT avg_cost FROM stock_balance WHERE variant_id='" + p2 + "' AND location_id='" + locA + "'"));
        assertEquals("500.0000", q("SELECT avg_cost FROM stock_balance WHERE variant_id='" + p5 + "' AND location_id='" + locA + "'"));
        // wastage: 10 kg in, 9 kg of packs out = 10% > 2% tolerance
        String w = "{\"locationId\":\"" + locA + "\",\"inputVariantId\":\"" + bag + "\",\"inputQty\":10,\"outputs\":[{\"variantId\":\"" + p1 + "\",\"quantity\":9,\"basisQty\":1}]";
        assertEquals(422, o.post("/api/stock-ops/repack", w + "}").statusCode(), "large wastage needs a reason");
        var ok = o.post("/api/stock-ops/repack", w + ",\"wastageReason\":\"spillage while weighing\"}");
        assertEquals(201, ok.statusCode(), ok.body());
        assertTrue(ok.body().contains("\"wastageQty\":1"), ok.body());
        assertEquals("0.000", bal(bag, locA)); assertEquals("29.000", bal(p1, locA));
        // all 1000 of the wasted bag's cost lands on the 9 packs: value is conserved
        assertEquals(0, bd(gl("1200", locA)).compareTo(bd(q("SELECT coalesce(sum(on_hand*avg_cost),0) FROM stock_balance WHERE location_id='" + locA + "'")).setScale(2, java.math.RoundingMode.HALF_UP)), "books equal stock valuation after repacking");
    }

    @Test @Order(6) void bomAssemblyConsumesComponentsAtCost() throws Exception {
        Client o = owner();
        open(o, locA, c1, "10", "10"); open(o, locA, c2, "10", "5");
        var b = o.post("/api/stock-ops/boms", "{\"name\":\"Gift box\",\"outputVariantId\":\"" + box + "\",\"outputQty\":1,\"components\":[{\"variantId\":\"" + c1 + "\",\"quantity\":2},{\"variantId\":\"" + c2 + "\",\"quantity\":1}]}");
        assertEquals(201, b.statusCode(), b.body()); String bomId = json(b.body(), "id");
        assertEquals(409, o.post("/api/stock-ops/boms", "{\"name\":\"Gift box\",\"outputVariantId\":\"" + box + "\",\"outputQty\":1,\"components\":[{\"variantId\":\"" + c1 + "\",\"quantity\":1}]}").statusCode(), "unique name");
        assertEquals(422, o.post("/api/stock-ops/boms", "{\"name\":\"Loop\",\"outputVariantId\":\"" + box + "\",\"outputQty\":1,\"components\":[{\"variantId\":\"" + box + "\",\"quantity\":1}]}").statusCode(), "self-component");
        assertEquals(409, o.post("/api/stock-ops/assemble", "{\"locationId\":\"" + locA + "\",\"bomId\":\"" + bomId + "\",\"batches\":6}").statusCode(), "only 10 of C1: 6 boxes need 12");
        assertEquals("10.000", bal(c1, locA), "failed assembly must not consume anything");
        var a = o.post("/api/stock-ops/assemble", "{\"locationId\":\"" + locA + "\",\"bomId\":\"" + bomId + "\",\"batches\":3}");
        assertEquals(201, a.statusCode(), a.body());
        assertEquals("4.000", bal(c1, locA)); assertEquals("7.000", bal(c2, locA)); assertEquals("3.000", bal(box, locA));
        assertEquals("25.0000", q("SELECT avg_cost FROM stock_balance WHERE variant_id='" + box + "' AND location_id='" + locA + "'"));
        assertEquals(0, bd(gl("1200", locA)).compareTo(bd(q("SELECT coalesce(sum(on_hand*avg_cost),0) FROM stock_balance WHERE location_id='" + locA + "'")).setScale(2, java.math.RoundingMode.HALF_UP)), "books equal stock valuation");
        assertEquals("0", q("SELECT count(*) FROM (SELECT entry_id FROM journal_line GROUP BY entry_id HAVING sum(debit) <> sum(credit)) t"), "every entry balances");
    }

    @Test @Order(7) void cashiersCannotRunStockOperations() throws Exception {
        UUID u = UUID.randomUUID();
        x("INSERT INTO app_user(id, username, display_name, password_hash, must_change_password) VALUES ('" + u + "','cash9','cash9','" + new BCryptPasswordEncoder(4).encode(SHOP_PW) + "', false)");
        x("INSERT INTO user_role_assignment(user_id, role_id, location_id) SELECT '" + u + "', r.id, '" + locA + "' FROM role r WHERE r.code='CASHIER'");
        Client c = new Client(); assertEquals(200, c.login("cash9", SHOP_PW).statusCode());
        assertEquals(403, c.post("/api/stock-ops/transfers", xfer(locA, locB, plain, "1")).statusCode());
        assertEquals(403, c.post("/api/stock-ops/counts", "{\"locationId\":\"" + locA + "\"}").statusCode());
        assertEquals(403, c.post("/api/stock-ops/repack", "{\"locationId\":\"" + locA + "\",\"inputVariantId\":\"" + bag + "\",\"inputQty\":1,\"outputs\":[{\"variantId\":\"" + p1 + "\",\"quantity\":1,\"basisQty\":1}]}").statusCode());
        assertEquals(403, c.post("/api/stock-ops/boms", "{\"name\":\"x\",\"outputVariantId\":\"" + box + "\",\"outputQty\":1,\"components\":[{\"variantId\":\"" + c1 + "\",\"quantity\":1}]}").statusCode());
    }
}
