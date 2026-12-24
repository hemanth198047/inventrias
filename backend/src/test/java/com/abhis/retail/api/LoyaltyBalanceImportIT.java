package com.abhis.retail.api;

import org.junit.jupiter.api.*;
import org.springframework.boot.test.context.SpringBootTest;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.LocalDate;

import static org.junit.jupiter.api.Assertions.*;

/** Opening loyalty points and store credit: checked first, loaded once, store credit usable at once. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class LoyaltyBalanceImportIT extends AbstractApiIT {
    static String q(String sql) throws Exception { try (Connection c = db(); Statement s = c.createStatement(); ResultSet rs = s.executeQuery(sql)) { return rs.next() ? rs.getString(1) : null; } }
    Client owner() throws Exception { Client c = new Client(); assertEquals(200, c.login("owner", OWNER_PW).statusCode()); return c; }
    static String cust;
    static final String ASOF = LocalDate.now().minusDays(5).toString();
    java.net.http.HttpResponse<String> imp(Client o, String csv, boolean dry) throws Exception { return o.postCsv("/api/migration/loyalty-balances?asOf=" + ASOF + "&dryRun=" + dry, csv); }

    @Test @Order(1) void setup() throws Exception {
        var c = owner().post("/api/sales/customers", "{\"name\":\"Loyal Lena\",\"phone\":\"+919800000457\"}"); assertEquals(201, c.statusCode(), c.body()); cust = json(c.body(), "id");
    }

    @Test @Order(2) void problemsAreReportedAndNothingIsLoaded() throws Exception {
        Client o = owner();
        var r = imp(o, "phone,points,storecredit\n+919800000457,-5,\n+919899999999,10,\n+919800000457,1,\n,3,\n+919800000457,,12.345\n", false);
        assertEquals(200, r.statusCode(), r.body());
        for (String e : new String[]{"whole number", "No active customer", "more than once", "Phone is missing", "at most 2 decimals"}) assertTrue(r.body().contains(e), e + " in " + r.body());
        assertEquals("0", q("SELECT count(*) FROM loyalty_ledger WHERE note LIKE 'Opening points%'"));
        assertEquals(422, o.postCsv("/api/migration/loyalty-balances?asOf=" + LocalDate.now().plusDays(1), "phone,points\n+919800000457,5\n").statusCode());
        assertTrue(imp(o, "phone,points\n+919800000457,0\n", false).body().contains("Nothing to load"));
        assertTrue(imp(o, "phone\n+919800000457\n", false).body().contains("needs a \\\"points\\\""));
    }

    @Test @Order(3) void pointsAndStoreCreditAreLoadedOnce() throws Exception {
        Client o = owner();
        var dry = imp(o, "phone,points,storecredit\n+919800000457,120,250.50\n", true);
        assertTrue(dry.body().contains("\"dryRun\":true") && dry.body().contains("\"imported\":0"), dry.body());
        assertEquals("0", q("SELECT count(*) FROM loyalty_ledger WHERE note LIKE 'Opening points%'"));
        var r = imp(o, "phone,points,storecredit\n+919800000457,120,250.50\n", false);
        assertTrue(r.body().contains("\"imported\":1") && r.body().contains("\"points\":120") && r.body().contains("250.5"), r.body());
        assertTrue(o.get("/api/loyalty/customers/" + cust).body().contains("120"), o.get("/api/loyalty/customers/" + cust).body());
        assertTrue(o.get("/api/sales/customers/" + cust).body().contains("\"storeCredit\":250.5"), o.get("/api/sales/customers/" + cust).body());
        assertEquals("250.50", q("SELECT sum(jl.debit) FROM journal_line jl JOIN journal_entry je ON je.id=jl.entry_id JOIN account a ON a.id=jl.account_id WHERE je.source_type='OPENING_STORE_CREDIT' AND a.code='3000'"));
        assertEquals("1", q("SELECT count(*) FROM audit_log WHERE action='LOYALTY_BALANCES_IMPORTED'"));
        var again = imp(o, "phone,points,storecredit\n+919800000457,5,5\n", false);
        assertTrue(again.body().contains("already has opening points") && again.body().contains("already has opening store credit"), again.body());
    }
}
