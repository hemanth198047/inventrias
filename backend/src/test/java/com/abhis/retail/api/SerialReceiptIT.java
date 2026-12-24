package com.abhis.retail.api;

import org.junit.jupiter.api.*;
import org.springframework.boot.test.context.SpringBootTest;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;

import static org.junit.jupiter.api.Assertions.*;

/** Receiving serial-numbered goods (IMEI phones) against a purchase order, and taking the receipt back. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class SerialReceiptIT extends AbstractApiIT {
    static String q(String sql) throws Exception { try (Connection c = db(); Statement s = c.createStatement(); ResultSet rs = s.executeQuery(sql)) { rs.next(); return rs.getString(1); } }
    static void x(String sql) throws Exception { try (Connection c = db(); Statement s = c.createStatement()) { s.execute(sql); } }
    Client owner() throws Exception { Client c = new Client(); assertEquals(200, c.login("owner", OWNER_PW).statusCode()); return c; }
    static String loc, supplier, variant, po, poLine, grn;
    // Valid IMEIs (15 digits, Luhn) distinct from other tests
    static final String I1 = "860012345000115", I2 = "860012345000123", I3 = "860012345000131";

    @Test @Order(1) void setup() throws Exception {
        String entity = q("SELECT id FROM org_entity LIMIT 1");
        x("INSERT INTO location(entity_id, code, name, location_type, state_code) VALUES ('" + entity + "','SRL-A','Serial A','STORE','29')");
        loc = q("SELECT id FROM location WHERE code='SRL-A'");
        x("INSERT INTO tax_class(code, name) VALUES ('SRL18','Serial test eighteen')");
        String tc = q("SELECT id FROM tax_class WHERE code='SRL18'");
        x("INSERT INTO tax_rule(tax_class_id, gst_rate_pct, valid_from, source_reference) VALUES ('" + tc + "', 18, '2020-01-01', 'TEST FIXTURE - not a legal reference')");
        Client o = owner();
        var p = o.post("/api/catalogue/products", "{\"name\":\"Serial Phone\",\"itemType\":\"STOCKED\",\"trackingMode\":\"SERIAL\",\"serialKind\":\"IMEI\",\"warrantyMonths\":12,\"baseUom\":\"PCS\",\"taxClassId\":\"" + tc + "\",\"variants\":[{\"sku\":\"SRL-1\"}]}");
        assertEquals(201, p.statusCode(), p.body());
        int i = p.body().indexOf("\"variants\":[{\"id\":\""); variant = p.body().substring(i + 19, i + 55);
        supplier = json(o.post("/api/purchasing/suppliers", "{\"code\":\"SRLS\",\"name\":\"Serial supplier\",\"stateCode\":\"29\"}").body(), "id");
        var r = o.post("/api/purchasing/orders", "{\"locationId\":\"" + loc + "\",\"supplierId\":\"" + supplier + "\",\"lines\":[{\"variantId\":\"" + variant + "\",\"quantity\":3,\"unitCost\":10000.00}]}");
        assertEquals(201, r.statusCode(), r.body());
        po = json(r.body(), "id"); int j = r.body().indexOf("\"lines\":[{\"id\":\""); poLine = r.body().substring(j + 16, j + 52);
        String ver = r.body().substring(r.body().lastIndexOf("\"version\":") + 10).replaceAll("[^0-9].*", "");
        assertEquals(200, o.post("/api/purchasing/orders/" + po + "/approve", "{\"version\":" + ver + "}").statusCode());
    }

    String receipt(String qty, String serialsJson, String key) {
        return "{\"locationId\":\"" + loc + "\",\"supplierId\":\"" + supplier + "\",\"poId\":\"" + po + "\",\"idempotencyKey\":\"" + key + "\",\"lines\":[{\"poLineId\":\"" + poLine + "\",\"variantId\":\"" + variant + "\",\"quantity\":" + qty + serialsJson + "}]}";
    }

    @Test @Order(2) void receiptNeedsOneValidDistinctSerialPerUnit() throws Exception {
        Client o = owner();
        assertEquals(422, o.post("/api/purchasing/receipts", receipt("2", "", "s-none")).statusCode(), "serial item needs serials");
        var few = o.post("/api/purchasing/receipts", receipt("2", ",\"serials\":[\"" + I1 + "\"]", "s-few"));
        assertEquals(422, few.statusCode()); assertTrue(few.body().contains("must equal the quantity"), few.body());
        assertEquals(422, o.post("/api/purchasing/receipts", receipt("2", ",\"serials\":[\"" + I1 + "\",\"" + I1 + "\"]", "s-dup")).statusCode(), "same serial twice");
        assertEquals(422, o.post("/api/purchasing/receipts", receipt("2", ",\"serials\":[\"" + I1 + "\",\"123456789012345\"]", "s-bad")).statusCode(), "bad IMEI check digit");
        assertEquals("0", q("SELECT count(*) FROM goods_receipt WHERE po_id = '" + po + "'"), "refused attempts wrote nothing");
        assertEquals("0", q("SELECT count(*) FROM serial_unit WHERE variant_id = '" + variant + "'"));
    }

    @Test @Order(3) void receivingRegistersUnitsInStockAtLandedCost() throws Exception {
        var r = owner().post("/api/purchasing/receipts", receipt("2", ",\"serials\":[\"" + I1 + "\",\"" + I2 + "\"]", "s-ok"));
        assertEquals(201, r.statusCode(), r.body());
        grn = json(r.body(), "id");
        assertEquals("2", q("SELECT count(*) FROM serial_unit WHERE variant_id='" + variant + "' AND status='IN_STOCK' AND location_id='" + loc + "'"));
        assertEquals("2.000", q("SELECT on_hand FROM stock_balance WHERE variant_id='" + variant + "' AND location_id='" + loc + "'"));
        assertEquals("10000.0000", q("SELECT cost FROM serial_unit WHERE serial='" + I1 + "'"));
        // a serial that already exists cannot be received again
        var again = owner().post("/api/purchasing/receipts", receipt("1", ",\"serials\":[\"" + I2 + "\"]", "s-again"));
        assertEquals(409, again.statusCode(), again.body());
        // replaying the same key does not create extra units
        var replay = owner().post("/api/purchasing/receipts", receipt("2", ",\"serials\":[\"" + I1 + "\",\"" + I2 + "\"]", "s-ok"));
        assertTrue(replay.statusCode() == 200 || replay.statusCode() == 201 || replay.statusCode() == 409, replay.body());
        assertEquals("2", q("SELECT count(*) FROM serial_unit WHERE variant_id='" + variant + "'"));
        assertEquals("2.000", q("SELECT on_hand FROM stock_balance WHERE variant_id='" + variant + "' AND location_id='" + loc + "'"));
    }

    @Test @Order(4) void receiptCannotBeReversedOnceAUnitHasLeftStock() throws Exception {
        x("UPDATE serial_unit SET status='DAMAGED', location_id=NULL WHERE serial='" + I2 + "'");
        var r = owner().post("/api/purchasing/receipts/" + grn + "/reverse", "{\"reason\":\"Wrong delivery\"}");
        assertEquals(409, r.statusCode(), r.body()); assertTrue(r.body().contains(I2), r.body());
        assertEquals("2", q("SELECT count(*) FROM serial_unit WHERE variant_id='" + variant + "'"), "nothing removed by the refused reversal");
        assertEquals("POSTED", q("SELECT status FROM goods_receipt WHERE id='" + grn + "'"));
        x("UPDATE serial_unit SET status='IN_STOCK', location_id='" + loc + "' WHERE serial='" + I2 + "'");
    }

    @Test @Order(5) void reversalRemovesTheUnitsAndTheStock() throws Exception {
        var r = owner().post("/api/purchasing/receipts/" + grn + "/reverse", "{\"reason\":\"Wrong delivery\"}");
        assertEquals(200, r.statusCode(), r.body());
        assertEquals("0", q("SELECT count(*) FROM serial_unit WHERE variant_id='" + variant + "'"));
        assertEquals("0.000", q("SELECT on_hand FROM stock_balance WHERE variant_id='" + variant + "' AND location_id='" + loc + "'"));
        // the serial can be received again afterwards
        var again = owner().post("/api/purchasing/receipts", receipt("1", ",\"serials\":[\"" + I3 + "\"]", "s-after"));
        assertEquals(201, again.statusCode(), again.body());
    }

    @Test @Order(6) void serialsOnANonSerialItemAreRefused() throws Exception {
        String entity = q("SELECT id FROM org_entity LIMIT 1");
        var p = owner().post("/api/catalogue/products", "{\"name\":\"Plain Cable\",\"itemType\":\"STOCKED\",\"trackingMode\":\"NONE\",\"baseUom\":\"PCS\",\"variants\":[{\"sku\":\"SRL-2\"}]}");
        assertEquals(201, p.statusCode(), p.body());
        int i = p.body().indexOf("\"variants\":[{\"id\":\""); String v = p.body().substring(i + 19, i + 55);
        var r = owner().post("/api/purchasing/receipts", "{\"locationId\":\"" + loc + "\",\"supplierId\":\"" + supplier + "\",\"lines\":[{\"variantId\":\"" + v + "\",\"quantity\":1,\"unitCost\":5,\"serials\":[\"ABC123\"]}]}");
        assertEquals(422, r.statusCode(), r.body());
    }
}
