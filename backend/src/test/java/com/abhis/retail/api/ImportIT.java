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
class ImportIT extends AbstractApiIT {
    static String loc;
    static String q(String sql) throws Exception { try (Connection c = db(); Statement s = c.createStatement(); ResultSet rs = s.executeQuery(sql)) { rs.next(); return rs.getString(1); } }
    static void x(String sql) throws Exception { try (Connection c = db(); Statement s = c.createStatement()) { s.execute(sql); } }
    Client owner() throws Exception { Client c = new Client(); assertEquals(200, c.login("owner", OWNER_PW).statusCode()); return c; }

    static final String HEADER = "name,sku,category,uom,tracking,hsn,mrp,cost,price,barcode,openingqty\n";

    @Test @Order(1) void setup() throws Exception {
        String entity = q("SELECT id FROM org_entity LIMIT 1");
        x("INSERT INTO location(entity_id, code, name, location_type) VALUES ('" + entity + "','IMP-A','Import A','STORE')");
        loc = q("SELECT id FROM location WHERE code='IMP-A'");
        x("INSERT INTO category(entity_id, name) VALUES ('" + entity + "','Imported Grocery')");
    }

    @Test @Order(2) void dryRunReportsEveryProblemWithItsLineNumberAndWritesNothing() throws Exception {
        String csv = HEADER
                + "Good Item,IMP-1,Imported Grocery,PCS,NONE,,100,60,90,,5\n"            // line 2 fine
                + ",IMP-2,,PCS,NONE,,,,,,\n"                                              // line 3: no name
                + "Dup,IMP-1,,PCS,NONE,,,,,,\n"                                           // line 4: duplicate sku in file
                + "Pricey,IMP-3,,PCS,NONE,,100,50,120,,\n"                                // line 5: price above MRP
                + "Nocat,IMP-4,Nonexistent,PCS,NONE,,,,,,\n"                              // line 6: unknown category
                + "Batchy,IMP-5,,PCS,BATCH,,,40,,,10\n"                                   // line 7: opening stock on batch item
                + "NoCost,IMP-6,,PCS,NONE,,,,,,3\n"                                       // line 8: opening stock without cost
                + "Weird,IMP-7,,XYZ,NONE,,abc,,,,\n";                                     // line 9: bad unit, bad amount
        Client c = owner();
        var r = c.postCsv("/api/migration/products?dryRun=true&locationId=" + loc, csv);
        assertEquals(200, r.statusCode(), r.body());
        assertTrue(r.body().split("\"line\":").length - 1 >= 8, "every problem is listed (row 9 has two): " + r.body());
        for (String needle : new String[]{"\"line\":3", "\"line\":4", "\"line\":5", "\"line\":6", "\"line\":7", "\"line\":8", "\"line\":9"}) assertTrue(r.body().contains(needle), needle + " missing in " + r.body());
        assertFalse(r.body().contains("\"line\":2"), "the good row must not be listed as an error");
        assertTrue(r.body().contains("\"imported\":0"));
        assertEquals("0", q("SELECT count(*) FROM product_variant WHERE sku::text LIKE 'IMP-%'"));
        // a real run with errors also writes nothing
        var real = c.postCsv("/api/migration/products?dryRun=false&locationId=" + loc, csv);
        assertEquals(200, real.statusCode()); assertTrue(real.body().contains("\"imported\":0"));
        assertEquals("0", q("SELECT count(*) FROM product_variant WHERE sku::text LIKE 'IMP-%'"));
    }

