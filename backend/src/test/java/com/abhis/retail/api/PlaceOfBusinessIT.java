package com.abhis.retail.api;

import org.junit.jupiter.api.*;
import org.springframework.boot.test.context.SpringBootTest;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.LocalDate;

import static org.junit.jupiter.api.Assertions.*;

/** A second registration (own GSTIN, other state): validation, seller details on the invoice and register, and the transfer guard. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class PlaceOfBusinessIT extends AbstractApiIT {
    static String q(String sql) throws Exception { try (Connection c = db(); Statement s = c.createStatement(); ResultSet rs = s.executeQuery(sql)) { return rs.next() ? rs.getString(1) : null; } }
    static void x(String sql) throws Exception { try (Connection c = db(); Statement s = c.createStatement()) { s.execute(sql); } }
    Client owner() throws Exception { Client c = new Client(); assertEquals(200, c.login("owner", OWNER_PW).statusCode()); return c; }
    static String tn, ka, variant, shift, oldPan, oldGstin, oldState;
    static final String TN_GSTIN = "33ABCDE1234F1Z8", KA_GSTIN = "29ABCDE1234F1Z5";

    String loc(String code, String state, String gstin) {
        return "{\"code\":\"" + code + "\",\"name\":\"" + code + " shop\",\"type\":\"STORE\"" + (state == null ? "" : ",\"stateCode\":\"" + state + "\"") + (gstin == null ? "" : ",\"gstin\":\"" + gstin + "\"") + "}";
    }

    @Test @Order(1) void setup() throws Exception {
        oldPan = q("SELECT pan FROM org_entity"); oldGstin = q("SELECT gstin FROM org_entity"); oldState = q("SELECT state_code FROM org_entity");
        x("UPDATE org_entity SET pan = 'ABCDE1234F', gstin = '" + KA_GSTIN + "', state_code = '29'");
    }

    @Test @Order(2) void gstinMustAgreeWithStateAndBusinessPan() throws Exception {
        Client o = owner();
        var wrongState = o.post("/api/locations", loc("POB-X1", "29", TN_GSTIN)); assertEquals(422, wrongState.statusCode()); assertTrue(wrongState.body().contains("must match"), wrongState.body());
        var noState = o.post("/api/locations", loc("POB-X2", null, TN_GSTIN)); assertEquals(422, noState.statusCode()); assertTrue(noState.body().contains("Set the state"), noState.body());
        var otherPan = o.post("/api/locations", loc("POB-X3", "33", "33AAAAA0000A1Z5")); assertEquals(422, otherPan.statusCode()); assertTrue(otherPan.body().contains("different PAN"), otherPan.body());
        assertNull(q("SELECT id FROM location WHERE code LIKE 'POB-X%'"), "nothing was created by the refused requests");
    }

    @Test @Order(3) void secondRegistrationIsSaved() throws Exception {
        Client o = owner();
        var a = o.post("/api/locations", loc("POB-TN", "33", TN_GSTIN)); assertEquals(201, a.statusCode(), a.body()); tn = json(a.body(), "id");
        var b = o.post("/api/locations", loc("POB-KA", "29", KA_GSTIN)); assertEquals(201, b.statusCode(), b.body()); ka = json(b.body(), "id");
        // editing keeps the checks
        var bad = o.put("/api/locations/" + tn, "{\"code\":\"POB-TN\",\"name\":\"POB-TN shop\",\"type\":\"STORE\",\"stateCode\":\"29\",\"gstin\":\"" + TN_GSTIN + "\",\"version\":" + json(a.body(), "version") + "}");
        assertEquals(422, bad.statusCode(), bad.body());
    }

    @Test @Order(4) void saleAtTheOtherRegistrationCarriesItsOwnSellerDetailsAndRegisterRow() throws Exception {
        Client o = owner();
        x("INSERT INTO tax_class(code, name) VALUES ('POB5','five')");
        String tc = q("SELECT id FROM tax_class WHERE code='POB5'");
        x("INSERT INTO tax_rule(tax_class_id, gst_rate_pct, valid_from, source_reference) VALUES ('" + tc + "', 5, '2020-01-01', 'TEST FIXTURE - not a legal reference')");
        var p = o.post("/api/catalogue/products", "{\"name\":\"POB item\",\"itemType\":\"NON_STOCKED\",\"trackingMode\":\"NONE\",\"baseUom\":\"PCS\",\"taxClassId\":\"" + tc + "\",\"variants\":[{\"sku\":\"POB-1\",\"standardMrp\":105,\"standardSellingPrice\":105}]}");
        assertEquals(201, p.statusCode(), p.body());
        int i = p.body().indexOf("\"variants\":[{\"id\":\""); variant = p.body().substring(i + 19, i + 55);
        assertEquals(200, o.post("/api/catalogue/products/" + json(p.body(), "id") + "/lifecycle", "{\"to\":\"ACTIVE\",\"version\":0}").statusCode());
        var till = o.post("/api/sales/tills", "{\"locationId\":\"" + tn + "\",\"code\":\"POB1\",\"name\":\"Till\"}"); assertEquals(201, till.statusCode(), till.body());
        var sh = o.post("/api/sales/shifts", "{\"tillId\":\"" + json(till.body(), "id") + "\",\"openingFloat\":0}"); assertEquals(201, sh.statusCode(), sh.body());
        var sale = o.post("/api/sales/invoices", "{\"shiftId\":\"" + json(sh.body(), "id") + "\",\"lines\":[{\"variantId\":\"" + variant + "\",\"quantity\":1}],\"payments\":[{\"method\":\"CASH\",\"amount\":105}]}");
        assertEquals(201, sale.statusCode(), sale.body());
        assertTrue(sale.body().contains("\"gstin\":\"" + TN_GSTIN + "\"") && sale.body().contains("\"stateCode\":\"33\""), sale.body());
        // each registration has its own consecutive series: the other GSTIN gets a letter series, still within 16 characters
        String no1 = json(sale.body(), "invoiceNo");
        assertTrue(no1.matches("I[A-Z]/\\d{2}-\\d{2}/\\d{6}") && no1.length() <= 16, no1);
        var sale2 = o.post("/api/sales/invoices", "{\"shiftId\":\"" + json(sh.body(), "id") + "\",\"lines\":[{\"variantId\":\"" + variant + "\",\"quantity\":1}],\"payments\":[{\"method\":\"CASH\",\"amount\":105}]}");
        assertEquals(201, sale2.statusCode(), sale2.body());
        String no2 = json(sale2.body(), "invoiceNo");
        assertEquals(no1.substring(0, no1.lastIndexOf('/') + 1), no2.substring(0, no2.lastIndexOf('/') + 1), "same series");
        assertEquals(Integer.parseInt(no1.substring(no1.lastIndexOf('/') + 1)) + 1, Integer.parseInt(no2.substring(no2.lastIndexOf('/') + 1)), "consecutive");
        assertEquals("1", q("SELECT count(*) FROM gst_series WHERE gstin = '" + TN_GSTIN + "'"), "one letter per GSTIN");
        String today = LocalDate.now().toString();
        var csv = o.get("/api/integrations/exports/gst-sales-register.csv?from=" + today + "&to=" + today);
        assertEquals(200, csv.statusCode(), csv.body());
        assertTrue(csv.body().contains("INV," + TN_GSTIN + ",33,POB-TN,"), csv.body());
    }

    @Test @Order(5) void movingStockBetweenDifferentGstinsIsRefusedButSameGstinIsAllowed() throws Exception {
        Client o = owner();
        x("INSERT INTO location(entity_id, code, name, location_type, state_code, gstin) SELECT id,'POB-KB','KB','STORE','29','" + KA_GSTIN + "' FROM org_entity LIMIT 1");
        String kb = q("SELECT id FROM location WHERE code='POB-KB'");
        x("INSERT INTO product(entity_id, name, item_type, tracking_mode, base_uom, lifecycle_state) SELECT id,'POB stocked','STOCKED','NONE','PCS','ACTIVE' FROM org_entity LIMIT 1");
        x("INSERT INTO product_variant(entity_id, product_id, sku) SELECT entity_id, id, 'POB-2' FROM product WHERE name='POB stocked'");
        String v2 = q("SELECT id FROM product_variant WHERE sku='POB-2'");
        assertEquals(201, o.post("/api/inventory/movements", "{\"locationId\":\"" + ka + "\",\"variantId\":\"" + v2 + "\",\"type\":\"OPENING\",\"quantity\":10,\"unitCost\":5}").statusCode());
        var cross = o.post("/api/stock-ops/transfers", "{\"fromLocationId\":\"" + ka + "\",\"toLocationId\":\"" + tn + "\",\"lines\":[{\"variantId\":\"" + v2 + "\",\"quantity\":2}]}");
        assertEquals(409, cross.statusCode(), cross.body()); assertTrue(cross.body().contains("different GSTINs"), cross.body());
        var same = o.post("/api/stock-ops/transfers", "{\"fromLocationId\":\"" + ka + "\",\"toLocationId\":\"" + kb + "\",\"lines\":[{\"variantId\":\"" + v2 + "\",\"quantity\":2}]}");
        assertEquals(201, same.statusCode(), same.body());
    }

    @AfterAll static void restore() throws Exception {
        x("UPDATE org_entity SET pan = " + (oldPan == null ? "NULL" : "'" + oldPan + "'") + ", gstin = " + (oldGstin == null ? "NULL" : "'" + oldGstin + "'") + ", state_code = " + (oldState == null ? "NULL" : "'" + oldState + "'"));
    }
}
