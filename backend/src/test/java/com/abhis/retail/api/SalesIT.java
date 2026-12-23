package com.abhis.retail.api;

import org.junit.jupiter.api.*;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class SalesIT extends AbstractApiIT {
    static String q(String sql) throws Exception { try (Connection c = db(); Statement s = c.createStatement(); ResultSet rs = s.executeQuery(sql)) { rs.next(); return rs.getString(1); } }
    static void x(String sql) throws Exception { try (Connection c = db(); Statement s = c.createStatement()) { s.execute(sql); } }

    static String loc, till, shift, shift2, prodA, prodB, prodNoTax, cust, firstInvoice, firstInvoiceNo, saleLineA;

    Client owner() throws Exception { Client c = new Client(); c.login("owner", OWNER_PW); return c; }
    Client as(String user) throws Exception { Client c = new Client(); assertEquals(200, c.login(user, SHOP_PW).statusCode()); return c; }
    String vid(String body) { int i = body.indexOf("\"variants\":[{\"id\":\""); return body.substring(i + 19, i + 55); }
    void user(String name, String role) throws Exception {
        UUID u = UUID.randomUUID();
        x("INSERT INTO app_user(id, username, display_name, password_hash, must_change_password) VALUES ('" + u + "','" + name + "','" + name + "','" + new BCryptPasswordEncoder(4).encode(SHOP_PW) + "', false)");
        x("INSERT INTO user_role_assignment(user_id, role_id, location_id) SELECT '" + u + "', r.id, '" + loc + "' FROM role r WHERE r.code='" + role + "'");
    }
    String sale(String shiftId, String lines, String payments, String extra) { return "{\"shiftId\":\"" + shiftId + "\",\"lines\":[" + lines + "],\"payments\":[" + payments + "]" + (extra == null ? "" : "," + extra) + "}"; }
    String ln(String v, String qty) { return "{\"variantId\":\"" + v + "\",\"quantity\":" + qty + "}"; }
    String cash(String amt) { return "{\"method\":\"CASH\",\"amount\":" + amt + "}"; }
    String bal(String variant) throws Exception { return q("SELECT coalesce(sum(on_hand),0) FROM stock_balance WHERE variant_id='" + variant + "' AND location_id='" + loc + "'"); }

    @Test @Order(1) void setup() throws Exception {
        String entity = q("SELECT id FROM org_entity LIMIT 1");
        x("INSERT INTO location(entity_id, code, name, location_type, state_code) VALUES ('" + entity + "','SAL-A','Sales A','STORE','29')");
        loc = q("SELECT id FROM location WHERE code='SAL-A'");
        x("INSERT INTO tax_class(code, name) VALUES ('SAL5','five'),('SAL18','eighteen')");
        x("INSERT INTO tax_rule(tax_class_id, gst_rate_pct, valid_from, source_reference) SELECT id, CASE code WHEN 'SAL5' THEN 5 ELSE 18 END, '2020-01-01', 'TEST FIXTURE - not a legal reference' FROM tax_class WHERE code IN ('SAL5','SAL18')");
        user("cash1", "CASHIER"); user("cash2", "CASHIER"); user("mgr1", "MANAGER");
        Client o = owner();
        String t5 = q("SELECT id FROM tax_class WHERE code='SAL5'"), t18 = q("SELECT id FROM tax_class WHERE code='SAL18'");
        var a = o.post("/api/catalogue/products", "{\"name\":\"Item A\",\"itemType\":\"STOCKED\",\"trackingMode\":\"NONE\",\"baseUom\":\"PCS\",\"taxClassId\":\"" + t5 + "\",\"variants\":[{\"sku\":\"SAL-A\",\"standardMrp\":105,\"standardSellingPrice\":105}]}");
        assertEquals(201, a.statusCode(), a.body()); prodA = vid(a.body());
        var b = o.post("/api/catalogue/products", "{\"name\":\"Item B\",\"itemType\":\"STOCKED\",\"trackingMode\":\"BATCH\",\"expiryTracked\":true,\"baseUom\":\"PCS\",\"taxClassId\":\"" + t18 + "\",\"variants\":[{\"sku\":\"SAL-B\",\"standardMrp\":118,\"standardSellingPrice\":118}]}");
        assertEquals(201, b.statusCode(), b.body()); prodB = vid(b.body());
        var n = o.post("/api/catalogue/products", "{\"name\":\"No tax\",\"itemType\":\"STOCKED\",\"trackingMode\":\"NONE\",\"baseUom\":\"PCS\",\"variants\":[{\"sku\":\"SAL-NT\",\"standardMrp\":10,\"standardSellingPrice\":10}]}");
        prodNoTax = vid(n.body());
        for (String id : new String[]{ q("SELECT product_id FROM product_variant WHERE id='" + prodA + "'"), q("SELECT product_id FROM product_variant WHERE id='" + prodB + "'"), q("SELECT product_id FROM product_variant WHERE id='" + prodNoTax + "'") }) {
            String v = q("SELECT version FROM product WHERE id='" + id + "'");
            assertEquals(200, o.post("/api/catalogue/products/" + id + "/lifecycle", "{\"to\":\"ACTIVE\",\"version\":" + v + "}").statusCode());
        }
        assertEquals(201, o.post("/api/inventory/movements", "{\"locationId\":\"" + loc + "\",\"variantId\":\"" + prodA + "\",\"type\":\"OPENING\",\"quantity\":10,\"unitCost\":60}").statusCode());
        assertEquals(201, o.post("/api/inventory/movements", "{\"locationId\":\"" + loc + "\",\"variantId\":\"" + prodB + "\",\"type\":\"OPENING\",\"quantity\":3,\"unitCost\":50,\"newBatch\":{\"batchNo\":\"B1\",\"expiryDate\":\"2099-01-01\"}}").statusCode());
        assertEquals(201, o.post("/api/inventory/movements", "{\"locationId\":\"" + loc + "\",\"variantId\":\"" + prodB + "\",\"type\":\"OPENING\",\"quantity\":5,\"unitCost\":55,\"newBatch\":{\"batchNo\":\"B2\",\"expiryDate\":\"2098-01-01\"}}").statusCode());
        assertEquals(201, o.post("/api/inventory/movements", "{\"locationId\":\"" + loc + "\",\"variantId\":\"" + prodNoTax + "\",\"type\":\"OPENING\",\"quantity\":5,\"unitCost\":5}").statusCode());
        var tl = o.post("/api/sales/tills", "{\"locationId\":\"" + loc + "\",\"code\":\"T1\",\"name\":\"Till 1\"}");
        assertEquals(201, tl.statusCode(), tl.body()); till = json(tl.body(), "id");
    }

    @Test @Order(2) void cashSaleComputesGstChangeAndStock() throws Exception {
        Client c = as("cash1");
        assertEquals(404, c.post("/api/sales/invoices", sale(UUID.randomUUID().toString(), ln(prodA, "1"), cash("105"), null)).statusCode(), "unknown shift");
        var sh = c.post("/api/sales/shifts", "{\"tillId\":\"" + till + "\",\"openingFloat\":100}");
        assertEquals(201, sh.statusCode(), sh.body()); shift = json(sh.body(), "id");
        int second = as("cash2").post("/api/sales/shifts", "{\"tillId\":\"" + till + "\",\"openingFloat\":0}").statusCode();
        assertEquals(409, second, "only one open shift per till");
        var r = c.post("/api/sales/invoices", sale(shift, ln(prodA, "2"), cash("300"), "\"idempotencyKey\":\"sale-key-1\""));
        assertEquals(201, r.statusCode(), r.body());
        assertTrue(r.body().contains("\"total\":210.00") && r.body().contains("\"taxable\":200.00") && r.body().contains("\"cgst\":5.00") && r.body().contains("\"sgst\":5.00") && r.body().contains("\"igst\":0.00"), r.body());
        assertTrue(r.body().contains("\"changeGiven\":90.00"), r.body());
        firstInvoice = json(r.body(), "id"); firstInvoiceNo = json(r.body(), "invoiceNo");
        saleLineA = r.body().substring(r.body().indexOf("\"lines\":[{\"id\":\"") + 16, r.body().indexOf("\"lines\":[{\"id\":\"") + 52);
        assertEquals("8.000", bal(prodA));
        var again = c.post("/api/sales/invoices", sale(shift, ln(prodA, "2"), cash("300"), "\"idempotencyKey\":\"sale-key-1\""));
        assertTrue(again.body().contains("\"duplicate\":true") && firstInvoiceNo.equals(json(again.body(), "invoiceNo")));
        assertEquals("8.000", bal(prodA), "replay must not take stock twice");
    }

    @Test @Order(3) void fefoPicksEarliestExpiryFirstAndCannotOversell() throws Exception {
        Client c = as("cash1");
        var r = c.post("/api/sales/invoices", sale(shift, ln(prodB, "6"), cash("708"), null));
        assertEquals(201, r.statusCode(), r.body());
        assertTrue(r.body().contains("\"total\":708.00") && r.body().contains("\"taxable\":600.00"), r.body());
        assertEquals("0.000", q("SELECT on_hand FROM stock_balance sb JOIN batch b ON b.id=sb.batch_id WHERE b.batch_no='B2' AND sb.variant_id='" + prodB + "'"), "earlier-expiring batch used first");
        assertEquals("2.000", q("SELECT on_hand FROM stock_balance sb JOIN batch b ON b.id=sb.batch_id WHERE b.batch_no='B1' AND sb.variant_id='" + prodB + "'"));
        assertEquals("2", q("SELECT count(*) FROM sale_line WHERE sale_id='" + json(r.body(), "id") + "'"), "one sale line per batch");
        assertEquals("708.00", q("SELECT sum(line_total) FROM sale_line WHERE sale_id='" + json(r.body(), "id") + "'"), "split lines add up exactly");
        assertEquals(409, c.post("/api/sales/invoices", sale(shift, ln(prodB, "5"), cash("590"), null)).statusCode());
        assertEquals("2.000", bal(prodB));
    }

    @Test @Order(4) void upiNeedsReferenceAndIsLabelledManual() throws Exception {
        Client c = as("cash1");
        assertEquals(422, c.post("/api/sales/invoices", sale(shift, ln(prodA, "1"), "{\"method\":\"UPI\",\"amount\":105}", null)).statusCode(), "no reference, no payment");
        var r = c.post("/api/sales/invoices", sale(shift, ln(prodA, "1"), "{\"method\":\"UPI\",\"amount\":105,\"reference\":\"UTR123456\"}", null));
        assertEquals(201, r.statusCode(), r.body());
        assertTrue(r.body().contains("MANUAL_CONFIRMED_BY_CASHIER"));
        assertEquals(422, c.post("/api/sales/invoices", sale(shift, ln(prodA, "1"), "{\"method\":\"UPI\",\"amount\":500,\"reference\":\"UTR999999\"}", null)).statusCode(), "non-cash cannot exceed the bill");
        assertEquals(409, c.get("/api/sales/upi-payload?amount=105").statusCode(), "no UPI id configured, so no payload");
    }

    @Test @Order(5) void priceAndDiscountControls() throws Exception {
        Client c = as("cash1");
        assertEquals(403, c.post("/api/sales/invoices", sale(shift, "{\"variantId\":\"" + prodA + "\",\"quantity\":1,\"unitPrice\":90}", cash("90"), null)).statusCode(), "cashier cannot undercut the standard price");
        assertEquals(422, c.post("/api/sales/invoices", sale(shift, "{\"variantId\":\"" + prodA + "\",\"quantity\":1,\"unitPrice\":150}", cash("150"), null)).statusCode(), "above MRP is refused");
        assertEquals(403, c.post("/api/sales/invoices", sale(shift, "{\"variantId\":\"" + prodA + "\",\"quantity\":1,\"discountPct\":50}", cash("60"), null)).statusCode(), "discount above 10% needs override");
        var ok = c.post("/api/sales/invoices", sale(shift, "{\"variantId\":\"" + prodA + "\",\"quantity\":1,\"discountPct\":10}", cash("100"), null));
        assertEquals(201, ok.statusCode(), ok.body()); assertTrue(ok.body().contains("\"total\":94.50"), ok.body());
        var big = as("mgr1").post("/api/sales/invoices", sale(shift, "{\"variantId\":\"" + prodA + "\",\"quantity\":1,\"discountPct\":50}", cash("60"), null));
        assertEquals(201, big.statusCode(), big.body());
    }

    @Test @Order(6) void itemWithoutTaxClassCannotBeSold() throws Exception {
        var r = as("cash1").post("/api/sales/invoices", sale(shift, ln(prodNoTax, "1"), cash("10"), null));
        assertEquals(422, r.statusCode()); assertTrue(r.body().contains("tax class"));
        assertEquals("5.000", bal(prodNoTax));
    }

    @Test @Order(7) void returnsRefundExactlyRestockAndCannotExceedSold() throws Exception {
        Client c = as("cash1");
        String before = bal(prodA);
        var r = c.post("/api/sales/returns", "{\"saleId\":\"" + firstInvoice + "\",\"shiftId\":\"" + shift + "\",\"reason\":\"wrong size\",\"refundMethod\":\"CASH\",\"lines\":[{\"saleLineId\":\"" + saleLineA + "\",\"quantity\":1,\"disposition\":\"RESTOCK\"}]}");
        assertEquals(201, r.statusCode(), r.body()); assertTrue(r.body().contains("\"total\":105.00"), r.body());
        assertEquals(new BigDecimal(before).add(BigDecimal.ONE).setScale(3).toPlainString(), bal(prodA));
        assertEquals(409, c.post("/api/sales/returns", "{\"saleId\":\"" + firstInvoice + "\",\"shiftId\":\"" + shift + "\",\"reason\":\"again\",\"refundMethod\":\"CASH\",\"lines\":[{\"saleLineId\":\"" + saleLineA + "\",\"quantity\":2,\"disposition\":\"RESTOCK\"}]}").statusCode(), "only 1 left to return");
        var last = c.post("/api/sales/returns", "{\"saleId\":\"" + firstInvoice + "\",\"shiftId\":\"" + shift + "\",\"reason\":\"damaged\",\"refundMethod\":\"CASH\",\"lines\":[{\"saleLineId\":\"" + saleLineA + "\",\"quantity\":1,\"disposition\":\"DAMAGED\"}]}");
        assertEquals(201, last.statusCode(), last.body());
        assertEquals(new BigDecimal(before).add(BigDecimal.ONE).setScale(3).toPlainString(), bal(prodA), "damaged goods are not restocked");
        assertEquals("210.00", q("SELECT ret_total FROM sale_line WHERE id='" + saleLineA + "'"), "line refunded exactly, no penny drift");
        assertEquals("10.00", q("SELECT ret_cgst + ret_sgst FROM sale_line WHERE id='" + saleLineA + "'"), "tax refunded equals tax charged");
    }

    @Test @Order(8) void creditSalesLimitReceiptsAndCustomerBalances() throws Exception {
        Client c = as("cash1");
        assertEquals(403, c.post("/api/sales/customers", "{\"name\":\"Ravi\",\"phone\":\"9876543210\",\"creditLimit\":500}").statusCode(), "a cashier cannot grant credit");
        var cr = c.post("/api/sales/customers", "{\"name\":\"Ravi\",\"phone\":\"9876543210\"}");
        assertEquals(201, cr.statusCode(), cr.body()); cust = json(cr.body(), "id");
        assertEquals(409, c.post("/api/sales/customers", "{\"name\":\"Ravi again\",\"phone\":\"9876543210\"}").statusCode(), "phone already used");
        var noCust = c.post("/api/sales/invoices", sale(shift, ln(prodA, "1"), "{\"method\":\"CREDIT\",\"amount\":105}", null));
        assertEquals(422, noCust.statusCode(), "credit needs a customer");
        var withCust = c.post("/api/sales/invoices", sale(shift, ln(prodA, "1"), "{\"method\":\"CREDIT\",\"amount\":105}", "\"customerId\":\"" + cust + "\""));
        assertEquals(409, withCust.statusCode(), "limit is 0 until someone with authority sets one: " + withCust.body());
        Client o = owner();
        String ver = q("SELECT version FROM customer WHERE id='" + cust + "'");
        assertEquals(200, o.put("/api/sales/customers/" + cust, "{\"name\":\"Ravi\",\"phone\":\"9876543210\",\"creditLimit\":500,\"version\":" + ver + "}").statusCode());
        assertEquals(201, c.post("/api/sales/invoices", sale(shift, ln(prodA, "3"), "{\"method\":\"CREDIT\",\"amount\":315}", "\"customerId\":\"" + cust + "\"")).statusCode());
        var over = c.post("/api/sales/invoices", sale(shift, ln(prodA, "2"), "{\"method\":\"CREDIT\",\"amount\":210}", "\"customerId\":\"" + cust + "\""));
        assertEquals(409, over.statusCode(), "315 + 210 exceeds 500"); assertTrue(over.body().contains("credit limit"));
        assertTrue(c.get("/api/sales/customers/" + cust).body().contains("\"dues\":315.00"));
        assertEquals(409, c.post("/api/sales/receipts", "{\"customerId\":\"" + cust + "\",\"locationId\":\"" + loc + "\",\"shiftId\":\"" + shift + "\",\"amount\":400,\"method\":\"CASH\"}").statusCode(), "cannot receive more than owed");
        assertEquals(201, c.post("/api/sales/receipts", "{\"customerId\":\"" + cust + "\",\"locationId\":\"" + loc + "\",\"shiftId\":\"" + shift + "\",\"amount\":115,\"method\":\"CASH\"}").statusCode());
        assertTrue(c.get("/api/sales/customers/" + cust).body().contains("\"dues\":200.00"));
    }

    @Test @Order(9) void storeCreditRefundThenSpend() throws Exception {
        Client c = as("cash1");
        String inv = json(c.post("/api/sales/invoices", sale(shift, ln(prodA, "1"), cash("105"), "\"customerId\":\"" + cust + "\"")).body(), "id");
        String line = c.get("/api/sales/invoices/" + inv).body(); line = line.substring(line.indexOf("\"lines\":[{\"id\":\"") + 16, line.indexOf("\"lines\":[{\"id\":\"") + 52);
        assertEquals(201, c.post("/api/sales/returns", "{\"saleId\":\"" + inv + "\",\"reason\":\"changed mind\",\"refundMethod\":\"STORE_CREDIT\",\"lines\":[{\"saleLineId\":\"" + line + "\",\"quantity\":1,\"disposition\":\"RESTOCK\"}]}").statusCode());
        assertTrue(c.get("/api/sales/customers/" + cust).body().contains("\"storeCredit\":105.00"));
        assertEquals(201, c.post("/api/sales/invoices", sale(shift, ln(prodA, "1"), "{\"method\":\"STORE_CREDIT\",\"amount\":105}", "\"customerId\":\"" + cust + "\"")).statusCode());
        assertEquals(409, c.post("/api/sales/invoices", sale(shift, ln(prodA, "1"), "{\"method\":\"STORE_CREDIT\",\"amount\":105}", "\"customerId\":\"" + cust + "\"")).statusCode(), "credit already spent");
    }

    @Test @Order(10) void blindCloseVarianceNeedsNoteAndClosedShiftCannotSell() throws Exception {
        Client c = as("cash1");
        String view = c.get("/api/sales/shifts/" + shift).body();
        assertFalse(view.contains("\"expectedCash\""), "cashier does not see expected cash before counting: " + view);
        BigDecimal expected = new BigDecimal(as("mgr1").get("/api/sales/shifts/" + shift).body().replaceAll(".*\"expectedCash\":([0-9.]+).*", "$1"));
        BigDecimal counted = expected.subtract(new BigDecimal("10.00"));
        assertEquals(422, c.post("/api/sales/shifts/" + shift + "/close", "{\"countedCash\":" + counted + "}").statusCode(), "variance without a note");
        assertEquals(403, as("cash2").post("/api/sales/shifts/" + shift + "/close", "{\"countedCash\":" + counted + ",\"note\":\"x\"}").statusCode(), "not your shift");
        var closed = c.post("/api/sales/shifts/" + shift + "/close", "{\"countedCash\":" + counted + ",\"note\":\"counted twice, short by 10\"}");
        assertEquals(200, closed.statusCode(), closed.body());
        assertTrue(closed.body().contains("\"variance\":-10.00"), closed.body());
        assertEquals("10.00", q("SELECT coalesce(sum(jl.debit),0) FROM journal_line jl JOIN journal_entry je ON je.id=jl.entry_id JOIN account a ON a.id=jl.account_id WHERE je.source_type='TILL_CLOSE' AND je.source_id='" + shift + "' AND a.code='5200'"));
        assertEquals(409, c.post("/api/sales/invoices", sale(shift, ln(prodA, "1"), cash("105"), null)).statusCode(), "closed shift");
    }

    @Test @Order(11) void booksBalanceAndInventoryAccountMatchesStockValuation() throws Exception {
        assertEquals("0", q("SELECT count(*) FROM (SELECT entry_id FROM journal_line GROUP BY entry_id HAVING sum(debit) <> sum(credit)) t"), "every entry balances");
        // For this location: GL inventory (opening + COGS + restock) must equal the stock valuation at weighted-average cost.
        String gl = q("SELECT coalesce(sum(jl.debit - jl.credit),0) FROM journal_line jl JOIN journal_entry je ON je.id = jl.entry_id JOIN account a ON a.id = jl.account_id WHERE a.code='1200' AND je.location_id='" + loc + "'");
        String stock = q("SELECT coalesce(sum(on_hand * avg_cost),0) FROM stock_balance WHERE location_id='" + loc + "'");
        assertEquals(0, new BigDecimal(gl).compareTo(new BigDecimal(stock).setScale(2, java.math.RoundingMode.HALF_UP)), "GL inventory " + gl + " vs stock valuation " + stock);
        String sales = q("SELECT coalesce(sum(taxable),0) FROM sale WHERE location_id='" + loc + "'");
        String glSales = q("SELECT coalesce(sum(jl.credit - jl.debit),0) FROM journal_line jl JOIN journal_entry je ON je.id = jl.entry_id JOIN account a ON a.id = jl.account_id WHERE a.code='4000' AND je.location_id='" + loc + "'");
        assertEquals(0, new BigDecimal(sales).compareTo(new BigDecimal(glSales)), "sales account equals invoiced taxable value");
        assertEquals("0", q("SELECT count(*) FROM v_stock_reconciliation WHERE on_hand <> ledger_qty"));
    }

    @Test @Order(12) void completedSalesAreImmutableAndAccountingReportsWork() throws Exception {
        try (Connection c = db(); Statement s = c.createStatement()) {
            assertThrows(java.sql.SQLException.class, () -> s.execute("UPDATE sale SET total = 1 WHERE id = '" + firstInvoice + "'"));
            assertThrows(java.sql.SQLException.class, () -> s.execute("DELETE FROM sale_line"));
            assertThrows(java.sql.SQLException.class, () -> s.execute("UPDATE journal_line SET debit = debit + 1"));
        }
        Client o = owner();
        var tb = o.get("/api/accounting/trial-balance");
        assertEquals(200, tb.statusCode()); assertTrue(tb.body().contains("\"code\":\"4000\""));
        var pl = o.get("/api/accounting/profit-loss?from=2020-01-01&to=" + java.time.LocalDate.now());
        assertEquals(200, pl.statusCode()); assertTrue(pl.body().contains("netProfit"));
        assertEquals(403, as("cash1").get("/api/accounting/trial-balance").statusCode());
        assertEquals(200, o.get("/api/accounting/receivables").statusCode());
    }

    @Test @Order(13) void lockedBooksRefuseOlderPostings() throws Exception {
        Client o = owner();
        var exp = o.post("/api/accounting/expenses", "{\"locationId\":\"" + loc + "\",\"date\":\"" + java.time.LocalDate.now() + "\",\"accountCode\":\"5400\",\"amount\":1000,\"paidFrom\":\"CASH\",\"description\":\"shop rent\"}");
        assertEquals(201, exp.statusCode(), exp.body());
        assertEquals(200, o.post("/api/accounting/lock", "{\"lockedUntil\":\"" + java.time.LocalDate.now().minusDays(1) + "\"}").statusCode());
        assertEquals(409 , o.post("/api/accounting/lock", "{\"lockedUntil\":\"2020-01-01\"}").statusCode(), "locks only move forward");
        var old = o.post("/api/accounting/expenses", "{\"locationId\":\"" + loc + "\",\"date\":\"" + java.time.LocalDate.now().minusDays(5) + "\",\"accountCode\":\"5400\",\"amount\":10,\"paidFrom\":\"CASH\",\"description\":\"backdated\"}");
        assertTrue(old.statusCode() >= 400, "posting into a locked period must fail, got " + old.statusCode());
        assertEquals(201, o.post("/api/accounting/expenses", "{\"locationId\":\"" + loc + "\",\"date\":\"" + java.time.LocalDate.now() + "\",\"accountCode\":\"5400\",\"amount\":10,\"paidFrom\":\"CASH\",\"description\":\"today is open\"}").statusCode());
        x("UPDATE org_entity SET books_locked_until = NULL");
    }
}
