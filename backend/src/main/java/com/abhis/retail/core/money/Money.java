package com.abhis.retail.core.money;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Currency;
import java.util.List;
import java.util.Objects;

/**
 * Immutable monetary amount held at the currency's standard scale (INR = 2).
 * No floating point; rounding is always explicit; add/subtract are exact.
 */
public final class Money implements Comparable<Money> {
    private final Currency currency;
    private final BigDecimal amount;

    private Money(Currency currency, BigDecimal amount) { this.currency = currency; this.amount = amount; }

    public static Money zero(String currencyCode) {
        Currency c = Currency.getInstance(currencyCode);
        return new Money(c, BigDecimal.ZERO.setScale(c.getDefaultFractionDigits()));
    }

    /** Accepts only values exactly representable at the currency scale. */
    public static Money ofExact(String currencyCode, BigDecimal value) {
        Currency c = Currency.getInstance(currencyCode);
        Objects.requireNonNull(value, "value");
        try {
            return new Money(c, value.setScale(c.getDefaultFractionDigits()));
        } catch (ArithmeticException e) {
            throw new ArithmeticException("Value " + value.toPlainString() + " has more precision than "
                    + currencyCode + " allows; round explicitly with ofRounded()");
        }
    }
    public static Money ofExact(String currencyCode, String value) { return ofExact(currencyCode, new BigDecimal(value)); }

    public static Money ofRounded(String currencyCode, BigDecimal value, RoundingMode mode) {
        Currency c = Currency.getInstance(currencyCode);
        Objects.requireNonNull(mode, "rounding mode must be explicit");
        return new Money(c, value.setScale(c.getDefaultFractionDigits(), mode));
    }

    public String currencyCode() { return currency.getCurrencyCode(); }
    public BigDecimal amount() { return amount; }
    public boolean isZero() { return amount.signum() == 0; }
    public boolean isNegative() { return amount.signum() < 0; }
    public int signum() { return amount.signum(); }

    public Money add(Money o) { requireSame(o); return new Money(currency, amount.add(o.amount)); }
    public Money subtract(Money o) { requireSame(o); return new Money(currency, amount.subtract(o.amount)); }
    public Money negate() { return new Money(currency, amount.negate()); }

    public Money multiply(BigDecimal factor, RoundingMode mode) {
        Objects.requireNonNull(mode, "rounding mode must be explicit");
        return new Money(currency, amount.multiply(factor).setScale(currency.getDefaultFractionDigits(), mode));
    }

    /** Largest-remainder split; parts always sum exactly to this amount. Ties go to the earliest index. */
    public List<Money> allocate(List<BigDecimal> weights) {
        if (weights.isEmpty()) throw new IllegalArgumentException("weights must not be empty");
        BigDecimal sum = BigDecimal.ZERO;
        for (BigDecimal w : weights) {
            if (w.signum() < 0) throw new IllegalArgumentException("negative weight");
            sum = sum.add(w);
        }
        if (sum.signum() == 0) throw new IllegalArgumentException("weights sum to zero");
        int scale = currency.getDefaultFractionDigits();
        BigInteger totalMinor = amount.movePointRight(scale).toBigIntegerExact().abs();
        int sign = amount.signum() < 0 ? -1 : 1;
        BigInteger[] floors = new BigInteger[weights.size()];
        BigDecimal[] fractions = new BigDecimal[weights.size()];
        BigInteger allocated = BigInteger.ZERO;
        for (int i = 0; i < weights.size(); i++) {
            BigDecimal exact = new BigDecimal(totalMinor).multiply(weights.get(i)).divide(sum, 20, RoundingMode.DOWN);
            floors[i] = exact.setScale(0, RoundingMode.DOWN).toBigInteger();
            fractions[i] = exact.subtract(new BigDecimal(floors[i]));
            allocated = allocated.add(floors[i]);
        }
        int remainder = totalMinor.subtract(allocated).intValueExact();
        Integer[] order = new Integer[weights.size()];
        for (int i = 0; i < order.length; i++) order[i] = i;
        java.util.Arrays.sort(order, (a, b) -> { int c = fractions[b].compareTo(fractions[a]); return c != 0 ? c : Integer.compare(a, b); });
        for (int k = 0; k < remainder; k++) floors[order[k]] = floors[order[k]].add(BigInteger.ONE);
        List<Money> out = new ArrayList<>();
        for (BigInteger f : floors) out.add(new Money(currency, new BigDecimal(f.multiply(BigInteger.valueOf(sign))).movePointLeft(scale)));
        return out;
    }

    private void requireSame(Money o) {
        if (!currency.equals(o.currency)) throw new IllegalArgumentException("Currency mismatch: " + currency + " vs " + o.currency);
    }
    @Override public int compareTo(Money o) { requireSame(o); return amount.compareTo(o.amount); }
    @Override public boolean equals(Object o) { return o instanceof Money m && currency.equals(m.currency) && amount.compareTo(m.amount) == 0; }
    @Override public int hashCode() { return Objects.hash(currency, amount.stripTrailingZeros()); }
    @Override public String toString() { return currency.getCurrencyCode() + " " + amount.toPlainString(); }
}
