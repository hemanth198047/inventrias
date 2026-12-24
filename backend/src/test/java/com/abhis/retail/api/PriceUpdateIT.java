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
class PriceUpdateIT extends AbstractApiIT {
    static String variantId; static int version;
    static String q(String sql) throws Exception { try (Connection c = db(); Statement s = c.createStatement(); ResultSet rs = s.executeQuery(sql)) { rs.next(); return rs.getString(1); } }
    static void x(String sql) throws Exception { try (Connection c = db(); Statement s = c.createStatement()) { s.execute(sql); } }

    @Test @Order(1) void create() throws Exception {
        Client o = new Client(); assertEquals(200, o.login("owner", OWNER_PW).statusCode());
        var r = o.post("/api/catalogue/products", "{\"name\":\"Price Test\",\"itemType\":\"STOCKED\",\"trackingMode\":\"NONE\",\"baseUom\":\"PCS\",\"variants\":[{\"sku\":\"PUP-1\",\"standardMrp\":100,\"standardCost\":60,\"standardSellingPrice\":90,\"barcodes\":[{\"origin\":\"INTERNAL_GENERATED\",\"symbology\":\"EAN13\"}]}]}");
        assertEquals(201, r.statusCode(), r.body());
        variantId = q("SELECT id FROM product_variant WHERE sku='PUP-1'"); version = Integer.parseInt(q("SELECT version FROM product_variant WHERE sku='PUP-1'"));
    }

    @Test @Order(2) void pricesChangeAndAreAudited() throws Exception {
        Client o = new Client(); o.login("owner", OWNER_PW);
        var r = o.put("/api/catalogue/variants/" + variantId + "/prices", "{\"standardMrp\":120,\"standardCost\":65.5,\"standardSellingPrice\":110,\"version\":" + version + "}");
        assertEquals(200, r.statusCode(), r.body());
        assertEquals("120.00", q("SELECT standard_mrp FROM product_variant WHERE sku='PUP-1'")); assertEquals("110.00", q("SELECT standard_selling_price FROM product_variant WHERE sku='PUP-1'"));
        assertEquals("65.5000", q("SELECT standard_cost FROM product_variant WHERE sku='PUP-1'"));
        String detail = q("SELECT detail::text FROM audit_log WHERE action='VARIANT_PRICES_CHANGED' ORDER BY id DESC LIMIT 1");
        assertTrue(detail.contains("90.00") && detail.contains("110.00"), "old and new prices are both recorded: " + detail);
        assertTrue(o.get("/api/catalogue/lookup?code=PUP-1").body().contains("\"standardSellingPrice\":110.00"));
    }

    @Test @Order(3) void rulesAreEnforced() throws Exception {
        Client o = new Client(); o.login("owner", OWNER_PW);
        int v = Integer.parseInt(q("SELECT version FROM product_variant WHERE sku='PUP-1'"));
        assertEquals(409, o.put("/api/catalogue/variants/" + variantId + "/prices", "{\"standardMrp\":150,\"standardSellingPrice\":140,\"version\":" + (v - 1) + "}").statusCode(), "stale edit refused");
        assertEquals(422, o.put("/api/catalogue/variants/" + variantId + "/prices", "{\"standardMrp\":100,\"standardSellingPrice\":101,\"version\":" + v + "}").statusCode(), "price above MRP");
        assertEquals(422, o.put("/api/catalogue/variants/" + variantId + "/prices", "{\"standardMrp\":100,\"standardSellingPrice\":-1,\"version\":" + v + "}").statusCode(), "negative");
        assertEquals(422, o.put("/api/catalogue/variants/" + variantId + "/prices", "{\"standardMrp\":100.123,\"version\":" + v + "}").statusCode(), "too many decimals");
        assertEquals(404, o.put("/api/catalogue/variants/" + UUID.randomUUID() + "/prices", "{\"version\":0}").statusCode());
        assertEquals("120.00", q("SELECT standard_mrp FROM product_variant WHERE sku='PUP-1'"), "nothing changed by the refused calls");
    }

    @Test @Order(4) void aCashierCannotChangePrices() throws Exception {
        x("INSERT INTO app_user(id, username, display_name, password_hash, must_change_password) VALUES ('" + UUID.randomUUID() + "','prccash','c','" + new BCryptPasswordEncoder(4).encode(SHOP_PW) + "', false)");
        x("INSERT INTO user_role_assignment(user_id, role_id) SELECT (SELECT id FROM app_user WHERE username='prccash'), id FROM role WHERE code='CASHIER'");
        Client c = new Client(); assertEquals(200, c.login("prccash", SHOP_PW).statusCode());
        int v = Integer.parseInt(q("SELECT version FROM product_variant WHERE sku='PUP-1'"));
        assertEquals(403, c.put("/api/catalogue/variants/" + variantId + "/prices", "{\"standardMrp\":100,\"standardSellingPrice\":50,\"version\":" + v + "}").statusCode());
    }
}
