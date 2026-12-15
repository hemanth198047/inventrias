package com.abhis.retail.core.tax;

import com.abhis.retail.core.money.Money;
import java.math.BigDecimal;
import java.math.RoundingMode;

/**
 * Line-level GST arithmetic. Rates are INPUTS (versioned rows in tax_rule), never constants.
 * Inclusive: taxable = round(gross/(1+rate)); tax = gross - taxable so the customer pays exactly the shown price.
 * Exclusive: each component rounded HALF_UP. Intra-state: CGST = round-half-up(GST/2), SGST takes the remainder.
 * Arithmetic only; makes no claim that a rate is legally right for a product.
 */
public final class GstCalculator {
    private static final RoundingMode MODE = RoundingMode.HALF_UP;
    private static final BigDecimal HUNDRED = new BigDecimal("100");
    private static final BigDecimal TWO = new BigDecimal("2");
    private GstCalculator() {}

    public static TaxBreakdown compute(Money amount, BigDecimal gstRatePct, BigDecimal cessPct, boolean intraState, boolean inclusive) {
        if (gstRatePct.signum() < 0 || cessPct.signum() < 0) throw new IllegalArgumentException("negative rate");
        String cur = amount.currencyCode();
        Money taxable, cess, gst, total;
        if (inclusive) {
            BigDecimal divisor = BigDecimal.ONE.add(gstRatePct.add(cessPct).divide(HUNDRED));
            taxable = Money.ofRounded(cur, amount.amount().divide(divisor, 10, RoundingMode.HALF_EVEN), MODE);
            Money totalTax = amount.subtract(taxable);
            cess = taxable.multiply(cessPct.divide(HUNDRED), MODE);
            if (cess.compareTo(totalTax) > 0) cess = totalTax;
            gst = totalTax.subtract(cess);
            total = amount;
        } else {
            taxable = amount;
            gst = taxable.multiply(gstRatePct.divide(HUNDRED), MODE);
            cess = taxable.multiply(cessPct.divide(HUNDRED), MODE);
            total = taxable.add(gst).add(cess);
        }
        Money zero = Money.zero(cur);
        if (intraState) {
            Money cgst = Money.ofRounded(cur, gst.amount().divide(TWO), MODE);
            return new TaxBreakdown(taxable, cgst, gst.subtract(cgst), zero, cess, total);
        }
        return new TaxBreakdown(taxable, zero, zero, gst, cess, total);
    }
}
