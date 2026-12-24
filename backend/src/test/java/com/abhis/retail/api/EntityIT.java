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
class EntityIT extends AbstractApiIT {
    static String q(String sql) throws Exception { try (Connection c = db(); Statement s = c.createStatement(); ResultSet rs = s.executeQuery(sql)) { rs.next(); return rs.getString(1); } }
    static void x(String sql) throws Exception { try (Connection c = db(); Statement s = c.createStatement()) { s.execute(sql); } }
    Client owner() throws Exception { Client c = new Client(); assertEquals(200, c.login("owner", OWNER_PW).statusCode()); return c; }
    static int version(String body) { return Integer.parseInt(json(body, "version")); }

    @Test @Order(1) void ownerReadsAndUpdatesTheBusinessDetailsAndItIsAudited() throws Exception {
        Client o = owner();
        var g = o.get("/api/entity"); assertEquals(200, g.statusCode(), g.body());
        var put = o.put("/api/entity", "{\"name\":\"Abhis Corner\",\"legalName\":\"Abhis Corner Pvt Ltd\",\"pan\":\"ABCDE1234F\",\"gstin\":\"29ABCDE1234F1Z5\",\"stateCode\":\"29\",\"version\":" + version(g.body()) + "}");
        assertEquals(200, put.statusCode(), put.body());
        assertTrue(put.body().contains("\"gstin\":\"29ABCDE1234F1Z5\"") && put.body().contains("\"legalName\":\"Abhis Corner Pvt Ltd\""), put.body());
        assertEquals("1", q("SELECT count(*) FROM audit_log WHERE action='ENTITY_UPDATED' AND detail::text LIKE '%29ABCDE1234F1Z5%'"));
    }

    @Test @Order(2) void gstinMustAgreeWithPanStateAndFormat() throws Exception {
        Client o = owner(); int v = version(o.get("/api/entity").body());
        String base = "{\"name\":\"Abhis Corner\",\"version\":" + v;
        var panMismatch = o.put("/api/entity", base + ",\"pan\":\"ZZZZZ9999Z\",\"gstin\":\"29ABCDE1234F1Z5\"}");
        assertEquals(422, panMismatch.statusCode()); assertTrue(panMismatch.body().contains("PAN must match"), panMismatch.body());
        var stateMismatch = o.put("/api/entity", base + ",\"gstin\":\"29ABCDE1234F1Z5\",\"stateCode\":\"27\"}");
        assertEquals(422, stateMismatch.statusCode()); assertTrue(stateMismatch.body().contains("state code"), stateMismatch.body());
        assertEquals(422, o.put("/api/entity", base + ",\"gstin\":\"NOTAGSTIN\"}").statusCode());
        assertEquals(422, o.put("/api/entity", base + ",\"pan\":\"abc\"}").statusCode());
        assertEquals(422, o.put("/api/entity", "{\"name\":\"\",\"version\":" + v + "}").statusCode());
        assertEquals("29ABCDE1234F1Z5", q("SELECT gstin FROM org_entity"), "refused updates changed nothing");
    }

    @Test @Order(3) void staleVersionIsRefusedAndMissingVersionIsRejected() throws Exception {
        Client o = owner(); int v = version(o.get("/api/entity").body());
        assertEquals(409, o.put("/api/entity", "{\"name\":\"X\",\"version\":" + (v - 1) + "}").statusCode());
        assertEquals(422, o.put("/api/entity", "{\"name\":\"X\"}").statusCode());
    }

    @Test @Order(4) void aCashierCannotReadOrChangeIt() throws Exception {
        String entity = q("SELECT id FROM org_entity LIMIT 1");
        x("INSERT INTO location(entity_id, code, name, location_type) VALUES ('" + entity + "','ENT-A','Entity A','STORE')");
        UUID u = UUID.randomUUID();
        x("INSERT INTO app_user(id, username, display_name, password_hash, must_change_password) VALUES ('" + u + "','ent_cash','ent_cash','" + new BCryptPasswordEncoder(4).encode(SHOP_PW) + "', false)");
        x("INSERT INTO user_role_assignment(user_id, role_id, location_id) SELECT '" + u + "', r.id, l.id FROM role r, location l WHERE r.code='CASHIER' AND l.code='ENT-A'");
        Client c = new Client(); assertEquals(200, c.login("ent_cash", SHOP_PW).statusCode());
        assertEquals(403, c.get("/api/entity").statusCode());
        assertEquals(403, c.put("/api/entity", "{\"name\":\"Hacked\",\"version\":0}").statusCode());
        assertEquals(401, new Client().get("/api/entity").statusCode());
    }
}
