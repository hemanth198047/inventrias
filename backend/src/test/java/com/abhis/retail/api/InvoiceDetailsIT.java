package com.abhis.retail.api;

import org.junit.jupiter.api.*;
import org.springframework.boot.test.context.SpringBootTest;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;

import static org.junit.jupiter.api.Assertions.*;

/** What a printed invoice needs besides the amounts: who is selling, the customer's GSTIN, and the HSN code as it was when the sale was made. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class InvoiceDetailsIT extends AbstractApiIT {
    static String q(String sql) throws Exception { try (Connection c = db(); Statement s = c.createStatement(); ResultSet rs = s.executeQuery(sql)) { rs.next(); return rs.getString(1); } }
    static void x(String sql) throws Exception { try (Connection c = db(); Statement s = c.createStatement()) { s.execute(sql); } }
    Client owner() throws Exception { Client c = new Client(); assertEquals(200, c.login("owner", OWNER_PW).statusCode()); return c; }
    static String loc, variant, shift, saleId;

    @Test @Order(1) void setup() throws Exception {
        String entity = q("SELECT id FROM org_entity LIMIT 1");
        x("UPDATE org_entity SET legal_name = 'Abhis Corner Pvt Ltd', gstin = '29ABCDE1234F1Z5', state_code = '29'");
        x("INSERT INTO location(entity_id, code, name, location_type, state_code, address_line1, city, postal_code) VALUES ('" + entity + "','IVD-A','Invoice shop','STORE','29','12 MG Road','Bengaluru','560001')");
        loc = q("SELECT id FROM location WHERE code='IVD-A'");
        x("INSERT INTO tax_class(code, name) VALUES ('IVD5','five')");
        String tc = q("SELECT id FROM tax_class WHERE code='IVD5'");
        x("INSERT INTO tax_rule(tax_class_id, gst_rate_pct, valid_from, source_reference) VALUES ('" + tc + "', 5, '2020-01-01', 'TEST FIXTURE - not a legal reference')");
        Client o = owner();
        var p = o.post("/api/catalogue/products", "{\"name\":\"Invoice item\",\"itemType\":\"NON_STOCKED\",\"trackingMode\":\"NONE\",\"baseUom\":\"PCS\",\"hsnSac\":\"1006\",\"taxClassId\":\"" + tc + "\",\"variants\":[{\"sku\":\"IVD-1\",\"standardMrp\":105,\"standardSellingPrice\":105}]}");
        assertEquals(201, p.statusCode(), p.body());
        int i = p.body().indexOf("\"variants\":[{\"id\":\""); variant = p.body().substring(i + 19, i + 55);
        var act = o.post("/api/catalogue/products/" + json(p.body(), "id") + "/lifecycle", "{\"to\":\"ACTIVE\",\"version\":0}");
        assertEquals(200, act.statusCode(), act.body());
        var till = o.post("/api/sales/tills", "{\"locationId\":\"" + loc + "\",\"code\":\"IVD1\",\"name\":\"Till\"}"); assertEquals(201, till.statusCode(), till.body());
        var sh = o.post("/api/sales/shifts", "{\"tillId\":\"" + json(till.body(), "id") + "\",\"openingFloat\":100}"); assertEquals(201, sh.statusCode(), sh.body());
        shift = json(sh.body(), "id");
    }

    @Test @Order(2) void invoiceShowsSellerCustomerGstinAndHsnAtTimeOfSale() throws Exception {
        Client o = owner();
        var cu = o.post("/api/sales/customers", "{\"name\":\"B2B Buyer\",\"phone\":\"+919845012345\",\"gstin\":\"29AAAAA0000A1Z5\",\"stateCode\":\"29\"}");
        assertEquals(201, cu.statusCode(), cu.body());
        var r = o.post("/api/sales/invoices", "{\"shiftId\":\"" + shift + "\",\"customerId\":\"" + json(cu.body(), "id") + "\",\"lines\":[{\"variantId\":\"" + variant + "\",\"quantity\":1}],\"payments\":[{\"method\":\"CASH\",\"amount\":105}]}");
        assertEquals(201, r.statusCode(), r.body());
        saleId = json(r.body(), "id");
        String no = json(r.body(), "invoiceNo");
        assertTrue(no.matches("INV/\\d{2}-\\d{2}/\\d{6}") && no.length() <= 16, "GST invoice numbers are at most 16 characters: " + no);
        assertTrue(r.body().contains("\"legalName\":\"Abhis Corner Pvt Ltd\"") && r.body().contains("\"gstin\":\"29ABCDE1234F1Z5\""), r.body());
        assertTrue(r.body().contains("12 MG Road, Bengaluru, 560001"), r.body());
        assertTrue(r.body().contains("\"customerGstin\":\"29AAAAA0000A1Z5\""), r.body());
        assertTrue(r.body().contains("\"hsnSac\":\"1006\""), r.body());
        // the code on the product changes later; the old invoice must not
        x("UPDATE product SET hsn_sac = '9999' WHERE id = (SELECT product_id FROM product_variant WHERE id = '" + variant + "')");
        var again = o.get("/api/sales/invoices/" + saleId);
        assertTrue(again.body().contains("\"hsnSac\":\"1006\"") && !again.body().contains("9999"), again.body());
    }

    @Test @Order(3) void aLocationWithItsOwnGstinOverridesTheEntityOne() throws Exception {
        x("UPDATE location SET gstin = '29BBBBB1111B1Z5' WHERE code = 'IVD-A'");
        assertTrue(owner().get("/api/sales/invoices/" + saleId).body().contains("\"gstin\":\"29BBBBB1111B1Z5\""));
    }
}
