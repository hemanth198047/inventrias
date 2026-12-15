package com.abhis.retail.core.tax;

import com.abhis.retail.core.money.Money;

/** GST result for one line. Invariant: taxable + cgst + sgst + igst + cess == total. */
public record TaxBreakdown(Money taxable, Money cgst, Money sgst, Money igst, Money cess, Money total) {
    public Money totalTax() { return cgst.add(sgst).add(igst).add(cess); }
}
