package com.abhis.retail.api;

import org.junit.jupiter.api.*;
import org.springframework.boot.test.context.SpringBootTest;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class PartyImportIT extends AbstractApiIT {
    static String q(String sql) throws Exception { try (Connection c = db(); Statement s = c.createStatement(); ResultSet rs = s.executeQuery(sql)) { rs.next(); return rs.getString(1); } }
    Client owner() throws Exception { Client c = new Client(); assertEquals(200, c.login("owner", OWNER_PW).statusCode()); return c; }

    static final String CUST = "name,phone,email,gstin,statecode,address,creditlimit,marketingconsent\n";

    @Test @Order(1) void customerDryRunListsEveryProblemAndWritesNothing() throws Exception {
        String csv = CUST
                + "Asha Rao,98450 11111,asha@example.com,,,12 MG Road,0,yes\n"      // 2 fine
                + ",98450 22222,,,,,,\n"                                           // 3 no name
                + "Bad Phone,abc,,,,,,\n"                                          // 4 bad phone
                + "Same Phone,98450 11111,,,,,,\n"                                 // 5 duplicate phone in file
                + "Bad Mail,98450 33333,not-an-email,,,,,\n"                       // 6 bad email
                + "Gst Mismatch,98450 44444,,29ABCDE1234F1Z5,27,,,\n"              // 7 gstin state mismatch
                + "Limit,98450 55555,,,,,lots,\n";                                 // 8 bad credit limit
        Client c = owner();
        var r = c.postCsv("/api/migration/customers?dryRun=true", csv);
        assertEquals(200, r.statusCode(), r.body());
        for (int line = 3; line <= 8; line++) assertTrue(r.body().contains("\"line\":" + line), "line " + line + " missing in " + r.body());
        assertFalse(r.body().contains("\"line\":2"), "good row is not an error");
        assertTrue(r.body().contains("Phone must be 6") && !r.body().contains("must match \\\""), "plain-language messages: " + r.body());
        assertTrue(r.body().contains("\"imported\":0") && r.body().contains("ignored on purpose"), r.body());
        var real = c.postCsv("/api/migration/customers?dryRun=false", csv);
        assertEquals(200, real.statusCode());
        assertTrue(real.body().contains("\"imported\":0"));
        assertEquals("0", q("SELECT count(*) FROM customer WHERE name IN ('Asha Rao','Same Phone')"), "nothing written when any row is bad");
    }

    @Test @Order(2) void cleanCustomerFileImportsAndNeverCarriesConsent() throws Exception {
        String csv = CUST + "Asha Rao,98450 11111,asha@example.com,,,12 MG Road,0,yes\nRavi K,98450 66666,,29ABCDE1234F1Z5,29,,5000,\n";
        Client c = owner();
        var dry = c.postCsv("/api/migration/customers", csv);   // dryRun defaults to true
        assertTrue(dry.body().contains("\"dryRun\":true") && dry.body().contains("\"valid\":2") && dry.body().contains("\"imported\":0"), dry.body());
        assertEquals("0", q("SELECT count(*) FROM customer WHERE name='Asha Rao'"));
        var real = c.postCsv("/api/migration/customers?dryRun=false", csv);
        assertEquals(200, real.statusCode(), real.body());
        assertTrue(real.body().contains("\"imported\":2"), real.body());
        assertEquals("f", q("SELECT marketing_consent FROM customer WHERE name='Asha Rao'"), "consent in a file is not consent");
        assertEquals("5000.00", q("SELECT credit_limit FROM customer WHERE name='Ravi K'"));
        assertEquals("2", q("SELECT count(*) FROM audit_log WHERE action='CUSTOMER_CREATED' AND entity_id IN (SELECT id::text FROM customer WHERE name IN ('Asha Rao','Ravi K'))"));
        // re-running the same file is refused because the phones now exist
        var again = c.postCsv("/api/migration/customers?dryRun=false", csv);
        assertTrue(again.body().contains("already exists") && again.body().contains("\"imported\":0"), again.body());
        assertEquals("2", q("SELECT count(*) FROM customer WHERE name IN ('Asha Rao','Ravi K')"));
    }

    static final String SUP = "code,name,gstin,statecode,contact,phone,email,address,paymentdays\n";

    @Test @Order(3) void supplierFileIsCheckedThenImported() throws Exception {
        Client c = owner();
        String bad = SUP
                + "PIMPA,Alpha Traders,29PQRST5678K1Z5,29,Meena,98450 77777,a@example.com,Bengaluru,30\n"   // 2 fine
                + "PIMPA,Dup Code,,29,,,,,\n"                                                              // 3 dup code in file
                + "PIMPB,Wrong State,29ABCDE1234G1Z5,27,,,,,\n"                                            // 4 gstin/state
                + "PIMPC,Bad Days,,29,,,,,many\n"                                                          // 5 days not number
                + "SUP D,Space Code,,29,,,,,\n"                                                           // 6 invalid code
                + "PIMPE,Bad State,,9,,,,,\n";                                                             // 7 bad state code
        var r = c.postCsv("/api/migration/suppliers", bad);
        assertEquals(200, r.statusCode(), r.body());
        for (int line = 3; line <= 7; line++) assertTrue(r.body().contains("\"line\":" + line), "line " + line + " in " + r.body());
        assertFalse(r.body().contains("\"line\":2"));
        assertEquals("0", q("SELECT count(*) FROM supplier WHERE code LIKE 'PIMP_'"));
        String good = SUP + "PIMPA,Alpha Traders,29PQRST5678K1Z5,29,Meena,98450 77777,a@example.com,Bengaluru,30\nPIMPB,Beta Foods,,29,,,,,\n";
        var real = c.postCsv("/api/migration/suppliers?dryRun=false", good);
        assertTrue(real.body().contains("\"imported\":2"), real.body());
        assertEquals("30", q("SELECT payment_terms_days FROM supplier WHERE code='PIMPA'"));
        var again = c.postCsv("/api/migration/suppliers?dryRun=false", good);
        assertTrue(again.body().contains("already exists") && again.body().contains("\"imported\":0"), again.body());
    }

    @Test @Order(4) void headersAreRequiredAndAnonymousIsRefused() throws Exception {
        Client c = owner();
        assertTrue(c.postCsv("/api/migration/suppliers", "name\nX\n").body().contains("needs a"));
        assertTrue(c.postCsv("/api/migration/customers", "phone\n98450 1\n").body().contains("needs a"));
        assertEquals(401, new Client().postCsv("/api/migration/customers", CUST).statusCode());
    }
}
