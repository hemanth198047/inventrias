package com.abhis.retail.labels;

import com.abhis.retail.common.EntityContext;
import com.abhis.retail.common.Errors;
import com.abhis.retail.identity.AccessService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.*;

/**
 * Label data and ZPL for a 50x25 mm label at 203 dpi. The barcode printed is the item's primary barcode; items without one fall back to the SKU as Code 128.
 * No identifier is invented here: internal barcodes come from the catalogue's generator.
 */
@Service
public class LabelService {
    public record ItemIn(@NotNull UUID variantId, UUID batchId, @Min(1) @Max(500) int copies) {}
    public record RenderIn(@NotNull UUID locationId, @NotEmpty @Size(max = 200) @Valid List<ItemIn> items) {}
    public record Label(UUID variantId, String sku, String name, String barcode, String symbology, BigDecimal mrp, BigDecimal price, String batchNo, LocalDate expiry, int copies) {}
    public record RenderOut(List<Label> labels, String zpl, int totalLabels) {}

    private final JdbcClient jdbc; private final EntityContext entity; private final AccessService access;
    public LabelService(JdbcClient jdbc, EntityContext entity, AccessService access) { this.jdbc = jdbc; this.entity = entity; this.access = access; }

    public RenderOut render(RenderIn in) {
        access.requireAt("label.print", in.locationId());
        UUID e = entity.currentEntityId();
        List<Label> labels = new ArrayList<>(); StringBuilder zpl = new StringBuilder(); int total = 0;
        for (ItemIn it : in.items()) {
            var v = jdbc.sql("""
                    SELECT v.sku::text, p.name, v.standard_mrp, v.standard_selling_price,
                           (SELECT code FROM barcode b WHERE b.variant_id = v.id ORDER BY is_primary DESC, created_at LIMIT 1),
                           (SELECT symbology FROM barcode b WHERE b.variant_id = v.id ORDER BY is_primary DESC, created_at LIMIT 1)
                    FROM product_variant v JOIN product p ON p.id = v.product_id WHERE v.id = :v AND v.entity_id = :e""").param("v", it.variantId()).param("e", e)
                    .query((rs, n) -> new Object[]{rs.getString(1), rs.getString(2), rs.getBigDecimal(3), rs.getBigDecimal(4), rs.getString(5), rs.getString(6)}).optional().orElseThrow(() -> new Errors.NotFound("Item not found."));
            BigDecimal mrp = (BigDecimal) v[2]; String batchNo = null; LocalDate expiry = null;
            if (it.batchId() != null) {
                var b = jdbc.sql("SELECT batch_no, expiry_date, mrp FROM batch WHERE id = :b AND variant_id = :v").param("b", it.batchId()).param("v", it.variantId())
                        .query((rs, n) -> new Object[]{rs.getString(1), rs.getObject(2, LocalDate.class), rs.getBigDecimal(3)}).optional().orElseThrow(() -> new Errors.Invalid("That batch does not belong to the item."));
                batchNo = (String) b[0]; expiry = (LocalDate) b[1]; if (b[2] != null) mrp = (BigDecimal) b[2];
            }
            BigDecimal price = (BigDecimal) v[3];
            String code = v[4] != null ? (String) v[4] : (String) v[0];
            String sym = v[4] != null ? (String) v[5] : "CODE128";
            labels.add(new Label(it.variantId(), (String) v[0], (String) v[1], code, sym, mrp, price, batchNo, expiry, it.copies()));
            zpl.append("^XA^CI28^PW400^LL200\n")
               .append("^FO10,8^A0N,24,24^FB380,1,0,L^FD").append(z(trunc((String) v[1], 30))).append("^FS\n")
               .append("^FO10,38^BY2^BCN,60,N,N,N^FD").append(z(code)).append("^FS\n")
               .append("^FO10,108^A0N,20,20^FD").append(z(code)).append("^FS\n")
               .append("^FO10,134^A0N,26,26^FD").append(mrp == null ? "" : "MRP Rs " + mrp.toPlainString()).append("^FS\n");
            if (price != null && (mrp == null || price.compareTo(mrp) != 0)) zpl.append("^FO200,134^A0N,26,26^FDOur Rs ").append(price.toPlainString()).append("^FS\n");
            if (batchNo != null || expiry != null) zpl.append("^FO10,166^A0N,20,20^FD").append(batchNo == null ? "" : "B:" + z(batchNo)).append(expiry == null ? "" : " EXP " + expiry).append("^FS\n");
            zpl.append("^PQ").append(it.copies()).append("^XZ\n");
            total += it.copies();
        }
        return new RenderOut(labels, zpl.toString(), total);
    }

    private static String trunc(String s, int n) { return s.length() <= n ? s : s.substring(0, n); }
    /** ZPL treats ^ and ~ as command starters; strip them (and control characters) from any data we embed. */
    static String z(String s) { return s == null ? "" : s.replaceAll("[\\^~\\p{Cntrl}]", " "); }
}
