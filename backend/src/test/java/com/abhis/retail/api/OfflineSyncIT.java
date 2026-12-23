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
class OfflineSyncIT extends AbstractApiIT {
    static String q(String sql) throws Exception { try (Connection c = db(); Statement s = c.createStatement(); ResultSet rs = s.executeQuery(sql)) { rs.next(); return rs.getString(1); } }
    static void x(String sql) throws Exception { try (Connection c = db(); Statement s = c.createStatement()) { s.execute(sql); } }

    static String loc, item, shift;

    Client owner() throws Exception { Client c = new Client(); c.login("owner", OWNER_PW); return c; }
    Client user(String n) throws Exception { Client c = new Client(); assertEquals(200, c.login(n, SHOP_PW).statusCode()); return c; }
    String item(String clientId, String shiftId, int qty) {
        return "{\"clientSaleId\":\"" + clientId + "\",\"sale\":{\"shiftId\":\"" + shiftId + "\",\"lines\":[{\"variantId\":\"" + item + "\",\"quantity\":" + qty + "}],\"payments\":[{\"method\":\"CASH\",\"amount\":" + (105 * qty) + "}]}}";
    }
    String stock() throws Exception { return q("SELECT coalesce(sum(on_hand),0) FROM stock_balance WHERE variant_id='" + item + "'"); }

    @Test @Order(1) void setup() throws Exception {
        String entity = q("SELECT id FROM org_entity LIMIT 1");
        x("INSERT INTO location(entity_id, code, name, location_type, state_code) VALUES ('" + entity + "','OFF-A','Offline A','STORE','29')");
        loc = q("SELECT id FROM location WHERE code='OFF-A'");
        UUID u = UUID.randomUUID();
        x("INSERT INTO app_user(id, username, display_name, password_hash, must_change_password) VALUES ('" + u + "','ocash','ocash','" + new BCryptPasswordEncoder(4).encode(SHOP_PW) + "', false)");
        x("INSERT INTO user_role_assignment(user_id, role_id, location_id) SELECT '" + u + "', r.id, '" + loc + "' FROM role r WHERE r.code='CASHIER'");
        x("INSERT INTO tax_class(code, name) VALUES ('OFF5','five off')");
        x("INSERT INTO tax_rule(tax_class_id, gst_rate_pct, valid_from, source_reference) SELECT id, 5, '2020-01-01', 'TEST FIXTURE - not a legal reference' FROM tax_class WHERE code='OFF5'");
        Client o = owner();
        var p = o.post("/api/catalogue/products", "{\"name\":\"Offline item\",\"itemType\":\"STOCKED\",\"trackingMode\":\"NONE\",\"baseUom\":\"PCS\",\"taxClassId\":\"" + q("SELECT id FROM tax_class WHERE code='OFF5'") + "\",\"variants\":[{\"sku\":\"OFF-1\",\"standardMrp\":105,\"standardSellingPrice\":105}]}");
        assertEquals(201, p.statusCode(), p.body());
        int i = p.body().indexOf("\"variants\":[{\"id\":\""); item = p.body().substring(i + 19, i + 55);
        String pid = q("SELECT product_id FROM product_variant WHERE id='" + item + "'");
        assertEquals(200, o.post("/api/catalogue/products/" + pid + "/lifecycle", "{\"to\":\"ACTIVE\",\"version\":" + q("SELECT version FROM product WHERE id='" + pid + "'") + "}").statusCode());
        assertEquals(201, o.post("/api/inventory/movements", "{\"locationId\":\"" + loc + "\",\"variantId\":\"" + item + "\",\"type\":\"OPENING\",\"quantity\":3,\"unitCost\":60}").statusCode());
        String till = json(o.post("/api/sales/tills", "{\"locationId\":\"" + loc + "\",\"code\":\"OF1\",\"name\":\"Offline till\"}").body(), "id");
        var sh = user("ocash").post("/api/sales/shifts", "{\"tillId\":\"" + till + "\",\"openingFloat\":0}");
        assertEquals(201, sh.statusCode(), sh.body()); shift = json(sh.body(), "id");
    }

