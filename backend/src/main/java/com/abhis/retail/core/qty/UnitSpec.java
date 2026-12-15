package com.abhis.retail.core.qty;

/** A unit of measure and how many decimal places a quantity in that unit may carry. */
public record UnitSpec(String code, int scale) {
    public UnitSpec {
        if (code == null || code.isBlank()) throw new IllegalArgumentException("unit code required");
        if (scale < 0 || scale > 6) throw new IllegalArgumentException("scale must be 0..6");
    }
}
