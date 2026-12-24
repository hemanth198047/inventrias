package com.abhis.retail.migration;

import com.abhis.retail.audit.AuditService;
import com.abhis.retail.common.EntityContext;
import com.abhis.retail.common.Errors;
import com.abhis.retail.core.util.Csv;
import com.abhis.retail.identity.AccessService;
import com.abhis.retail.migration.ProductImportService.RowError;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.*;

/**
 * Keeps invoice headers from the previous system for look-up and year-on-year totals. This is an archive, not accounting: nothing here touches stock,
 * the journal, tills, the GST register or returns, because those periods were already recorded in the old system (balances and stock carry over through
 * their own imports). Same contract as the other imports: checked first, all-or-nothing, dry run by default, each invoice number loaded once.
 */
@Service
public class SalesHistoryImportService {
    public record Report(boolean dryRun, int rows, int valid, int imported, BigDecimal total, List<RowError> errors, List<String> notes) {}
    public record HistoricSale(UUID id, String invoiceNo, LocalDate soldOn, String customerName, String customerPhone, BigDecimal taxable, BigDecimal tax, BigDecimal total, String paymentMethod, String location) {}
    public record Month(String month, long invoices, BigDecimal total) {}
    static final int MAX_ROWS = 5000;
    private static final Set<String> COLS = Set.of("invoiceno", "date", "total", "taxable", "tax", "customername", "customerphone", "paymentmethod", "location");
    private static final Set<String> METHODS = Set.of("CASH", "UPI", "CARD", "CREDIT", "OTHER");

    private final JdbcClient jdbc; private final EntityContext entity; private final AccessService access; private final AuditService audit;
    public SalesHistoryImportService(JdbcClient jdbc, EntityContext entity, AccessService access, AuditService audit) { this.jdbc = jdbc; this.entity = entity; this.access = access; this.audit = audit; }

    private static String cell(List<String> h, List<String> c, String col) { int i = h.indexOf(col); return i < 0 || i >= c.size() ? "" : c.get(i).trim(); }
    private static BigDecimal money(String s) { BigDecimal v = new BigDecimal(s); if (v.signum() < 0 || v.stripTrailingZeros().scale() > 2) throw new NumberFormatException(); return v; }