    @Test @Order(3) void aCleanFileImportsProductsBarcodesAndOpeningStockThroughTheLedger() throws Exception {
        String csv = HEADER
                + "\"Rice, loose 1kg\",IMP-10,Imported Grocery,PCS,NONE,1006,120,80,110,8901234567890,12\n"
                + "Salt 1kg,IMP-11,,PCS,NONE,2501,30,18,28,,\n";
        Client c = owner();
        var dry = c.postCsv("/api/migration/products?locationId=" + loc, csv);   // dryRun defaults to true
        assertTrue(dry.body().contains("\"valid\":2") && dry.body().contains("\"imported\":0"), dry.body());
        assertEquals("0", q("SELECT count(*) FROM product_variant WHERE sku::text LIKE 'IMP-1%'"));
        var r = c.postCsv("/api/migration/products?dryRun=false&activate=true&locationId=" + loc, csv);
        assertEquals(200, r.statusCode(), r.body()); assertTrue(r.body().contains("\"imported\":2") && r.body().contains("\"stockPosted\":1"), r.body());
        assertEquals("2", q("SELECT count(*) FROM product_variant WHERE sku::text LIKE 'IMP-1%'"));
        assertEquals("ACTIVE", q("SELECT p.lifecycle_state FROM product p JOIN product_variant v ON v.product_id = p.id WHERE v.sku = 'IMP-10'"));
        assertEquals("12.000", q("SELECT b.on_hand FROM stock_balance b JOIN product_variant v ON v.id = b.variant_id WHERE v.sku = 'IMP-10'"));
        assertEquals("OPENING", q("SELECT movement_type FROM stock_ledger l JOIN product_variant v ON v.id = l.variant_id WHERE v.sku = 'IMP-10'"));
        assertEquals("0", q("SELECT count(*) FROM v_stock_reconciliation WHERE on_hand <> ledger_qty"));
        assertEquals("1", q("SELECT count(*) FROM barcode WHERE code = '8901234567890'"));
        assertEquals("2", q("SELECT count(*) FROM barcode b JOIN product_variant v ON v.id = b.variant_id WHERE v.sku LIKE 'IMP-1%'"), "the second item gets a generated shop barcode");
    }

    @Test @Order(4) void runningTheSameFileAgainIsRefusedNotDoubled() throws Exception {
        String csv = HEADER + "Salt 1kg,IMP-11,,PCS,NONE,,,,,,\n";
        var r = owner().postCsv("/api/migration/products?dryRun=false", csv);
        assertTrue(r.body().contains("already exists") && r.body().contains("\"imported\":0"), r.body());
        assertEquals("1", q("SELECT count(*) FROM product_variant WHERE sku = 'IMP-11'"));
    }

    @Test @Order(5) void barcodeAlreadyOnAnotherItemIsRefused() throws Exception {
        var r = owner().postCsv("/api/migration/products", HEADER + "Clash,IMP-20,,PCS,NONE,,,,,8901234567890,\n");
        assertTrue(r.body().contains("already belongs to another item"), r.body());
    }

    @Test @Order(6) void aMistypedStandardBarcodeIsCaughtButShopOwnCodesAreAccepted() throws Exception {
        var bad = owner().postCsv("/api/migration/products", HEADER + "T,IMP-21,,PCS,NONE,,,,,8901234567891,\n");
        assertTrue(bad.body().contains("check digit is wrong"), bad.body());
        var ok = owner().postCsv("/api/migration/products?dryRun=false", HEADER + "Own code,IMP-22,,PCS,NONE,,,,,OLD-SHOP-77,\n");
        assertTrue(ok.body().contains("\"imported\":1"), ok.body());
        assertEquals("SUPPLIER_ASSIGNED", q("SELECT origin FROM barcode WHERE code = 'OLD-SHOP-77'"));
    }

    @Test @Order(7) void openingStockNeedsALocationAndAMissingColumnIsExplained() throws Exception {
        var r = owner().postCsv("/api/migration/products", HEADER + "X,IMP-30,,PCS,NONE,,,10,,,5\n");
        assertTrue(r.body().contains("Choose the location"), r.body());
        var h = owner().postCsv("/api/migration/products", "title,code\nA,B\n");
        assertTrue(h.body().contains("needs a \\\"name\\\" column") && h.body().contains("needs a \\\"sku\\\" column"), h.body());
        assertEquals(422, owner().postCsv("/api/migration/products", "name,sku\n\"unclosed,X\n").statusCode());
        assertEquals(400, owner().postCsv("/api/migration/products", "").statusCode());
    }

    @Test @Order(8) void withoutPermissionNothingHappens() throws Exception {
        String u = UUID.randomUUID().toString();
        x("INSERT INTO app_user(id, username, display_name, password_hash, must_change_password) VALUES ('" + u + "','impnobody','n','" + new BCryptPasswordEncoder(4).encode(SHOP_PW) + "', false)");
        Client c = new Client(); assertEquals(200, c.login("impnobody", SHOP_PW).statusCode());
        assertEquals(403, c.postCsv("/api/migration/products", HEADER + "Z,IMP-40,,PCS,NONE,,,,,,\n").statusCode());
        assertEquals(401, new Client().postCsv("/api/migration/products", HEADER).statusCode());
    }
}
