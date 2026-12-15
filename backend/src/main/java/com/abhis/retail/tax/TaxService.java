package com.abhis.retail.tax;

import com.abhis.retail.common.Errors;
import com.abhis.retail.core.money.Money;
import com.abhis.retail.core.tax.GstCalculator;
import com.abhis.retail.core.tax.PlaceOfSupply;
import com.abhis.retail.core.tax.TaxBreakdown;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.UUID;

/** Resolves the versioned tax rule effective on a date. Refuses to guess: an item without a class or rule cannot be taxed silently. */
@Service
public class TaxService {
    public record Rate(UUID taxClassId, BigDecimal gstPct, BigDecimal cessPct, String source) {}
    private final JdbcClient jdbc;
    public TaxService(JdbcClient jdbc) { this.jdbc = jdbc; }

    public Rate rateForVariant(UUID variantId, LocalDate on) {
        var r = jdbc.sql("""
                SELECT v.sku::text, p.tax_class_id, r.gst_rate_pct, r.cess_rate_pct, r.source_reference
                FROM product_variant v JOIN product p ON p.id = v.product_id
                LEFT JOIN tax_rule r ON r.tax_class_id = p.tax_class_id AND :d >= r.valid_from AND (r.valid_to IS NULL OR :d <= r.valid_to)
                WHERE v.id = :v""").param("v", variantId).param("d", on)
                .query((rs, n) -> new Object[]{rs.getString(1), rs.getObject(2, UUID.class), rs.getBigDecimal(3), rs.getBigDecimal(4), rs.getString(5)})
                .optional().orElseThrow(() -> new Errors.NotFound("Item not found."));
        if (r[1] == null) throw new Errors.Invalid("Set a tax class on item " + r[0] + " before using it on a tax document.");
        if (r[2] == null) throw new Errors.Invalid("No tax rule is in force on " + on + " for the tax class of item " + r[0] + ". Add the rule under tax classes first.");
        return new Rate((UUID) r[1], (BigDecimal) r[2], (BigDecimal) r[3], (String) r[4]);
    }

    public TaxBreakdown exclusive(BigDecimal taxable, Rate rate, boolean intra) {
        return GstCalculator.compute(Money.ofExact("INR", taxable), rate.gstPct(), rate.cessPct(), intra, false);
    }

    public boolean intraState(String partyState, String locationState) {
        if (partyState == null || locationState == null) throw new Errors.Invalid("State is missing on the party or the location, so tax type (CGST+SGST or IGST) cannot be decided.");
        return PlaceOfSupply.isIntraState(partyState.trim(), locationState.trim());
    }
}
