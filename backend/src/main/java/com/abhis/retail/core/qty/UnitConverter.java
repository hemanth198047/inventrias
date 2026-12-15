package com.abhis.retail.core.qty;

import java.math.BigDecimal;
import java.math.RoundingMode;

/**
 * Pure unit conversion (carton to pieces). NOT repacking: conversion never consumes or creates stock;
 * repacking is a stock-consuming transaction with yield, wastage and cost (docs/INVENTORY_RULES.md).
 */
public final class UnitConverter {
    private UnitConverter() {}
    public record Result(Quantity converted, BigDecimal residual) { public boolean isExact() { return residual.signum() == 0; } }

    /** factor = target units per one source unit. Truncates toward zero so stock is never invented. */
    public static Result convert(Quantity source, UnitSpec target, BigDecimal factor) {
        if (factor.signum() <= 0) throw new IllegalArgumentException("factor must be positive");
        BigDecimal exact = source.value().multiply(factor);
        BigDecimal truncated = exact.setScale(target.scale(), RoundingMode.DOWN);
        return new Result(Quantity.of(truncated, target), exact.subtract(truncated).stripTrailingZeros());
    }
}
