package com.abhis.retail.core;

import com.abhis.retail.core.money.Money;
import com.abhis.retail.core.tax.*;
import org.junit.jupiter.api.Test;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Random;
import static org.junit.jupiter.api.Assertions.*;

/** Arithmetic tests with hand-derived expectations. Rates are inputs, not legal claims. */
class GstCalculatorTest {
    private static Money inr(String s) { return Money.ofExact("INR", s); }
    private static BigDecimal d(String s) { return new BigDecimal(s); }

    @Test void inclusiveCleanSplit() {
        TaxBreakdown t = GstCalculator.compute(inr("118.00"), d("18"), BigDecimal.ZERO, true, true);
        assertEquals(inr("100.00"), t.taxable()); assertEquals(inr("9.00"), t.cgst()); assertEquals(inr("9.00"), t.sgst());
        assertEquals(inr("0.00"), t.igst()); assertEquals(inr("118.00"), t.total());
    }
    @Test void inclusiveAwkwardSplitPaisaGoesToSgst() {
        TaxBreakdown t = GstCalculator.compute(inr("100.00"), d("18"), BigDecimal.ZERO, true, true);
        assertEquals(inr("84.75"), t.taxable()); assertEquals(inr("7.63"), t.cgst()); assertEquals(inr("7.62"), t.sgst());
        assertEquals(inr("100.00"), t.total());
    }
    @Test void exclusiveInterState() {
        TaxBreakdown t = GstCalculator.compute(inr("100.00"), d("18"), BigDecimal.ZERO, false, false);
        assertEquals(inr("18.00"), t.igst()); assertEquals(inr("0.00"), t.cgst()); assertEquals(inr("118.00"), t.total());
    }
    @Test void exclusiveRoundsComponentToPaisa() {
        TaxBreakdown t = GstCalculator.compute(inr("99.99"), d("12"), BigDecimal.ZERO, true, false);
        assertEquals(inr("6.00"), t.cgst()); assertEquals(inr("6.00"), t.sgst()); assertEquals(inr("111.99"), t.total());
    }
    @Test void cessExclusive() {
        TaxBreakdown t = GstCalculator.compute(inr("1000.00"), d("28"), d("12"), false, false);
        assertEquals(inr("280.00"), t.igst()); assertEquals(inr("120.00"), t.cess()); assertEquals(inr("1400.00"), t.total());
    }
    @Test void cessInclusiveRoundTrips() {
        TaxBreakdown t = GstCalculator.compute(inr("1400.00"), d("28"), d("12"), true, true);
        assertEquals(inr("1000.00"), t.taxable()); assertEquals(inr("140.00"), t.cgst()); assertEquals(inr("140.00"), t.sgst()); assertEquals(inr("120.00"), t.cess());
    }
    @Test void zeroRateLeavesAmountUntouched() {
        TaxBreakdown t = GstCalculator.compute(inr("55.55"), BigDecimal.ZERO, BigDecimal.ZERO, true, true);
        assertEquals(inr("55.55"), t.taxable()); assertTrue(t.totalTax().isZero());
    }
    @Test void invariantsHoldForManyAmountsAndRates_randomised() {
        Random r = new Random(7);
        String[] rates = {"0", "0.25", "3", "5", "12", "18", "28", "40"};
        for (int i = 0; i < 20_000; i++) {
            Money amt = Money.ofRounded("INR", BigDecimal.valueOf(1 + r.nextInt(5_000_000)).movePointLeft(2), RoundingMode.DOWN);
            BigDecimal rate = d(rates[r.nextInt(rates.length)]);
            BigDecimal cess = r.nextInt(5) == 0 ? d("12") : BigDecimal.ZERO;
            boolean intra = r.nextBoolean(), incl = r.nextBoolean();
            TaxBreakdown t = GstCalculator.compute(amt, rate, cess, intra, incl);
            assertEquals(t.total(), t.taxable().add(t.totalTax()), "parts must sum to total for " + amt + " @" + rate + " incl=" + incl);
            if (incl) assertEquals(amt, t.total(), "customer pays the displayed price");
            assertFalse(t.taxable().isNegative()); assertFalse(t.cgst().isNegative()); assertFalse(t.sgst().isNegative());
            if (intra) {
                assertTrue(t.igst().isZero());
                assertTrue(t.cgst().subtract(t.sgst()).amount().abs().compareTo(new BigDecimal("0.01")) <= 0, "CGST and SGST differ by at most one paisa");
            } else assertTrue(t.cgst().isZero() && t.sgst().isZero());
        }
    }
    @Test void negativeRatesRejected() {
        assertThrows(IllegalArgumentException.class, () -> GstCalculator.compute(inr("1.00"), d("-1"), BigDecimal.ZERO, true, true));
    }
    @Test void placeOfSupply() {
        assertTrue(PlaceOfSupply.isIntraState("29", "29")); assertFalse(PlaceOfSupply.isIntraState("29", "36"));
        assertThrows(IllegalArgumentException.class, () -> PlaceOfSupply.isIntraState("KA", "29"));
        assertThrows(IllegalArgumentException.class, () -> PlaceOfSupply.isIntraState(null, "29"));
    }
}
