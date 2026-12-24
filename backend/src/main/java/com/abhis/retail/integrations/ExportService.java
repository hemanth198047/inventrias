package com.abhis.retail.integrations;

import com.abhis.retail.common.EntityContext;
import com.abhis.retail.common.Errors;
import com.abhis.retail.core.security.AccessPolicy;
import com.abhis.retail.identity.AccessService;
import com.abhis.retail.reports.ReportService;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.util.*;

/** Plain CSV exports for an accountant. These are working data, not a return: nothing is validated against the GST portal or any accounting package. */
@Service
public class ExportService {
    public static final String NOTICE = "Working data for your accountant. Not a GST return, not validated against the GST portal or any accounting software.";
    private final JdbcClient jdbc; private final EntityContext entity; private final AccessService access;
    public ExportService(JdbcClient jdbc, EntityContext entity, AccessService access) { this.jdbc = jdbc; this.entity = entity; this.access = access; }

    private AccessPolicy.Scope scope() { var s = access.policy().scopeFor("export.accounting"); if (s.isEmpty()) throw new AccessDeniedException("missing export.accounting"); return s; }
    private static void checkRange(LocalDate from, LocalDate to) {
        if (from == null || to == null) throw new Errors.Invalid("Give a from and to date.");
        if (from.isAfter(to)) throw new Errors.Invalid("The start date is after the end date.");
        if (from.plusDays(366).isBefore(to)) throw new Errors.Invalid("Choose a range of at most one year.");
    }

    public String journalCsv(LocalDate from, LocalDate to) {
        var sc = scope(); checkRange(from, to);
        var q = jdbc.sql("""
                SELECT je.entry_no, je.entry_date, coalesce(l.code::text,''), je.source_type, coalesce(je.memo,''), a.code, a.name, jl.debit, jl.credit, coalesce(jl.party_type,''), coalesce(jl.party_id::text,'')
                FROM journal_entry je JOIN journal_line jl ON jl.entry_id = je.id JOIN account a ON a.id = jl.account_id LEFT JOIN location l ON l.id = je.location_id
                WHERE je.entity_id = :e AND je.entry_date BETWEEN :f AND :t""" + (sc.allLocations() ? "" : " AND je.location_id IN (:locs)") + " ORDER BY je.entry_date, je.id, jl.line_no")
                .param("e", entity.currentEntityId()).param("f", from).param("t", to);
        if (!sc.allLocations()) q = q.param("locs", sc.locations());
        List<List<String>> t = new ArrayList<>(); t.add(List.of("entry_no", "date", "location", "source", "memo", "account_code", "account_name", "debit", "credit", "party_type", "party_id"));
        t.addAll(q.query((rs, n) -> List.of(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4), rs.getString(5), rs.getString(6), rs.getString(7), rs.getBigDecimal(8).toPlainString(), rs.getBigDecimal(9).toPlainString(), rs.getString(10), rs.getString(11))).list());
        return ReportService.toCsv(t);
    }

    /** One row per invoice line, plus one CN row per line that had returns (cumulative returned values, dated by the latest return). */
    public String gstSalesRegisterCsv(LocalDate from, LocalDate to) {
        var sc = scope(); checkRange(from, to);
        String lf = sc.allLocations() ? "" : " AND s.location_id IN (:locs)";
        var q = jdbc.sql("""
                SELECT 'INV', coalesce(l.gstin, ent.gstin, ''), coalesce(l.state_code::text, ''), l.code::text, s.invoice_no, (s.sold_at AT TIME ZONE 'Asia/Kolkata')::date, coalesce(c.name,''), coalesce(c.gstin,''), CASE WHEN s.intra_state THEN 'INTRA' ELSE 'INTER' END, coalesce(p.hsn_sac,''),
                       sl.gst_rate_pct, sl.taxable, sl.cgst, sl.sgst, sl.igst, sl.cess, sl.line_total
                FROM sale s JOIN location l ON l.id = s.location_id JOIN org_entity ent ON ent.id = s.entity_id JOIN sale_line sl ON sl.sale_id = s.id JOIN product_variant v ON v.id = sl.variant_id JOIN product p ON p.id = v.product_id LEFT JOIN customer c ON c.id = s.customer_id
                WHERE s.entity_id = :e AND (s.sold_at AT TIME ZONE 'Asia/Kolkata')::date BETWEEN :f AND :t""" + lf + """

                UNION ALL
                SELECT 'CN', coalesce(l.gstin, ent.gstin, ''), coalesce(l.state_code::text, ''), l.code::text, (SELECT r.credit_note_no FROM sale_return r WHERE r.sale_id = s.id ORDER BY r.returned_at DESC LIMIT 1), (SELECT (r.returned_at AT TIME ZONE 'Asia/Kolkata')::date FROM sale_return r WHERE r.sale_id = s.id ORDER BY r.returned_at DESC LIMIT 1),
                       coalesce(c.name,''), coalesce(c.gstin,''), CASE WHEN s.intra_state THEN 'INTRA' ELSE 'INTER' END, coalesce(p.hsn_sac,''),
                       sl.gst_rate_pct, -sl.ret_taxable, -sl.ret_cgst, -sl.ret_sgst, -sl.ret_igst, -sl.ret_cess, -sl.ret_total
                FROM sale s JOIN location l ON l.id = s.location_id JOIN org_entity ent ON ent.id = s.entity_id JOIN sale_line sl ON sl.sale_id = s.id JOIN product_variant v ON v.id = sl.variant_id JOIN product p ON p.id = v.product_id LEFT JOIN customer c ON c.id = s.customer_id
                WHERE s.entity_id = :e AND sl.ret_total > 0 AND (SELECT (max(r.returned_at) AT TIME ZONE 'Asia/Kolkata')::date FROM sale_return r WHERE r.sale_id = s.id) BETWEEN :f AND :t""" + lf + " ORDER BY 2, 6, 5, 1")
                .param("e", entity.currentEntityId()).param("f", from).param("t", to);
        if (!sc.allLocations()) q = q.param("locs", sc.locations());
        List<List<String>> t = new ArrayList<>(); t.add(List.of("type", "seller_gstin", "seller_state", "location", "document_no", "date", "customer", "customer_gstin", "supply", "hsn_sac", "gst_rate_pct", "taxable", "cgst", "sgst", "igst", "cess", "total"));
        t.addAll(q.query((rs, n) -> { List<String> row = new ArrayList<>();
            for (int c = 1; c <= 10; c++) row.add(rs.getString(c));
            for (int c = 11; c <= 17; c++) row.add(rs.getBigDecimal(c).toPlainString());
            return row; }).list());
        return ReportService.toCsv(t);
    }
}
