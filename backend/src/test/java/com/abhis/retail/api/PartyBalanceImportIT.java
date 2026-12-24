package com.abhis.retail.api;

import org.junit.jupiter.api.*;
import org.springframework.boot.test.context.SpringBootTest;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.LocalDate;

import static org.junit.jupiter.api.Assertions.*;

/** Opening balances for customers (receivable) and suppliers (open bill), booked against opening-balance equity. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class PartyBalanceImportIT extends AbstractApiIT {
    static String q(String sql) throws Exception { try (Connection c = db(); Statement s = c.createStatement(); ResultSet rs = s.executeQuery(sql)) { return rs.next() ? rs.getString(1) : null; } }
    Client owner() throws Exception { Client c = new Client(); assertEquals(200, c.login("owner", OWNER_PW).statusCode()); return c; }
    static String cust, sup;
    static final String ASOF = LocalDate.now().minusDays(10).toString();

    java.net.http.HttpResponse<String> imp(Client o, String kind, String csv, boolean dry) throws Exception { return o.postCsv("/api/migration/balances/" + kind + "?asOf=" + ASOF + "&dryRun=" + dry, csv); }

    @Test @Order(1) void setup() throws Exception {
        Client o = owner();
        var c = o.post("/api/sales/customers", "{\"name\":\"Balance Customer\",\"phone\":\"+919800000123\"}"); assertEquals(201, c.statusCode(), c.body()); cust = json(c.body(), "id");
        var s = o.post("/api/purchasing/suppliers", "{\"code\":\"PBAL1\",\"name\":\"Balance Supplier\",\"stateCode\":\"29\",\"paymentTermsDays\":15}"); assertEquals(201, s.statusCode(), s.body()); sup = json(s.body(), "id");
    }

    @Test @Order(2) void problemsAreReportedAndNothingIsBooked() throws Exception {
        Client o = owner();
        var r = imp(o, "customers", "phone,balance\n+919800000123,0\n+919811111111,50\n+919800000123,10\n,5\n+919800000123,12.345\n", false);
        assertEquals(200, r.statusCode(), r.body());
        for (String e : new String[]{"more than zero", "No active customer", "more than once", "Phone is missing", "at most 2 decimals"}) assertTrue(r.body().contains(e), e + " in " + r.body());
        assertEquals("0", q("SELECT count(*) FROM journal_entry WHERE source_type='OPENING_BALANCE'"));
        var future = o.postCsv("/api/migration/balances/customers?asOf=" + LocalDate.now().plusDays(1), "phone,balance\n+919800000123,5\n"); assertEquals(422, future.statusCode());
        var s = imp(o, "suppliers", "code,balance,duedate\nPBAL1,100," + LocalDate.now().minusDays(30) + "\nNOPE,5,\n", false);
        assertTrue(s.body().contains("before the as-of date") && s.body().contains("No active supplier"), s.body());
    }

    @Test @Order(3) void customerBalanceBecomesAReceivable() throws Exception {
        Client o = owner();
        var dry = imp(o, "customers", "phone,balance\n+919800000123,1500.50\n", true);
        assertTrue(dry.body().contains("\"dryRun\":true") && dry.body().contains("\"valid\":1") && dry.body().contains("\"imported\":0"), dry.body());
        assertEquals("0", q("SELECT count(*) FROM journal_entry WHERE source_type='OPENING_BALANCE'"));
        var r = imp(o, "customers", "phone,balance\n+919800000123,1500.50\n", false);
        assertTrue(r.body().contains("\"imported\":1") && r.body().contains("1500.5"), r.body());
        assertTrue(o.get("/api/sales/customers/" + cust).body().contains("\"dues\":1500.5"), o.get("/api/sales/customers/" + cust).body());
        assertEquals("1500.50", q("SELECT sum(jl.credit) FROM journal_line jl JOIN journal_entry je ON je.id=jl.entry_id JOIN account a ON a.id=jl.account_id WHERE je.source_type='OPENING_BALANCE' AND a.code='3000'"));
        assertEquals("1", q("SELECT count(*) FROM audit_log WHERE action='PARTY_BALANCES_IMPORTED'"));
        var again = imp(o, "customers", "phone,balance\n+919800000123,10\n", false);
        assertTrue(again.body().contains("already has an opening balance"), again.body());
    }

    @Test @Order(4) void supplierBalanceBecomesAnOpenBillThatCanBePaid() throws Exception {
        Client o = owner();
        var r = imp(o, "suppliers", "code,balance\npbal1,8000\n", false);
        assertTrue(r.body().contains("\"imported\":1"), r.body());
        assertEquals("OPEN", q("SELECT status FROM supplier_bill WHERE supplier_bill_no='OPENING-PBAL1'"));
        assertEquals(LocalDate.now().minusDays(10).plusDays(15).toString(), q("SELECT due_date FROM supplier_bill WHERE supplier_bill_no='OPENING-PBAL1'"), "due date from the supplier's payment terms");
        assertEquals("0.00", q("SELECT tax_total FROM supplier_bill WHERE supplier_bill_no='OPENING-PBAL1'"));
        String bill = q("SELECT id FROM supplier_bill WHERE supplier_bill_no='OPENING-PBAL1'");
        var pay = o.post("/api/purchasing/payments", "{\"supplierId\":\"" + sup + "\",\"amount\":3000,\"method\":\"BANK_TRANSFER\",\"reference\":\"UTR12345\",\"allocations\":[{\"billId\":\"" + bill + "\",\"amount\":3000}]}");
        assertEquals(201, pay.statusCode(), pay.body());
        assertEquals("PART_PAID", q("SELECT status FROM supplier_bill WHERE id='" + bill + "'"));
        // every journal entry still balances
        assertEquals("0", q("SELECT count(*) FROM (SELECT entry_id FROM journal_line GROUP BY entry_id HAVING sum(debit) <> sum(credit)) x"));
        assertTrue(imp(o, "suppliers", "code,balance\nPBAL1,10\n", false).body().contains("already has an opening balance"));
    }

    @Test @Order(5) void signedOutCallerIsRefused() throws Exception {
        var r = new Client().postCsv("/api/migration/balances/customers?asOf=" + ASOF, "phone,balance\n+919800000123,5\n");
        assertTrue(r.statusCode() == 401 || r.statusCode() == 403, "" + r.statusCode());
    }
}
