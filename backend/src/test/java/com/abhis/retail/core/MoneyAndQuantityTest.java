package com.abhis.retail.core;

import com.abhis.retail.core.money.Money;
import com.abhis.retail.core.qty.*;
import org.junit.jupiter.api.Test;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;
import java.util.Random;
import static org.junit.jupiter.api.Assertions.*;

class MoneyAndQuantityTest {
    private static final UnitSpec PCS = new UnitSpec("PCS", 0);
    private static final UnitSpec KG = new UnitSpec("KG", 3);

    @Test void exactRejectsExcessPrecision() {
        assertThrows(ArithmeticException.class, () -> Money.ofExact("INR", "1.234"));
        assertEquals("INR 1.20", Money.ofExact("INR", "1.2").toString());
    }
    @Test void roundingIsExplicitAndHalfUpWhenAsked() {
        assertEquals(Money.ofExact("INR", "1.23"), Money.ofRounded("INR", new BigDecimal("1.225"), RoundingMode.HALF_UP));
        assertEquals(Money.ofExact("INR", "1.22"), Money.ofRounded("INR", new BigDecimal("1.225"), RoundingMode.HALF_EVEN));
        assertThrows(NullPointerException.class, () -> Money.ofRounded("INR", BigDecimal.ONE, null));
    }
    @Test void addSubtractAreExactAndCurrencySafe() {
        Money a = Money.ofExact("INR", "0.10"), b = Money.ofExact("INR", "0.20");
        assertEquals(Money.ofExact("INR", "0.30"), a.add(b));
        assertThrows(IllegalArgumentException.class, () -> a.add(Money.ofExact("USD", "1.00")));
    }
    @Test void allocateThirdsSumsExactly() {
        List<Money> parts = Money.ofExact("INR", "100.00").allocate(List.of(BigDecimal.ONE, BigDecimal.ONE, BigDecimal.ONE));
        assertEquals(List.of(Money.ofExact("INR", "33.34"), Money.ofExact("INR", "33.33"), Money.ofExact("INR", "33.33")), parts);
    }
    @Test void allocateNegativeAmountKeepsSign() {
        List<Money> parts = Money.ofExact("INR", "-0.05").allocate(List.of(BigDecimal.ONE, BigDecimal.ONE));
        assertEquals(Money.ofExact("INR", "-0.05"), parts.get(0).add(parts.get(1)));
        assertTrue(parts.stream().noneMatch(m -> m.signum() > 0));
    }
    @Test void allocateAlwaysSumsToTotal_randomised() {
        Random r = new Random(42);
        for (int i = 0; i < 2000; i++) {
            Money total = Money.ofRounded("INR", BigDecimal.valueOf(r.nextInt(1_000_000)).movePointLeft(2), RoundingMode.DOWN);
            int n = 1 + r.nextInt(8);
            List<BigDecimal> w = new java.util.ArrayList<>();
            for (int k = 0; k < n; k++) w.add(BigDecimal.valueOf(1 + r.nextInt(5000)).movePointLeft(2));
            Money sum = Money.zero("INR");
            for (Money m : total.allocate(w)) { assertFalse(m.isNegative()); sum = sum.add(m); }
            assertEquals(total, sum, "weights=" + w);
        }
    }
    @Test void allocateRejectsBadWeights() {
        Money m = Money.ofExact("INR", "10.00");
        assertThrows(IllegalArgumentException.class, () -> m.allocate(List.of()));
        assertThrows(IllegalArgumentException.class, () -> m.allocate(List.of(BigDecimal.ZERO)));
        assertThrows(IllegalArgumentException.class, () -> m.allocate(List.of(BigDecimal.ONE.negate(), BigDecimal.TEN)));
    }
    @Test void quantityHonoursUnitPrecision() {
        assertThrows(ArithmeticException.class, () -> Quantity.of("2.5", PCS));
        assertEquals("2.500 KG", Quantity.of("2.5", KG).toString());
        assertThrows(ArithmeticException.class, () -> Quantity.of("2.5001", KG));
        assertEquals(Quantity.of("3", PCS), Quantity.of("3.0", PCS));
    }
    @Test void quantityRejectsMixedUnitsAndNegativeBalances() {
        assertThrows(IllegalArgumentException.class, () -> Quantity.of("1", PCS).add(Quantity.of("1", KG)));
        assertThrows(IllegalStateException.class, () -> Quantity.of("-1", PCS).requireNonNegative());
        assertEquals(Quantity.of("-1", PCS), Quantity.of("1", PCS).negate());
    }
    @Test void cartonToPiecesIsExact() {
        UnitConverter.Result r = UnitConverter.convert(Quantity.of("3", new UnitSpec("CTN", 0)), PCS, new BigDecimal("24"));
        assertEquals(Quantity.of("72", PCS), r.converted());
        assertTrue(r.isExact());
    }
    @Test void conversionTruncatesAndReportsResidualNeverInventingStock() {
        UnitConverter.Result r = UnitConverter.convert(Quantity.of("3", KG), PCS, new BigDecimal("2.5"));
        assertEquals(Quantity.of("7", PCS), r.converted());
        assertEquals(0, new BigDecimal("0.5").compareTo(r.residual()));
        assertFalse(r.isExact());
    }
}
