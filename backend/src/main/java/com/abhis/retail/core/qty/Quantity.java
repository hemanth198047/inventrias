package com.abhis.retail.core.qty;

import java.math.BigDecimal;

/** A quantity in a specific unit; the value must fit the unit's precision. Negatives allowed for signed deltas. */
public final class Quantity {
    private final BigDecimal value;
    private final UnitSpec unit;
    private Quantity(BigDecimal value, UnitSpec unit) { this.value = value; this.unit = unit; }

    public static Quantity of(BigDecimal value, UnitSpec unit) {
        int effectiveScale = Math.max(value.stripTrailingZeros().scale(), 0);
        if (effectiveScale > unit.scale()) {
            throw new ArithmeticException("Quantity " + value.toPlainString() + " exceeds " + unit.scale()
                    + " decimal place(s) allowed for unit " + unit.code());
        }
        return new Quantity(value.setScale(unit.scale()), unit);
    }
    public static Quantity of(String value, UnitSpec unit) { return of(new BigDecimal(value), unit); }

    public BigDecimal value() { return value; }
    public UnitSpec unit() { return unit; }
    public boolean isZero() { return value.signum() == 0; }
    public int signum() { return value.signum(); }
    public Quantity requireNonNegative() {
        if (value.signum() < 0) throw new IllegalStateException("Quantity must not be negative: " + this);
        return this;
    }
    public Quantity add(Quantity o) { requireSameUnit(o); return new Quantity(value.add(o.value), unit); }
    public Quantity subtract(Quantity o) { requireSameUnit(o); return new Quantity(value.subtract(o.value), unit); }
    public Quantity negate() { return new Quantity(value.negate(), unit); }
    private void requireSameUnit(Quantity o) {
        if (!unit.equals(o.unit)) throw new IllegalArgumentException("Unit mismatch: " + unit.code() + " vs " + o.unit.code());
    }
    @Override public boolean equals(Object o) { return o instanceof Quantity q && unit.equals(q.unit) && value.compareTo(q.value) == 0; }
    @Override public int hashCode() { return java.util.Objects.hash(unit, value.stripTrailingZeros()); }
    @Override public String toString() { return value.toPlainString() + " " + unit.code(); }
}
