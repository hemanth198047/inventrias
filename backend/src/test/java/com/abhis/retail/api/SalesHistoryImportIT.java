package com.abhis.retail.api;

import org.junit.jupiter.api.*;
import org.springframework.boot.test.context.SpringBootTest;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;

import static org.junit.jupiter.api.Assertions.*;

/** Old invoices kept as an archive only: checked first, loaded once, and never touching stock, journals or the GST register. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class SalesHistoryImportIT extends AbstractApiIT {
    static String q(String sql) throws Exception { try (Connection c = db(); Statement s = c.createStatement(); ResultSet rs = s.executeQuery(sql)) { return rs.next() ? rs.getString(1) : null; } }
    Client owner() throws Exception { Client c = new Client(); assertEquals(200, c.login("owner", OWNER_PW).statusCode()); return c; }
    static String stockBefore, journalBefore;

    @Test @Order(1) void problemsAreReportedPerLineAndNothingIsSaved() throws Exception {
        stockBefore = q("SELECT count(*) FROM stock_ledger"); journalBefore = q("SELECT count(*) FROM journal_entry");
        var r = owner().postCsv("/api/migration/sales-history?dryRun=false",
            "invoiceno,date,total,taxable,tax,paymentmethod,customerphone,location\nH-1,31/03/2026,100,,,,,\nH-2,2026-03-31,abc,,,,,\nH-3,2026-03-31,100,80,10,,,\nH-4,2026-03-31,100,,,BARTER,,\nH-5,2026-03-31,100,,,,12,\nH-6,2026-03-31,100,,,,,NOPE\nH-6,2026-03-31,100,,,,,\n,2026-03-31,5,,,,,\nH-7,2999-01-01,5,,,,,\n");
        assertEquals(200, r.statusCode(), r.body());
        for (String e : new String[]{"YYYY-MM-DD", "Total must be a number", "plus tax", "Payment method must be", "Phone must be", "No location with code NOPE", "more than once", "Invoice number is missing", "in the future"})
            assertTrue(r.body().contains(e), e + " in " + r.body());
        assertEquals("0", q("SELECT count(*) FROM historic_sale"));
    }

    @Test @Order(2) void dryRunThenImportLoadsOnlyTheArchive() throws Exception {
        Client o = owner();
        String file = "invoiceno,date,total,taxable,tax,customername,customerphone,paymentmethod\nOLD-1,2026-01-15,1050,1000,50,Asha,+919800011122,upi\nOLD-2,2026-01-20,525.50,,,Ravi,,CASH\nOLD-3,2026-02-02,200,,,,,\n";
        var dry = o.postCsv("/api/migration/sales-history", file);
        assertTrue(dry.body().contains("\"dryRun\":true") && dry.body().contains("\"valid\":3") && dry.body().contains("\"imported\":0"), dry.body());
        assertEquals("0", q("SELECT count(*) FROM historic_sale"));
        var r = o.postCsv("/api/migration/sales-history?dryRun=false", file);
        assertTrue(r.body().contains("\"imported\":3") && r.body().contains("1775.5"), r.body());
        assertEquals(stockBefore, q("SELECT count(*) FROM stock_ledger"), "no stock movement");
        assertEquals(journalBefore, q("SELECT count(*) FROM journal_entry"), "nothing booked");
        assertEquals("0", q("SELECT count(*) FROM sale WHERE invoice_no LIKE 'OLD-%'"), "not a sale of this system");
        assertEquals("UPI", q("SELECT payment_method FROM historic_sale WHERE invoice_no='OLD-1'"));
    }

    @Test @Order(3) void secondLoadOfTheSameInvoiceIsRefused() throws Exception {
        var r = owner().postCsv("/api/migration/sales-history?dryRun=false", "invoiceno,date,total\nold-1,2026-01-15,10\n");
        assertTrue(r.body().contains("was already loaded"), r.body());
    }

    @Test @Order(4) void searchAndMonthlyTotals() throws Exception {
        Client o = owner();
        var s = o.get("/api/migration/sales-history?q=asha");
        assertTrue(s.body().contains("OLD-1") && !s.body().contains("OLD-2"), s.body());
        var range = o.get("/api/migration/sales-history?from=2026-02-01&to=2026-02-28");
        assertTrue(range.body().contains("OLD-3") && !range.body().contains("OLD-1"), range.body());
        var m = o.get("/api/migration/sales-history/monthly");
        assertTrue(m.body().contains("\"month\":\"2026-01\"") && m.body().contains("\"invoices\":2") && m.body().contains("1575.5"), m.body());
    }

    @Test @Order(5) void signedOutCallerIsRefused() throws Exception {
        assertTrue(new Client().get("/api/migration/sales-history").statusCode() == 401);
        assertTrue(new Client().postCsv("/api/migration/sales-history?dryRun=false", "invoiceno,date,total\nZ,2026-01-01,1\n").statusCode() >= 401);
    }
}
