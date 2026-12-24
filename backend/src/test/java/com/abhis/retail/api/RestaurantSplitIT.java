package com.abhis.retail.api;

import org.junit.jupiter.api.*;
import org.springframework.boot.test.context.SpringBootTest;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;

import static org.junit.jupiter.api.Assertions.*;

/** Splitting a bill and moving or merging a table's order. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = "retail.features.restaurant=true")
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class RestaurantSplitIT extends AbstractApiIT {
    static String q(String sql) throws Exception { try (Connection c = db(); Statement s = c.createStatement(); ResultSet rs = s.executeQuery(sql)) { return rs.next() ? rs.getString(1) : null; } }
    static void x(String sql) throws Exception { try (Connection c = db(); Statement s = c.createStatement()) { s.execute(sql); } }
    Client owner() throws Exception { Client c = new Client(); assertEquals(200, c.login("owner", OWNER_PW).statusCode()); return c; }
    static String loc, tea, vada, s1, s2, s3, shift, order, teaLine, vadaLine, splitOrder;

    String menuItem(Client o, String sku, String price) throws Exception {
        var p = o.post("/api/catalogue/products", "{\"name\":\"" + sku + " dish\",\"itemType\":\"NON_STOCKED\",\"trackingMode\":\"NONE\",\"baseUom\":\"PCS\",\"taxClassId\":\"" + q("SELECT id FROM tax_class WHERE code='RSP5'") + "\",\"variants\":[{\"sku\":\"" + sku + "\",\"standardMrp\":" + price + ",\"standardSellingPrice\":" + price + "}]}");
        assertEquals(201, p.statusCode(), p.body());
        int i = p.body().indexOf("\"variants\":[{\"id\":\""); String v = p.body().substring(i + 19, i + 55);
        String pid = q("SELECT product_id FROM product_variant WHERE id='" + v + "'");
        assertEquals(200, o.post("/api/catalogue/products/" + pid + "/lifecycle", "{\"to\":\"ACTIVE\",\"version\":" + q("SELECT version FROM product WHERE id='" + pid + "'") + "}").statusCode());
        return v;
    }
    String table(Client o, String code) throws Exception { var t = o.post("/api/restaurant/tables", "{\"locationId\":\"" + loc + "\",\"code\":\"" + code + "\",\"seats\":4}"); assertEquals(201, t.statusCode(), t.body()); return json(t.body(), "id"); }
    String line(Client o, String kot, String variant, String qty) throws Exception { var r = o.post("/api/restaurant/orders/" + kot + "/lines", "{\"variantId\":\"" + variant + "\",\"quantity\":" + qty + "}"); assertEquals(200, r.statusCode(), r.body()); return r.body(); }

    @Test @Order(1) void setup() throws Exception {
        x("INSERT INTO location(entity_id, code, name, location_type, state_code) SELECT id,'RSP-A','Split cafe','STORE','29' FROM org_entity LIMIT 1");
        loc = q("SELECT id FROM location WHERE code='RSP-A'");
        x("INSERT INTO tax_class(code, name) VALUES ('RSP5','five rsp')");
        x("INSERT INTO tax_rule(tax_class_id, gst_rate_pct, valid_from, source_reference) SELECT id, 5, '2020-01-01', 'TEST FIXTURE - not a legal reference' FROM tax_class WHERE code='RSP5'");
        Client o = owner();
        tea = menuItem(o, "RSP-TEA", "105"); vada = menuItem(o, "RSP-VADA", "210");
        s1 = table(o, "S1"); s2 = table(o, "S2"); s3 = table(o, "S3");
        String till = json(o.post("/api/sales/tills", "{\"locationId\":\"" + loc + "\",\"code\":\"RSP1\",\"name\":\"Split till\"}").body(), "id");
        shift = json(o.post("/api/sales/shifts", "{\"tillId\":\"" + till + "\",\"openingFloat\":0}").body(), "id");
        order = json(o.post("/api/restaurant/orders", "{\"tableId\":\"" + s1 + "\"}").body(), "id");
        line(o, order, tea, "2"); line(o, order, vada, "1");
        var g = o.get("/api/restaurant/orders/" + order).body();
        teaLine = q("SELECT id FROM kot_line WHERE kot_id='" + order + "' AND variant_id='" + tea + "'"); vadaLine = q("SELECT id FROM kot_line WHERE kot_id='" + order + "' AND variant_id='" + vada + "'");
        assertNotNull(teaLine); assertNotNull(vadaLine);
    }

    @Test @Order(2) void badSplitsAreRefusedAndChangeNothing() throws Exception {
        Client o = owner();
        assertEquals(422, o.post("/api/restaurant/orders/" + order + "/split", "{\"items\":[{\"lineId\":\"" + teaLine + "\",\"quantity\":3}]}").statusCode(), "more than ordered");
        assertEquals(422, o.post("/api/restaurant/orders/" + order + "/split", "{\"items\":[]}").statusCode(), "nothing chosen");
        assertEquals(422, o.post("/api/restaurant/orders/" + order + "/split", "{\"items\":[{\"lineId\":\"" + teaLine + "\",\"quantity\":1},{\"lineId\":\"" + teaLine + "\",\"quantity\":1}]}").statusCode(), "same item twice");
        assertEquals(422, o.post("/api/restaurant/orders/" + order + "/split", "{\"items\":[{\"lineId\":\"" + java.util.UUID.randomUUID() + "\",\"quantity\":1}]}").statusCode(), "not on this order");
        assertEquals("1", q("SELECT count(*) FROM kot WHERE table_id='" + s1 + "'"));
        assertEquals("2.000", q("SELECT quantity FROM kot_line WHERE id='" + teaLine + "'"));
    }

    @Test @Order(3) void splitMovesPartOfALineAndWholeLinesToASeparateBillOnTheSameTable() throws Exception {
        Client o = owner();
        var r = o.post("/api/restaurant/orders/" + order + "/split", "{\"items\":[{\"lineId\":\"" + teaLine + "\",\"quantity\":1},{\"lineId\":\"" + vadaLine + "\",\"quantity\":1}]}");
        assertEquals(200, r.statusCode(), r.body());
        splitOrder = q("SELECT id FROM kot WHERE split_from='" + order + "'");
        assertEquals("1.000", q("SELECT quantity FROM kot_line WHERE id='" + teaLine + "'"), "source keeps one tea");
        assertEquals("1.000", q("SELECT quantity FROM kot_line WHERE kot_id='" + splitOrder + "' AND variant_id='" + tea + "'"));
        assertEquals(splitOrder, q("SELECT kot_id FROM kot_line WHERE id='" + vadaLine + "'"), "whole line moved");
        assertEquals("1", q("SELECT split_no FROM kot WHERE id='" + splitOrder + "'"));
        var tables = o.get("/api/restaurant/tables?locationId=" + loc).body();
        assertTrue(tables.contains(splitOrder) && tables.contains(order), tables);
        assertEquals(409, o.post("/api/restaurant/orders", "{\"tableId\":\"" + s1 + "\"}").statusCode(), "the table's main order is still unique");
    }

    @Test @Order(4) void eachBillIsPaidSeparately() throws Exception {
        Client o = owner();
        var a = o.post("/api/restaurant/orders/" + splitOrder + "/bill", "{\"shiftId\":\"" + shift + "\",\"payments\":[{\"method\":\"CASH\",\"amount\":315}]}");
        assertEquals(200, a.statusCode(), a.body());
        var b = o.post("/api/restaurant/orders/" + order + "/bill", "{\"shiftId\":\"" + shift + "\",\"payments\":[{\"method\":\"CASH\",\"amount\":105}]}");
        assertEquals(200, b.statusCode(), b.body());
        assertEquals("2", q("SELECT count(DISTINCT sale_id) FROM kot WHERE id IN ('" + order + "','" + splitOrder + "')"));
        assertEquals("420.00", q("SELECT sum(total) FROM sale WHERE id IN (SELECT sale_id FROM kot WHERE id IN ('" + order + "','" + splitOrder + "'))"));
    }

    @Test @Order(5) void moveToAFreeTableAndMergeOntoABusyOne() throws Exception {
        Client o = owner();
        String a = json(o.post("/api/restaurant/orders", "{\"tableId\":\"" + s2 + "\"}").body(), "id"); line(o, a, tea, "1");
        String b = json(o.post("/api/restaurant/orders", "{\"tableId\":\"" + s3 + "\"}").body(), "id"); line(o, b, vada, "2");
        assertEquals(422, o.post("/api/restaurant/orders/" + a + "/move", "{\"toTableId\":\"" + s2 + "\"}").statusCode(), "already there");
        var busy = o.post("/api/restaurant/orders/" + a + "/move", "{\"toTableId\":\"" + s3 + "\"}");
        assertEquals(409, busy.statusCode(), busy.body()); assertTrue(busy.body().contains("merge"), busy.body());
        var merged = o.post("/api/restaurant/orders/" + a + "/move", "{\"toTableId\":\"" + s3 + "\",\"merge\":true}");
        assertEquals(200, merged.statusCode(), merged.body());
        assertEquals("CANCELLED", q("SELECT status FROM kot WHERE id='" + a + "'"));
        assertEquals("2", q("SELECT count(*) FROM kot_line WHERE kot_id='" + b + "'"), "both items now on the table 3 order");
        // plain move to a free table
        var free = o.post("/api/restaurant/orders/" + b + "/move", "{\"toTableId\":\"" + s2 + "\"}");
        assertEquals(200, free.statusCode(), free.body());
        assertEquals(s2, q("SELECT table_id FROM kot WHERE id='" + b + "'"));
        // a billed order cannot move
        assertEquals(409, o.post("/api/restaurant/orders/" + order + "/move", "{\"toTableId\":\"" + s3 + "\"}").statusCode());
    }
}
