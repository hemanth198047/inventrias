package com.abhis.retail.api;

import org.junit.jupiter.api.*;
import org.springframework.boot.test.context.SpringBootTest;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.LocalDate;

import static org.junit.jupiter.api.Assertions.*;

/** Loading opening stock from a CSV: plain, batch and serial rows, all-or-nothing, and only once per item and location. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class OpeningStockImportIT extends AbstractApiIT {
    static String q(String sql) throws Exception { try (Connection c = db(); Statement s = c.createStatement(); ResultSet rs = s.executeQuery(sql)) { rs.next(); return rs.getString(1); } }
    static void x(String sql) throws Exception { try (Connection c = db(); Statement s = c.createStatement()) { s.execute(sql); } }
    Client owner() throws Exception { Client c = new Client(); assertEquals(200, c.login("owner", OWNER_PW).statusCode()); return c; }
    static String loc;
    static final String IM1 = "860012345100014", IM2 = "860012345100022";

    String product(Client o, String name, String sku, String extra) throws Exception {
        var p = o.post("/api/catalogue/products", "{\"name\":\"" + name + "\",\"itemType\":\"STOCKED\",\"baseUom\":\"PCS\"," + extra + "\"variants\":[{\"sku\":\"" + sku + "\"}]}");
        assertEquals(201, p.statusCode(), p.body()); return p.body();
    }
    java.net.http.HttpResponse<String> csv(Client o, String body, boolean dry) throws Exception { return o.postCsv("/api/migration/opening-stock?locationId=" + loc + "&dryRun=" + dry, body); }

    @Test @Order(1) void setup() throws Exception {
        x("INSERT INTO location(entity_id, code, name, location_type, state_code) SELECT id,'OSI-A','Opening A','STORE','29' FROM org_entity LIMIT 1");
        loc = q("SELECT id FROM location WHERE code='OSI-A'");
        Client o = owner();
        product(o, "OSI Plain", "OSI-P", "\"trackingMode\":\"NONE\","); product(o, "OSI Plain Two", "OSI-P2", "\"trackingMode\":\"NONE\",");
        product(o, "OSI Batch", "OSI-B", "\"trackingMode\":\"BATCH\",\"expiryTracked\":true,");
        product(o, "OSI Phone", "OSI-S", "\"trackingMode\":\"SERIAL\",\"serialKind\":\"IMEI\",");
    }

    @Test @Order(2) void problemsAreReportedPerLineAndNothingIsWritten() throws Exception {
        Client o = owner(); String past = LocalDate.now().minusDays(2).toString();
        var r = csv(o, "sku,quantity,unitcost,batchno,expirydate,serials\nNOPE,1,5,,,\nOSI-P,-2,5,,,\nOSI-P,1.5,5,,,\nOSI-P,1,x,,,\nOSI-B,5,10,,,\nOSI-B,5,10,B9," + past + ",\nOSI-S,,100,,,12345\nOSI-P2,1,5,,,ABC123\n", false);
        assertEquals(200, r.statusCode(), r.body());
        for (String expect : new String[]{"No item with SKU NOPE", "more than zero", "whole number", "Cost must be a number", "give the batch number", "already expired", "not a valid IMEI", "not serial-tracked"})
            assertTrue(r.body().contains(expect), expect + " in " + r.body());
        assertTrue(r.body().contains("\"imported\":0"), r.body());
        assertEquals("0", q("SELECT count(*) FROM stock_ledger WHERE location_id='" + loc + "'"));
    }

    @Test @Order(3) void dryRunReportsButWritesNothing() throws Exception {
        String exp = LocalDate.now().plusMonths(8).toString();
        var r = csv(owner(), "sku,quantity,unitcost,batchno,expirydate,serials\nOSI-P,12,40,,,\nOSI-B,30,8,LOT1," + exp + ",\nOSI-S,,25000,,," + IM1 + ";" + IM2 + "\n", true);
        assertEquals(200, r.statusCode(), r.body());
        assertTrue(r.body().contains("\"dryRun\":true") && r.body().contains("\"valid\":3"), r.body());
        assertEquals("0", q("SELECT count(*) FROM stock_ledger WHERE location_id='" + loc + "'"));
    }

    @Test @Order(4) void validFileLoadsPlainBatchAndSerialStockAtCost() throws Exception {
        String exp = LocalDate.now().plusMonths(8).toString();
        var r = csv(owner(), "sku,quantity,unitcost,batchno,expirydate,serials\nOSI-P,12,40,,,\nOSI-B,30,8,LOT1," + exp + ",\nOSI-S,,25000,,," + IM1 + ";" + IM2 + "\n", false);
        assertEquals(200, r.statusCode(), r.body());
        assertTrue(r.body().contains("\"imported\":3") && r.body().contains("\"units\":"), r.body());
        assertEquals("12.000", q("SELECT sb.on_hand FROM stock_balance sb JOIN product_variant v ON v.id=sb.variant_id WHERE v.sku='OSI-P' AND sb.location_id='" + loc + "'"));
        assertEquals("30.000", q("SELECT sb.on_hand FROM stock_balance sb JOIN batch b ON b.id=sb.batch_id WHERE b.batch_no='LOT1' AND sb.location_id='" + loc + "'"));
        assertEquals("2", q("SELECT count(*) FROM serial_unit WHERE serial IN ('" + IM1 + "','" + IM2 + "') AND status='IN_STOCK' AND location_id='" + loc + "'"));
        assertEquals("2.000", q("SELECT sb.on_hand FROM stock_balance sb JOIN product_variant v ON v.id=sb.variant_id WHERE v.sku='OSI-S' AND sb.location_id='" + loc + "'"));
    }

    @Test @Order(5) void aSecondLoadOfTheSameItemsIsRefused() throws Exception {
        var r = csv(owner(), "sku,quantity,unitcost\nOSI-P,5,40\n", false);
        assertEquals(200, r.statusCode(), r.body());
        assertTrue(r.body().contains("already has stock history"), r.body());
        assertEquals("12.000", q("SELECT sb.on_hand FROM stock_balance sb JOIN product_variant v ON v.id=sb.variant_id WHERE v.sku='OSI-P' AND sb.location_id='" + loc + "'"));
    }

    @Test @Order(6) void aUserWithoutOpeningStockRightsIsRefused() throws Exception {
        var r = new Client().postCsv("/api/migration/opening-stock?locationId=" + loc, "sku,quantity,unitcost\nOSI-P2,1,5\n");
        assertTrue(r.statusCode() == 401 || r.statusCode() == 403, "" + r.statusCode());
    }
}
