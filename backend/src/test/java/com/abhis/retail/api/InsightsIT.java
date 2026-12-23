package com.abhis.retail.api;

import org.junit.jupiter.api.*;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class InsightsIT extends AbstractApiIT {
    static String q(String sql) throws Exception { try (Connection c = db(); Statement s = c.createStatement(); ResultSet rs = s.executeQuery(sql)) { rs.next(); return rs.getString(1); } }
    static void x(String sql) throws Exception { try (Connection c = db(); Statement s = c.createStatement()) { s.execute(sql); } }

    static String loc, loc2, itemA, itemB, supplier, shift;

    Client owner() throws Exception { Client c = new Client(); c.login("owner", OWNER_PW); return c; }
    Client user(String name) throws Exception { Client c = new Client(); assertEquals(200, c.login(name, SHOP_PW).statusCode()); return c; }
    void addUser(String name, String role, String location) throws Exception {
        UUID u = UUID.randomUUID();
        x("INSERT INTO app_user(id, username, display_name, password_hash, must_change_password) VALUES ('" + u + "','" + name + "','" + name + "','" + new BCryptPasswordEncoder(4).encode(SHOP_PW) + "', false)");
        x("INSERT INTO user_role_assignment(user_id, role_id, location_id) SELECT '" + u + "', r.id, '" + location + "' FROM role r WHERE r.code='" + role + "'");
    }
    String product(Client o, String sku, String taxClass, String price) throws Exception {
        var r = o.post("/api/catalogue/products", "{\"name\":\"" + sku + " item\",\"itemType\":\"STOCKED\",\"trackingMode\":\"NONE\",\"baseUom\":\"PCS\",\"taxClassId\":\"" + taxClass + "\",\"variants\":[{\"sku\":\"" + sku + "\",\"standardMrp\":" + price + ",\"standardSellingPrice\":" + price + "}]}");
        assertEquals(201, r.statusCode(), r.body());
        int i = r.body().indexOf("\"variants\":[{\"id\":\""); String v = r.body().substring(i + 19, i + 55);
        String pid = q("SELECT product_id FROM product_variant WHERE id='" + v + "'");
        assertEquals(200, o.post("/api/catalogue/products/" + pid + "/lifecycle", "{\"to\":\"ACTIVE\",\"version\":" + q("SELECT version FROM product WHERE id='" + pid + "'") + "}").statusCode());
        return v;
    }

    @Test @Order(1) void setupAndTrade() throws Exception {
        String entity = q("SELECT id FROM org_entity LIMIT 1");
        x("INSERT INTO location(entity_id, code, name, location_type, state_code) VALUES ('" + entity + "','IN-A','Insight A','STORE','29'),('" + entity + "','IN-B','Insight B','STORE','29')");
        loc = q("SELECT id FROM location WHERE code='IN-A'"); loc2 = q("SELECT id FROM location WHERE code='IN-B'");
        x("INSERT INTO tax_class(code, name) VALUES ('IN5','five in')");
        x("INSERT INTO tax_rule(tax_class_id, gst_rate_pct, valid_from, source_reference) SELECT id, 5, '2020-01-01', 'TEST FIXTURE - not a legal reference' FROM tax_class WHERE code='IN5'");
        addUser("icash", "CASHIER", loc); addUser("imgr2", "MANAGER", loc2);
        Client o = owner(); String t5 = q("SELECT id FROM tax_class WHERE code='IN5'");
        itemA = product(o, "IN-A1", t5, "105"); itemB = product(o, "IN-B1", t5, "105");
        assertEquals(201, o.post("/api/inventory/movements", "{\"locationId\":\"" + loc + "\",\"variantId\":\"" + itemA + "\",\"type\":\"OPENING\",\"quantity\":50,\"unitCost\":60}").statusCode());
        assertEquals(201, o.post("/api/inventory/movements", "{\"locationId\":\"" + loc + "\",\"variantId\":\"" + itemB + "\",\"type\":\"OPENING\",\"quantity\":5,\"unitCost\":20}").statusCode());
        String till = json(o.post("/api/sales/tills", "{\"locationId\":\"" + loc + "\",\"code\":\"IT1\",\"name\":\"Insight till\"}").body(), "id");
        shift = json(o.post("/api/sales/shifts", "{\"tillId\":\"" + till + "\",\"openingFloat\":0}").body(), "id");
        var s = o.post("/api/sales/invoices", "{\"shiftId\":\"" + shift + "\",\"lines\":[{\"variantId\":\"" + itemA + "\",\"quantity\":10}],\"payments\":[{\"method\":\"CASH\",\"amount\":1050}]}");
        assertEquals(201, s.statusCode(), s.body());
        String saleId = json(s.body(), "id");
        String lineId = s.body().substring(s.body().indexOf("\"lines\":[{\"id\":\"") + 16, s.body().indexOf("\"lines\":[{\"id\":\"") + 52);
        var ret = o.post("/api/sales/returns", "{\"saleId\":\"" + saleId + "\",\"shiftId\":\"" + shift + "\",\"reason\":\"customer returned some\",\"refundMethod\":\"CASH\",\"lines\":[{\"saleLineId\":\"" + lineId + "\",\"quantity\":4,\"disposition\":\"RESTOCK\"}]}");
        assertEquals(201, ret.statusCode(), ret.body());
    }

    @Test @Order(2) void ownerOverviewMatchesHandComputedFigures() throws Exception {
        var r = owner().get("/api/insights/owner?locationId=" + loc);
        assertEquals(200, r.statusCode(), r.body());
        String b = r.body();
        assertEquals("1", json(b, "invoices"));
        assertEquals("600.00", json(b, "netSales"), "1000 invoiced less 400 returned (taxable)");
        assertEquals("30.00", json(b, "gstCollected"), "50 charged less 20 refunded");
        assertEquals("420.00", json(b, "returns"));
        assertEquals("1050.00", json(b, "averageBill"));
        assertEquals("240.00", json(b, "grossMargin"), "600 net less 6 units kept at cost 60");
        assertEquals("40.00", json(b, "marginPct"));
    }

    @Test @Order(3) void ownerOverviewStockValueAndMix() throws Exception {
        var r = owner().get("/api/insights/owner?locationId=" + loc);
        String b = r.body();
        assertEquals("2740.00", json(b, "inventoryValue"), "44 x 60 for A plus 5 x 20 for B");
        assertTrue(b.contains("\"method\":\"CASH\""), b);
        assertTrue(b.contains("\"sku\":\"IN-A1\"") && b.contains("\"netSales\":600.00"), b);
        assertEquals(200, owner().get("/api/insights/owner").statusCode(), "whole business, default range");
        assertEquals(422, owner().get("/api/insights/owner?from=2026-02-01&to=2026-01-01").statusCode());
    }

    @Test @Order(4) void accessIsLimitedByRoleAndLocation() throws Exception {
        assertEquals(403, user("icash").get("/api/insights/owner?locationId=" + loc).statusCode(), "cashiers have no owner insights");
        assertEquals(403, user("imgr2").get("/api/insights/owner?locationId=" + loc).statusCode(), "a manager of another location cannot read this one");
        var own = user("imgr2").get("/api/insights/owner?locationId=" + loc2);
        assertEquals(200, own.statusCode(), own.body());
        assertEquals("0", json(own.body(), "invoices"));
        var all = user("imgr2").get("/api/insights/owner");
        assertEquals(200, all.statusCode());
        assertFalse(all.body().contains("IN-A"), "location-limited users never see other locations' figures: " + all.body());
        assertEquals(403, user("imgr2").get("/api/insights/executive").statusCode());
    }

    @Test @Order(5) void executiveShowsComparisonAgeingAndDeadStock() throws Exception {
        x("UPDATE stock_layer SET received_at = now() - interval '120 days' WHERE variant_id = '" + itemB + "'");
        var r = owner().get("/api/insights/executive");
        assertEquals(200, r.statusCode(), r.body());
        String b = r.body();
        assertTrue(b.contains("\"code\":\"IN-A\"") && b.contains("\"netSales\":600.00"), b);
        assertTrue(b.contains("\"bucket\":\"90+\""), "item B is now old stock: " + b);
        assertTrue(b.contains("\"sku\":\"IN-B1\""), "unsold old stock is dead stock: " + b);
        assertFalse(b.contains("\"deadStock\":[{\"variantId\":\"" + itemA), "item A sells, so it is not dead stock");
        assertFalse(b.substring(b.indexOf("deadStock")).contains("IN-A1"), "item A must not appear under dead stock");
    }

    @Test @Order(6) void buyerCoverTermsAndPreviousOrder() throws Exception {
        Client o = owner();
        var c = o.get("/api/insights/buyer/cover?locationId=" + loc);
        assertEquals(200, c.statusCode(), c.body());
        String a = c.body().substring(c.body().indexOf("\"sku\":\"IN-A1\""));
        assertTrue(a.contains("\"soldLast30\":6.000") && a.contains("\"avgDaily\":0.200") && a.contains("\"daysOfCover\":220.0"), "44 available / (6 sold / 30 days): " + a);
        String b = c.body().substring(c.body().indexOf("\"sku\":\"IN-B1\""));
        assertFalse(b.substring(0, b.indexOf("}")).contains("daysOfCover"), "no sales means no cover figure, not an invented one: " + b);
        supplier = json(o.post("/api/purchasing/suppliers", "{\"code\":\"INS1\",\"name\":\"Insight supplier\",\"stateCode\":\"29\"}").body(), "id");
        assertEquals(422, o.put("/api/insights/buyer/suppliers/" + supplier + "/terms", "{\"minOrderValue\":-5}").statusCode());
        assertEquals(204, o.put("/api/insights/buyer/suppliers/" + supplier + "/terms", "{\"minOrderValue\":5000,\"leadTimeDays\":7}").statusCode());
        var chk = o.get("/api/insights/buyer/basket-check?supplierId=" + supplier + "&value=4000");
        assertTrue(chk.body().contains("\"meetsMinimum\":false") && chk.body().contains("\"shortBy\":1000.00"), chk.body());
        assertTrue(o.get("/api/insights/buyer/basket-check?supplierId=" + supplier + "&value=5000").body().contains("\"meetsMinimum\":true"));
        var none = o.get("/api/insights/buyer/previous-order?supplierId=" + supplier);
        assertTrue(none.body().contains("\"lines\":[]") && none.body().contains("\"leadTimeDays\":7"), none.body());
        var po = o.post("/api/purchasing/orders", "{\"locationId\":\"" + loc + "\",\"supplierId\":\"" + supplier + "\",\"lines\":[{\"variantId\":\"" + itemA + "\",\"quantity\":20,\"unitCost\":60}]}");
        assertEquals(201, po.statusCode(), po.body());
        String poId = json(po.body(), "id");
        var still = o.get("/api/insights/buyer/previous-order?supplierId=" + supplier);
        assertTrue(still.body().contains("\"lines\":[]"), "a draft order is not a previous order");
        var ap = o.post("/api/purchasing/orders/" + poId + "/approve", "{\"version\":" + q("SELECT version FROM purchase_order WHERE id='" + poId + "'") + "}");
        assertEquals(200, ap.statusCode(), ap.body());
        var prev = o.get("/api/insights/buyer/previous-order?supplierId=" + supplier);
        assertTrue(prev.body().contains("\"sku\":\"IN-A1\"") && prev.body().contains("\"lastQty\":20") && prev.body().contains("\"lastUnitCost\":60"), prev.body());
        assertEquals(403, user("icash").get("/api/insights/buyer/cover?locationId=" + loc).statusCode());
    }
}
