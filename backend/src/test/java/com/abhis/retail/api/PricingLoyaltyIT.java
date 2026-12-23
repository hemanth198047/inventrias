package com.abhis.retail.api;

import org.junit.jupiter.api.*;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.LocalDate;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class PricingLoyaltyIT extends AbstractApiIT {
    static String q(String sql) throws Exception { try (Connection c = db(); Statement s = c.createStatement(); ResultSet rs = s.executeQuery(sql)) { rs.next(); return rs.getString(1); } }
    static void x(String sql) throws Exception { try (Connection c = db(); Statement s = c.createStatement()) { s.execute(sql); } }
    static BigDecimal bd(String s) { return new BigDecimal(s); }

    static String loc, till, shift, item, cust, promo20, promoExpired, saleId, lineId;

    Client owner() throws Exception { Client c = new Client(); c.login("owner", OWNER_PW); return c; }
    Client cashier() throws Exception { Client c = new Client(); assertEquals(200, c.login("lcash", SHOP_PW).statusCode()); return c; }
    String promoBody(String name, String kind, String value, String minQty, LocalDate from, LocalDate to) {
        return "{\"name\":\"" + name + "\",\"kind\":\"" + kind + "\",\"value\":" + value + ",\"variantId\":\"" + item + "\",\"minQty\":" + minQty + ",\"validFrom\":\"" + from + "\",\"validTo\":\"" + to + "\"}";
    }
    String sale(String lines, String extra) { return "{\"shiftId\":\"" + shift + "\",\"customerId\":\"" + cust + "\",\"lines\":[" + lines + "],\"payments\":[{\"method\":\"CASH\",\"amount\":2000}]" + (extra == null ? "" : "," + extra) + "}"; }
    String line(String qty, String extra) { return "{\"variantId\":\"" + item + "\",\"quantity\":" + qty + (extra == null ? "" : "," + extra) + "}"; }
    String points() throws Exception { return q("SELECT coalesce(sum(points),0) FROM loyalty_ledger WHERE customer_id='" + cust + "'"); }

    @Test @Order(1) void setup() throws Exception {
        String entity = q("SELECT id FROM org_entity LIMIT 1");
        x("INSERT INTO location(entity_id, code, name, location_type, state_code) VALUES ('" + entity + "','PL-A','Promo A','STORE','29')");
        loc = q("SELECT id FROM location WHERE code='PL-A'");
        x("INSERT INTO tax_class(code, name) VALUES ('PL5','five pl')");
        x("INSERT INTO tax_rule(tax_class_id, gst_rate_pct, valid_from, source_reference) SELECT id, 5, '2020-01-01', 'TEST FIXTURE - not a legal reference' FROM tax_class WHERE code='PL5'");
        UUID u = UUID.randomUUID();
        x("INSERT INTO app_user(id, username, display_name, password_hash, must_change_password) VALUES ('" + u + "','lcash','lcash','" + new BCryptPasswordEncoder(4).encode(SHOP_PW) + "', false)");
        x("INSERT INTO user_role_assignment(user_id, role_id, location_id) SELECT '" + u + "', r.id, '" + loc + "' FROM role r WHERE r.code='CASHIER'");
        Client o = owner();
        var p = o.post("/api/catalogue/products", "{\"name\":\"Promo item\",\"itemType\":\"STOCKED\",\"trackingMode\":\"NONE\",\"baseUom\":\"PCS\",\"taxClassId\":\"" + q("SELECT id FROM tax_class WHERE code='PL5'") + "\",\"variants\":[{\"sku\":\"PL-1\",\"standardMrp\":100,\"standardSellingPrice\":100}]}");
        assertEquals(201, p.statusCode(), p.body());
        int i = p.body().indexOf("\"variants\":[{\"id\":\""); item = p.body().substring(i + 19, i + 55);
        String pid = q("SELECT product_id FROM product_variant WHERE id='" + item + "'");
        assertEquals(200, o.post("/api/catalogue/products/" + pid + "/lifecycle", "{\"to\":\"ACTIVE\",\"version\":" + q("SELECT version FROM product WHERE id='" + pid + "'") + "}").statusCode());
        assertEquals(201, o.post("/api/inventory/movements", "{\"locationId\":\"" + loc + "\",\"variantId\":\"" + item + "\",\"type\":\"OPENING\",\"quantity\":100,\"unitCost\":60}").statusCode());
        till = json(o.post("/api/sales/tills", "{\"locationId\":\"" + loc + "\",\"code\":\"PT1\",\"name\":\"Promo till\"}").body(), "id");
        var sh = cashier().post("/api/sales/shifts", "{\"tillId\":\"" + till + "\",\"openingFloat\":0}");
        assertEquals(201, sh.statusCode(), sh.body()); shift = json(sh.body(), "id");
        var c = o.post("/api/sales/customers", "{\"name\":\"Loyal Lata\",\"phone\":\"9000000011\"}");
        assertEquals(201, c.statusCode(), c.body()); cust = json(c.body(), "id");
    }

    @Test @Order(2) void promotionRulesAndQuote() throws Exception {
        LocalDate d = LocalDate.now();
        assertEquals(403, cashier().post("/api/pricing/promotions", promoBody("sneaky", "PERCENT_OFF", "50", "1", d, d)).statusCode(), "cashiers cannot create promotions");
        Client o = owner();
        assertEquals(422, o.post("/api/pricing/promotions", promoBody("bad", "BOGO", "10", "1", d, d)).statusCode());
        assertEquals(422, o.post("/api/pricing/promotions", promoBody("bad", "PERCENT_OFF", "120", "1", d, d)).statusCode());
        assertEquals(422, o.post("/api/pricing/promotions", promoBody("bad", "PERCENT_OFF", "10", "1", d, d.minusDays(1))).statusCode());
        var a = o.post("/api/pricing/promotions", promoBody("Bulk 20", "PERCENT_OFF", "20", "5", d.minusDays(1), d.plusDays(1)));
        assertEquals(201, a.statusCode(), a.body()); promo20 = json(a.body(), "id");
        var e = o.post("/api/pricing/promotions", promoBody("Old sale", "PERCENT_OFF", "30", "1", d.minusDays(10), d.minusDays(5)));
        promoExpired = json(e.body(), "id");
        var small = cashier().post("/api/pricing/quote", "{\"locationId\":\"" + loc + "\",\"lines\":[{\"variantId\":\"" + item + "\",\"quantity\":2}]}");
        assertEquals(200, small.statusCode(), small.body());
        assertTrue(small.body().contains("\"discountAmount\":0") && small.body().contains("\"net\":200.00"), small.body());
        var big = cashier().post("/api/pricing/quote", "{\"locationId\":\"" + loc + "\",\"lines\":[{\"variantId\":\"" + item + "\",\"quantity\":5}]}");
        assertTrue(big.body().contains("\"discountAmount\":100.00") && big.body().contains("\"net\":400.00") && big.body().contains(promo20), "expired promotion must not be offered: " + big.body());
    }

    @Test @Order(3) void saleHonoursPromotionsAndStillPolicesManualDiscounts() throws Exception {
        Client c = cashier();
        assertEquals(403, c.post("/api/sales/invoices", sale(line("5", "\"discountPct\":20"), null)).statusCode(), "a manual 20% is above the cashier limit");
        assertEquals(422, c.post("/api/sales/invoices", sale(line("2", "\"promotionId\":\"" + promo20 + "\""), null)).statusCode(), "below the minimum quantity");
        assertEquals(422, c.post("/api/sales/invoices", sale(line("5", "\"promotionId\":\"" + promoExpired + "\""), null)).statusCode(), "expired promotion");
        assertEquals(422, c.post("/api/sales/invoices", sale(line("5", "\"promotionId\":\"" + promo20 + "\",\"discountPct\":5"), null)).statusCode(), "no stacking with a manual discount");
        assertEquals("100.000", q("SELECT sum(on_hand) FROM stock_balance WHERE variant_id='" + item + "'"), "refused sales take no stock");
        var r = c.post("/api/sales/invoices", sale(line("5", "\"promotionId\":\"" + promo20 + "\""), null));
        assertEquals(201, r.statusCode(), r.body());
        assertTrue(r.body().contains("\"total\":400.00"), r.body());
        assertEquals("4", points(), "1 point per 100 rupees paid");
        assertEquals(promo20, q("SELECT promotion_id FROM sale_line sl JOIN sale s ON s.id = sl.sale_id WHERE s.invoice_no='" + json(r.body(), "invoiceNo") + "'"));
    }

    @Test @Order(4) void redemptionTurnsPointsIntoStoreCreditAndKeepsBooksBalanced() throws Exception {
        Client o = owner(), c = cashier();
        assertEquals(422, c.post("/api/loyalty/redeem", "{\"customerId\":\"" + cust + "\",\"points\":10}").statusCode(), "below the minimum redemption");
        assertEquals(403, c.post("/api/loyalty/adjust", "{\"customerId\":\"" + cust + "\",\"points\":100,\"reason\":\"gift\"}").statusCode(), "cashiers cannot grant points");
        assertEquals(422, o.post("/api/loyalty/adjust", "{\"customerId\":\"" + cust + "\",\"points\":100,\"reason\":\"\"}").statusCode(), "reason required");
        assertEquals(200, o.post("/api/loyalty/adjust", "{\"customerId\":\"" + cust + "\",\"points\":100,\"reason\":\"welcome bonus\"}").statusCode());
        assertEquals("104", points());
        assertEquals(409, c.post("/api/loyalty/redeem", "{\"customerId\":\"" + cust + "\",\"points\":200}").statusCode(), "cannot redeem more than the balance");
        var r = c.post("/api/loyalty/redeem", "{\"customerId\":\"" + cust + "\",\"points\":60}");
        assertEquals(200, r.statusCode(), r.body());
        assertTrue(r.body().contains("\"storeCreditAdded\":60.00") && r.body().contains("\"balance\":44"), r.body());
        assertEquals(0, bd("60").compareTo(bd(q("SELECT coalesce(sum(jl.credit - jl.debit),0) FROM journal_line jl JOIN account a ON a.id = jl.account_id WHERE a.code='2200' AND jl.party_id='" + cust + "'"))), "store credit now owed to the customer");
        assertEquals(0, bd("60").compareTo(bd(q("SELECT coalesce(sum(jl.debit - jl.credit),0) FROM journal_line jl JOIN account a ON a.id = jl.account_id WHERE a.code='5440'"))), "the cost is booked on redemption");
        var hist = c.get("/api/loyalty/customers/" + cust);
        assertTrue(hist.body().contains("\"balance\":44") && hist.body().contains("REDEEM"), hist.body());
        assertEquals("0", q("SELECT count(*) FROM (SELECT entry_id FROM journal_line GROUP BY entry_id HAVING sum(debit) <> sum(credit)) t"));
    }

    @Test @Order(5) void returnsTakeBackEarnedPointsProRata() throws Exception {
        Client c = cashier();
        var s = c.post("/api/sales/invoices", sale(line("10", "\"promotionId\":\"" + promo20 + "\""), null));
        assertEquals(201, s.statusCode(), s.body());
        assertTrue(s.body().contains("\"total\":800.00"), s.body());
        saleId = json(s.body(), "id");
        lineId = s.body().substring(s.body().indexOf("\"lines\":[{\"id\":\"") + 16, s.body().indexOf("\"lines\":[{\"id\":\"") + 52);
        assertEquals("52", points(), "44 + 8 earned");
        var r1 = c.post("/api/sales/returns", "{\"saleId\":\"" + saleId + "\",\"shiftId\":\"" + shift + "\",\"reason\":\"half back\",\"refundMethod\":\"CASH\",\"lines\":[{\"saleLineId\":\"" + lineId + "\",\"quantity\":5,\"disposition\":\"RESTOCK\"}]}");
        assertEquals(201, r1.statusCode(), r1.body());
        assertEquals("48", points(), "half of the 8 points taken back");
        var r2 = c.post("/api/sales/returns", "{\"saleId\":\"" + saleId + "\",\"shiftId\":\"" + shift + "\",\"reason\":\"rest back\",\"refundMethod\":\"CASH\",\"lines\":[{\"saleLineId\":\"" + lineId + "\",\"quantity\":5,\"disposition\":\"RESTOCK\"}]}");
        assertEquals(201, r2.statusCode(), r2.body());
        assertEquals("44", points(), "all points for the sale reversed, never more");
    }

    @Test @Order(6) void loyaltyLedgerIsAppendOnly() throws Exception {
        Exception e = assertThrows(Exception.class, () -> x("UPDATE loyalty_ledger SET points = 9999 WHERE customer_id='" + cust + "'"));
        assertTrue(e.getMessage().contains("append-only"), e.getMessage());
        assertThrows(Exception.class, () -> x("DELETE FROM loyalty_ledger WHERE customer_id='" + cust + "'"));
        assertEquals("44", points());
    }
}