    @Transactional
    public Report run(String csv, boolean dryRun) {
        access.requireGlobal("accounting.post");
        List<List<String>> table;
        try { table = Csv.parse(csv); } catch (IllegalArgumentException e) { throw new Errors.Invalid("The file could not be read: " + e.getMessage()); }
        if (table.isEmpty()) throw new Errors.Invalid("The file is empty.");
        if (table.size() - 1 > MAX_ROWS) throw new Errors.Invalid("At most " + MAX_ROWS + " rows can be loaded at once; split the file.");
        List<String> h = table.get(0).stream().map(x -> x.trim().toLowerCase(Locale.ROOT)).toList();
        List<RowError> errors = new ArrayList<>(); List<String> notes = new ArrayList<>();
        for (String x : h) if (!COLS.contains(x)) notes.add("Column \"" + x + "\" is not used and was ignored.");
        for (String need : List.of("invoiceno", "date", "total")) if (!h.contains(need)) errors.add(new RowError(1, need, "The file needs a \"" + need + "\" column."));
        if (!errors.isEmpty()) return new Report(dryRun, table.size() - 1, 0, 0, BigDecimal.ZERO, errors, notes);
        UUID e = entity.currentEntityId();
        record Row(String no, LocalDate on, BigDecimal total, BigDecimal taxable, BigDecimal tax, String name, String phone, String method, UUID loc) {}
        List<Row> rows = new ArrayList<>(); Set<String> seen = new HashSet<>(); Set<Integer> bad = new HashSet<>();
        for (int i = 1; i < table.size(); i++) {
            int line = i + 1, before = errors.size(); List<String> c = table.get(i);
            String no = cell(h, c, "invoiceno");
            if (no.isEmpty()) errors.add(new RowError(line, "invoiceno", "Invoice number is missing."));
            else if (no.length() > 40) errors.add(new RowError(line, "invoiceno", "Invoice number is longer than 40 characters."));
            else if (!seen.add(no.toUpperCase(Locale.ROOT))) errors.add(new RowError(line, "invoiceno", "Invoice " + no + " appears more than once in the file."));
            else if (jdbc.sql("SELECT EXISTS (SELECT 1 FROM historic_sale WHERE entity_id = :e AND upper(invoice_no) = upper(:n))").param("e", e).param("n", no).query(Boolean.class).single())
                errors.add(new RowError(line, "invoiceno", "Invoice " + no + " was already loaded."));
            LocalDate on = null;
            try { on = LocalDate.parse(cell(h, c, "date")); if (on.isAfter(LocalDate.now())) { errors.add(new RowError(line, "date", "The date is in the future.")); on = null; } }
            catch (DateTimeParseException ex) { errors.add(new RowError(line, "date", "Use the date format YYYY-MM-DD, for example 2026-03-31.")); }
            BigDecimal total = null, taxable = null, tax = null;
            try { total = money(cell(h, c, "total")); } catch (NumberFormatException ex) { errors.add(new RowError(line, "total", "Total must be a number, zero or more, with at most 2 decimals.")); }
            try { if (!cell(h, c, "taxable").isEmpty()) taxable = money(cell(h, c, "taxable")); } catch (NumberFormatException ex) { errors.add(new RowError(line, "taxable", "Taxable value must be a number with at most 2 decimals.")); }
            try { if (!cell(h, c, "tax").isEmpty()) tax = money(cell(h, c, "tax")); } catch (NumberFormatException ex) { errors.add(new RowError(line, "tax", "Tax must be a number with at most 2 decimals.")); }
            if (total != null && taxable != null && tax != null && total.compareTo(taxable.add(tax)) != 0) errors.add(new RowError(line, "total", "Total must equal taxable value plus tax."));
            String method = cell(h, c, "paymentmethod").toUpperCase(Locale.ROOT);
            if (!method.isEmpty() && !METHODS.contains(method)) errors.add(new RowError(line, "paymentmethod", "Payment method must be one of CASH, UPI, CARD, CREDIT, OTHER."));
            String phone = cell(h, c, "customerphone");
            if (!phone.isEmpty() && !phone.matches("^[0-9+][0-9 -]{5,18}$")) errors.add(new RowError(line, "customerphone", "Phone must be 6 to 19 characters: digits, spaces or dashes, optionally starting with +."));
            UUID loc = null; String lc = cell(h, c, "location");
            if (!lc.isEmpty()) { loc = jdbc.sql("SELECT id FROM location WHERE entity_id = :e AND upper(code::text) = upper(:c)").param("e", e).param("c", lc).query(UUID.class).optional().orElse(null); if (loc == null) errors.add(new RowError(line, "location", "No location with code " + lc + ".")); }
            if (errors.size() > before) bad.add(line); else rows.add(new Row(no, on, total, taxable, tax, nul(cell(h, c, "customername")), nul(phone), nul(method), loc));
        }
        BigDecimal total = rows.stream().map(Row::total).reduce(BigDecimal.ZERO, BigDecimal::add);
        int valid = Math.max(table.size() - 1 - bad.size(), 0);
        if (!errors.isEmpty() || dryRun) return new Report(dryRun, table.size() - 1, valid, 0, errors.isEmpty() ? total : BigDecimal.ZERO, errors, notes);
        UUID importId = UUID.randomUUID();
        for (Row r : rows) jdbc.sql("""
                INSERT INTO historic_sale(entity_id, import_id, location_id, invoice_no, sold_on, customer_name, customer_phone, taxable, tax, total, payment_method, imported_by)
                VALUES (:e,:i,:l,:n,:d,:cn,:cp,:tx,:t,:tot,:pm,:u)""")
                .param("e", e).param("i", importId).param("l", r.loc()).param("n", r.no()).param("d", r.on()).param("cn", r.name()).param("cp", r.phone()).param("tx", r.taxable()).param("t", r.tax())
                .param("tot", r.total()).param("pm", r.method()).param("u", access.currentUserId()).update();
        audit.record("SALES_HISTORY_IMPORTED", "historic_sale", importId.toString(), null, Map.of("invoices", rows.size(), "total", total.toPlainString()));
        return new Report(false, rows.size(), rows.size(), rows.size(), total, List.of(), notes);
    }
    private static String nul(String s) { return s.isEmpty() ? null : s; }

    public List<HistoricSale> search(String q, LocalDate from, LocalDate to, int limit, int offset) {
        access.requireGlobal("accounting.read");
        String like = q == null || q.isBlank() ? null : "%" + q.trim().toLowerCase(Locale.ROOT) + "%";
        return jdbc.sql("""
                SELECT h.id, h.invoice_no, h.sold_on, h.customer_name, h.customer_phone, h.taxable, h.tax, h.total, h.payment_method, l.code::text
                FROM historic_sale h LEFT JOIN location l ON l.id = h.location_id
                WHERE h.entity_id = :e AND (:from IS NULL OR h.sold_on >= :from) AND (:to IS NULL OR h.sold_on <= :to)
                  AND (:q IS NULL OR lower(h.invoice_no) LIKE :q OR lower(coalesce(h.customer_name,'')) LIKE :q OR coalesce(h.customer_phone,'') LIKE :q)
                ORDER BY h.sold_on DESC, h.invoice_no LIMIT :lim OFFSET :off""")
                .param("e", entity.currentEntityId()).param("from", from, java.sql.Types.DATE).param("to", to, java.sql.Types.DATE).param("q", like, java.sql.Types.VARCHAR)
                .param("lim", Math.min(Math.max(limit, 1), 200)).param("off", Math.max(offset, 0))
                .query((rs, n) -> new HistoricSale(rs.getObject(1, UUID.class), rs.getString(2), rs.getObject(3, LocalDate.class), rs.getString(4), rs.getString(5), rs.getBigDecimal(6), rs.getBigDecimal(7), rs.getBigDecimal(8), rs.getString(9), rs.getString(10))).list();
    }

    public List<Month> monthly() {
        access.requireGlobal("accounting.read");
        return jdbc.sql("SELECT to_char(sold_on, 'YYYY-MM'), count(*), sum(total) FROM historic_sale WHERE entity_id = :e GROUP BY 1 ORDER BY 1 DESC")
                .param("e", entity.currentEntityId()).query((rs, n) -> new Month(rs.getString(1), rs.getLong(2), rs.getBigDecimal(3))).list();
    }
}
