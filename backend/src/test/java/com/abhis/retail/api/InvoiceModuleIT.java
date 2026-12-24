package com.abhis.retail.api;

import org.junit.jupiter.api.*;
import org.springframework.boot.test.context.SpringBootTest;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;

import static org.junit.jupiter.api.Assertions.*;

/** The invoice screen's data: searchable list with status, and the printable document with recipient and credit notes. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class InvoiceModuleIT extends AbstractApiIT {
    static String q(String sql) throws Exception { try (Connection c = db(); Statement s = c.createStatement(); ResultSet rs = s.executeQuery(sql)) { rs.next(); return rs.getString(1); } }
    static void x(String sql) throws Exception { try (Connection c = db(); Statement s = c.createStatement()) { s.execute(sql); } }
    Client owner() throws Exception { Client c = new Client(); assertEquals(200, c.login("owner", OWNER_PW).statusCode()); return c; }
    static String loc, variant, shift, cust, paidSale, creditSale, creditNo;

    @Test @Order(1) void setup() throws Exception {
        String entity = q("SELECT id FROM org_entity LIMIT 1");
        x("INSERT INTO location(entity_id, code, name, location_type, state_code) VALUES ('" + entity + "','IVM-A','Module shop','STORE','29')");
        loc = q("SELECT id FROM location WHERE code='IVM-A'");
        x("INSERT INTO tax_class(code, name) VALUES ('IVM5','five')");
        String tc = q("SELECT id FROM tax_class WHERE code='IVM5'");
        x("INSERT INTO tax_rule(tax_class_id, gst_rate_pct, valid_from, source_reference) VALUES ('" + tc + "', 5, '2020-01-01', 'TEST FIXTURE - not a legal reference')");
        Client o = owner();
        var p = o.post("/api/catalogue/products", "{\"name\":\"Module item\",\"itemType\":\"NON_STOCKED\",\"trackingMode\":\"NONE\",\"baseUom\":\"PCS\",\"hsnSac\":\"1006\",\"taxClassId\":\"" + tc + "\",\"variants\":[{\"sku\":\"IVM-1\",\"standardMrp\":105,\"standardSellingPrice\":105}]}");
        assertEquals(201, p.statusCode(), p.body());
        int i = p.body().indexOf("\"variants\":[{\"id\":\""); variant = p.body().substring(i + 19, i + 55);
        assertEquals(200, o.post("/api/catalogue/products/" + json(p.body(), "id") + "/lifecycle", "{\"to\":\"ACTIVE\",\"version\":0}").statusCode());
        var till = o.post("/api/sales/tills", "{\"locationId\":\"" + loc + "\",\"code\":\"IVM1\",\"name\":\"Till\"}"); assertEquals(201, till.statusCode(), till.body());
        var sh = o.post("/api/sales/shifts", "{\"tillId\":\"" + json(till.body(), "id") + "\",\"openingFloat\":500}"); assertEquals(201, sh.statusCode(), sh.body()); shift = json(sh.body(), "id");
        var cu = o.post("/api/sales/customers", "{\"name\":\"Zephyr Traders\",\"phone\":\"+919845077001\",\"gstin\":\"29AAAAA0000A1Z5\",\"stateCode\":\"29\",\"address\":\"7 Brigade Road, Bengaluru\",\"creditLimit\":1000}");
        assertEquals(201, cu.statusCode(), cu.body()); cust = json(cu.body(), "id");
    }

    String sale(Client o, String payment, boolean withCustomer) throws Exception {
        var r = o.post("/api/sales/invoices", "{\"shiftId\":\"" + shift + "\"" + (withCustomer ? ",\"customerId\":\"" + cust + "\"" : "") + ",\"lines\":[{\"variantId\":\"" + variant + "\",\"quantity\":2}],\"payments\":[" + payment + "]}");
        assertEquals(201, r.statusCode(), r.body()); return r.body();
    }

    @Test @Order(2) void listShowsStatusAndSearchesByCustomerNameAndPhone() throws Exception {
        Client o = owner();
        var a = sale(o, "{\"method\":\"CASH\",\"amount\":210}", true); paidSale = json(a, "id");
        var b = sale(o, "{\"method\":\"CREDIT\",\"amount\":210}", true); creditSale = json(b, "id"); creditNo = json(b, "invoiceNo");
        var byName = o.get("/api/sales/invoices?q=zephyr"); assertEquals(200, byName.statusCode(), byName.body());
        assertTrue(byName.body().contains(json(a, "invoiceNo")) && byName.body().contains(creditNo), byName.body());
        assertTrue(byName.body().contains("\"locationName\":\"Module shop\"") && byName.body().contains("\"customerPhone\":\"+919845077001\""), byName.body());
        assertTrue(o.get("/api/sales/invoices?q=9845077001").body().contains(creditNo));
        assertFalse(o.get("/api/sales/invoices?q=nobody-by-this-name").body().contains("INV/"));
        var one = o.get("/api/sales/invoices?q=" + creditNo.replace("/", "%2F")).body();
        assertTrue(one.contains("\"status\":\"ON_CREDIT\"") && one.contains("\"onCredit\":210"), one);
        assertTrue(o.get("/api/sales/invoices?q=" + json(a, "invoiceNo").replace("/", "%2F")).body().contains("\"status\":\"PAID\""));
    }

    @Test @Order(3) void documentCarriesRecipientAndOnCredit() throws Exception {
        Client o = owner();
        var d = o.get("/api/sales/invoices/" + creditSale + "/document"); assertEquals(200, d.statusCode(), d.body());
        assertTrue(d.body().contains("\"address\":\"7 Brigade Road, Bengaluru\"") && d.body().contains("\"gstin\":\"29AAAAA0000A1Z5\"") && d.body().contains("\"name\":\"Zephyr Traders\""), d.body());
        assertTrue(d.body().contains("\"onCredit\":210") && d.body().contains("\"status\":\"ON_CREDIT\"") && d.body().contains("\"creditNotes\":[]"), d.body());
        var walkIn = o.get("/api/sales/invoices/" + json(sale(o, "{\"method\":\"CASH\",\"amount\":210}", false), "id") + "/document");
        assertFalse(walkIn.body().contains("\"recipient\""), walkIn.body());
        assertEquals(404, o.get("/api/sales/invoices/00000000-0000-0000-0000-000000000000/document").statusCode());
    }

    @Test @Order(4) void creditNoteAppearsWithProportionalTaxAndChangesStatus() throws Exception {
        Client o = owner();
        String line = q("SELECT id FROM sale_line WHERE sale_id = '" + paidSale + "'");
        var ret = o.post("/api/sales/returns", "{\"saleId\":\"" + paidSale + "\",\"shiftId\":\"" + shift + "\",\"reason\":\"one came back\",\"refundMethod\":\"CASH\",\"lines\":[{\"saleLineId\":\"" + line + "\",\"quantity\":1,\"disposition\":\"RESTOCK\"}]}");
        assertEquals(201, ret.statusCode(), ret.body());
        var d = o.get("/api/sales/invoices/" + paidSale + "/document").body();
        assertTrue(d.contains("\"creditNoteNo\":\"CN/") && d.contains("\"reason\":\"one came back\"") && d.contains("\"status\":\"PART_RETURNED\"") && d.contains("\"returned\":105"), d);
        assertTrue(d.contains("\"taxable\":100") && d.contains("\"tax\":5"), "105 at 5% inclusive = 100 + 5: " + d);
        String no = json(o.get("/api/sales/invoices/" + paidSale).body(), "invoiceNo");
        assertTrue(o.get("/api/sales/invoices?q=" + no.replace("/", "%2F")).body().contains("\"status\":\"PART_RETURNED\""));
        String line2 = q("SELECT id FROM sale_line WHERE sale_id = '" + paidSale + "'");
        assertEquals(201, o.post("/api/sales/returns", "{\"saleId\":\"" + paidSale + "\",\"shiftId\":\"" + shift + "\",\"reason\":\"and the other\",\"refundMethod\":\"CASH\",\"lines\":[{\"saleLineId\":\"" + line2 + "\",\"quantity\":1,\"disposition\":\"RESTOCK\"}]}").statusCode());
        assertTrue(o.get("/api/sales/invoices/" + paidSale + "/document").body().contains("\"status\":\"RETURNED\""));
    }
}