    @Test @Order(2) void syncCreatesWhatItCanAndParksTheRestWithoutLosingAnything() throws Exception {
        Client c = user("ocash");
        String batch = "{\"sales\":[" + item("dev1-sale-0001", shift, 1) + "," + item("dev1-sale-0002", shift, 5) + "," + item("dev1-sale-0003", UUID.randomUUID().toString(), 1) + "]}";
        var r = c.post("/api/offline/sales/sync", batch);
        assertEquals(200, r.statusCode(), r.body());
        assertTrue(r.body().contains("\"created\":1") && r.body().contains("\"parked\":2"), r.body());
        assertEquals("2.000", stock(), "one unit sold; the oversold and the orphaned sale did not touch stock");
        assertEquals("2", q("SELECT count(*) FROM offline_sale_exception WHERE status='OPEN' AND client_sale_id LIKE 'dev1-%'"));
        String oversold = q("SELECT reason FROM offline_sale_exception WHERE client_sale_id='dev1-sale-0002'");
        assertTrue(oversold.toLowerCase().contains("available") || oversold.toLowerCase().contains("stock"), oversold);
        assertTrue(q("SELECT payload FROM offline_sale_exception WHERE client_sale_id='dev1-sale-0002'").contains(item), "the original payload is kept");
        assertEquals("1", q("SELECT count(*) FROM sale WHERE idempotency_key = 'offline:dev1-sale-0001'"));
    }

    @Test @Order(3) void retriesAreIdempotent() throws Exception {
        Client c = user("ocash");
        String batch = "{\"sales\":[" + item("dev1-sale-0001", shift, 1) + "," + item("dev1-sale-0002", shift, 5) + "]}";
        var r = c.post("/api/offline/sales/sync", batch);
        assertEquals(200, r.statusCode(), r.body());
        assertTrue(r.body().contains("\"duplicates\":1") && r.body().contains("\"created\":0") && r.body().contains("\"parked\":1"), r.body());
        assertEquals("2.000", stock(), "a second send of the same batch sells nothing again");
        assertEquals("2", q("SELECT count(*) FROM offline_sale_exception WHERE client_sale_id LIKE 'dev1-%'"), "no duplicate exceptions either");
        assertEquals(422, c.post("/api/offline/sales/sync", "{\"sales\":[" + item("dev1-sale-0009", shift, 1) + "," + item("dev1-sale-0009", shift, 1) + "]}").statusCode(), "same id twice in one batch");
        assertEquals(422, c.post("/api/offline/sales/sync", "{\"sales\":[]}").statusCode());
        assertEquals(422, c.post("/api/offline/sales/sync", "{\"sales\":[{\"clientSaleId\":\"x\",\"sale\":{}}]}").statusCode());
    }

    @Test @Order(4) void managersResolveExceptionsAndCashiersCannot() throws Exception {
        assertEquals(403, user("ocash").get("/api/offline/exceptions").statusCode());
        Client o = owner();
        var list = o.get("/api/offline/exceptions?status=OPEN");
        assertEquals(200, list.statusCode(), list.body());
        String id = json(list.body().substring(list.body().indexOf("dev1-sale-0002") - 120), "id");
        var payload = o.get("/api/offline/exceptions/" + id + "/payload");
        assertEquals(200, payload.statusCode());
        assertEquals(422, o.post("/api/offline/exceptions/" + id + "/resolve", "{\"resolution\":\"\"}").statusCode());
        assertEquals(200, o.post("/api/offline/exceptions/" + id + "/resolve", "{\"resolution\":\"Customer refunded in cash; item was out of stock\"}").statusCode());
        assertEquals(409, o.post("/api/offline/exceptions/" + id + "/resolve", "{\"resolution\":\"again\"}").statusCode());
        assertEquals("RESOLVED", q("SELECT status FROM offline_sale_exception WHERE id='" + id + "'"));
    }

    @Test @Order(5) void restaurantApiDoesNotExistWhileTheFeatureIsOff() throws Exception {
        assertEquals(404, owner().get("/api/restaurant/tables?locationId=" + loc).statusCode());
    }
}
