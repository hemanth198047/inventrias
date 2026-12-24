package com.abhis.retail.api;

import org.junit.jupiter.api.*;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = "retail.features.restaurant=true")
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class RestaurantIT extends AbstractApiIT {
    static String q(String sql) throws Exception { try (Connection c = db(); Statement s = c.createStatement(); ResultSet rs = s.executeQuery(sql)) { rs.next(); return rs.getString(1); } }
    static void x(String sql) throws Exception { try (Connection c = db(); Statement s = c.createStatement()) { s.execute(sql); } }

    static String loc, tea, vada, table, kot, shift, teaLine, vadaLine;

    Client owner() throws Exception { Client c = new Client(); c.login("owner", OWNER_PW); return c; }
    Client waiter() throws Exception { Client c = new Client(); assertEquals(200, c.login("waiter", SHOP_PW).statusCode()); return c; }
    String menuItem(Client o, String sku, String price) throws Exception {
        var p = o.post("/api/catalogue/products", "{\"name\":\"" + sku + " dish\",\"itemType\":\"NON_STOCKED\",\"trackingMode\":\"NONE\",\"baseUom\":\"PCS\",\"taxClassId\":\"" + q("SELECT id FROM tax_class WHERE code='RST5'") + "\",\"variants\":[{\"sku\":\"" + sku + "\",\"standardMrp\":" + price + ",\"standardSellingPrice\":" + price + "}]}");
        assertEquals(201, p.statusCode(), p.body());
        int i = p.body().indexOf("\"variants\":[{\"id\":\""); String v = p.body().substring(i + 19, i + 55);
        String pid = q("SELECT product_id FROM product_variant WHERE id='" + v + "'");
        assertEquals(200, o.post("/api/catalogue/products/" + pid + "/lifecycle", "{\"to\":\"ACTIVE\",\"version\":" + q("SELECT version FROM product WHERE id='" + pid + "'") + "}").statusCode());
        return v;
    }

    @Test @Order(0) void meReportsTheFeatureFlag() throws Exception {
        assertTrue(owner().get("/api/auth/me").body().contains("\"restaurantEnabled\":true"));
    }

    @Test @Order(1) void setup() throws Exception {
        String entity = q("SELECT id FROM org_entity LIMIT 1");
        x("INSERT INTO location(entity_id, code, name, location_type, state_code) VALUES ('" + entity + "','RST-A','Cafe','STORE','29')");
        loc = q("SELECT id FROM location WHERE code='RST-A'");
        UUID u = UUID.randomUUID();
        x("INSERT INTO app_user(id, username, display_name, password_hash, must_change_password) VALUES ('" + u + "','waiter','waiter','" + new BCryptPasswordEncoder(4).encode(SHOP_PW) + "', false)");
        x("INSERT INTO user_role_assignment(user_id, role_id, location_id) SELECT '" + u + "', r.id, '" + loc + "' FROM role r WHERE r.code='CASHIER'");
        x("INSERT INTO tax_class(code, name) VALUES ('RST5','five rst')");
        x("INSERT INTO tax_rule(tax_class_id, gst_rate_pct, valid_from, source_reference) SELECT id, 5, '2020-01-01', 'TEST FIXTURE - not a legal reference' FROM tax_class WHERE code='RST5'");
        Client o = owner();
        tea = menuItem(o, "RST-TEA", "105"); vada = menuItem(o, "RST-VADA", "210");
        assertEquals(403, waiter().post("/api/restaurant/tables", "{\"locationId\":\"" + loc + "\",\"code\":\"T1\",\"seats\":4}").statusCode(), "waiters do not set up tables");
        var t = o.post("/api/restaurant/tables", "{\"locationId\":\"" + loc + "\",\"code\":\"T1\",\"seats\":4}");
        assertEquals(201, t.statusCode(), t.body()); table = json(t.body(), "id");
        assertEquals(409, o.post("/api/restaurant/tables", "{\"locationId\":\"" + loc + "\",\"code\":\"T1\",\"seats\":2}").statusCode(), "table codes are unique per location");
        String till = json(o.post("/api/sales/tills", "{\"locationId\":\"" + loc + "\",\"code\":\"RT1\",\"name\":\"Cafe till\"}").body(), "id");
        shift = json(waiter().post("/api/sales/shifts", "{\"tillId\":\"" + till + "\",\"openingFloat\":0}").body(), "id");
    }

    @Test @Order(2) void oneOpenOrderPerTableAndKitchenFlow() throws Exception {
        Client w = waiter(), o = owner();
        var k = w.post("/api/restaurant/orders", "{\"tableId\":\"" + table + "\"}");
        assertEquals(201, k.statusCode(), k.body()); kot = json(k.body(), "id");
        assertEquals(409, w.post("/api/restaurant/orders", "{\"tableId\":\"" + table + "\"}").statusCode(), "a second open order on the same table");
        assertEquals(422, w.post("/api/restaurant/orders/" + kot + "/lines", "{\"variantId\":\"" + tea + "\",\"quantity\":0}").statusCode());
        var a = w.post("/api/restaurant/orders/" + kot + "/lines", "{\"variantId\":\"" + tea + "\",\"quantity\":2,\"note\":\"less sugar\"}");
        assertEquals(200, a.statusCode(), a.body());
        var b = w.post("/api/restaurant/orders/" + kot + "/lines", "{\"variantId\":\"" + vada + "\",\"quantity\":1}");
        teaLine = q("SELECT id FROM kot_line WHERE kot_id='" + kot + "' AND variant_id='" + tea + "'"); vadaLine = q("SELECT id FROM kot_line WHERE kot_id='" + kot + "' AND variant_id='" + vada + "'");
        var board = o.get("/api/restaurant/kitchen?locationId=" + loc);
        assertTrue(board.body().contains("less sugar") && board.body().contains("\"status\":\"NEW\""), board.body());
        assertEquals(403, w.get("/api/restaurant/kitchen?locationId=" + loc).statusCode(), "the kitchen board is the kitchen's");
        assertEquals(409, o.post("/api/restaurant/lines/" + teaLine + "/status", "{\"status\":\"READY\"}").statusCode(), "cannot skip PREPARING");
        assertEquals(403, w.post("/api/restaurant/lines/" + teaLine + "/status", "{\"status\":\"PREPARING\"}").statusCode());
        assertEquals(200, o.post("/api/restaurant/lines/" + teaLine + "/status", "{\"status\":\"PREPARING\"}").statusCode());
        assertEquals(200, o.post("/api/restaurant/lines/" + teaLine + "/status", "{\"status\":\"READY\"}").statusCode());
        assertEquals(200, o.post("/api/restaurant/lines/" + teaLine + "/status", "{\"status\":\"SERVED\"}").statusCode());
    }

    @Test @Order(3) void voidingFoodAlreadyBeingPreparedNeedsAManager() throws Exception {
        Client w = waiter(), o = owner();
        assertEquals(422, w.post("/api/restaurant/lines/" + vadaLine + "/void", "{\"reason\":\"\"}").statusCode(), "a reason is required");
        assertEquals(200, o.post("/api/restaurant/lines/" + vadaLine + "/status", "{\"status\":\"PREPARING\"}").statusCode());
        assertEquals(403, w.post("/api/restaurant/lines/" + vadaLine + "/void", "{\"reason\":\"customer left\"}").statusCode(), "already in the kitchen");
        var v = o.post("/api/restaurant/lines/" + vadaLine + "/void", "{\"reason\":\"customer left\"}");
        assertEquals(200, v.statusCode(), v.body()); assertTrue(v.body().contains("\"status\":\"VOID\""));
        assertEquals(409, o.post("/api/restaurant/lines/" + vadaLine + "/void", "{\"reason\":\"twice\"}").statusCode());
        assertEquals(403, w.post("/api/restaurant/orders/" + kot + "/cancel", "{\"reason\":\"test cancel\"}").statusCode(), "cancelling a whole order is a manager's call");
    }

    @Test @Order(4) void billingMakesAnOrdinarySaleFromWhatWasNotVoided() throws Exception {
        Client w = waiter();
        var bill = w.post("/api/restaurant/orders/" + kot + "/bill", "{\"shiftId\":\"" + shift + "\",\"payments\":[{\"method\":\"CASH\",\"amount\":210}]}");
        assertEquals(200, bill.statusCode(), bill.body());
        assertEquals("BILLED", json(bill.body(), "status"));
        String sale = json(bill.body(), "saleId");
        assertEquals("210.00", q("SELECT total FROM sale WHERE id='" + sale + "'"), "2 teas at 105; the voided vada is not billed");
        assertEquals("200.00", q("SELECT taxable FROM sale WHERE id='" + sale + "'"));
        assertEquals("5.00", q("SELECT cgst FROM sale WHERE id='" + sale + "'"));
        assertEquals(409, w.post("/api/restaurant/orders/" + kot + "/bill", "{\"shiftId\":\"" + shift + "\",\"payments\":[{\"method\":\"CASH\",\"amount\":210}]}").statusCode(), "bill once");
        assertEquals(409, w.post("/api/restaurant/orders/" + kot + "/lines", "{\"variantId\":\"" + tea + "\",\"quantity\":1}").statusCode(), "a billed order is closed");
        var again = w.post("/api/restaurant/orders", "{\"tableId\":\"" + table + "\"}");
        assertEquals(201, again.statusCode(), "the table is free again after billing");
        assertEquals(422, waiter().post("/api/restaurant/orders/" + json(again.body(), "id") + "/bill", "{\"shiftId\":\"" + shift + "\",\"payments\":[{\"method\":\"CASH\",\"amount\":1}]}").statusCode(), "an empty order cannot be billed");
    }
}
