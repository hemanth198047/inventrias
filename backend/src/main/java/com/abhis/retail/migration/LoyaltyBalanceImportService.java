package com.abhis.retail.migration;

import com.abhis.retail.accounting.AccountingService;
import com.abhis.retail.accounting.AccountingService.Entry;
import com.abhis.retail.accounting.AccountingService.Line;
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
import java.util.*;

/**
 * Loads customers' loyalty points and store-credit balances from the previous system. Customers are matched by phone.
 *  - points become one ADJUST row in the append-only loyalty ledger ("Opening points ...");
 *  - store credit is a liability, booked Dr opening-balance equity / Cr store credit on that customer, so it can be spent at the till at once.
 * Checked first, every problem reported with its line, all-or-nothing, dry run by default. Each customer's opening points and opening store credit
 * can each be loaded once.
 */
@Service
public class LoyaltyBalanceImportService {
    public record Report(boolean dryRun, int rows, int valid, int imported, long points, BigDecimal storeCredit, List<RowError> errors, List<String> notes) {}
    static final int MAX_ROWS = 5000;
    static final String POINTS_NOTE = "Opening points carried over from the previous system";
    private final JdbcClient jdbc; private final EntityContext entity; private final AccessService access; private final AccountingService accounting; private final AuditService audit;

    public LoyaltyBalanceImportService(JdbcClient jdbc, EntityContext entity, AccessService access, AccountingService accounting, AuditService audit) {
        this.jdbc = jdbc; this.entity = entity; this.access = access; this.accounting = accounting; this.audit = audit;
    }

    private static String cell(List<String> h, List<String> c, String col) { int i = h.indexOf(col); return i < 0 || i >= c.size() ? "" : c.get(i).trim(); }
    private record Row(UUID customer, int points, BigDecimal credit) {}

    @Transactional
    public Report run(String csv, LocalDate asOf, boolean dryRun) {
        access.requireGlobal("accounting.post"); access.requireGlobal("loyalty.manage");
        if (asOf == null) throw new Errors.Invalid("Give the date these balances are as of.");
        if (asOf.isAfter(LocalDate.now())) throw new Errors.Invalid("The as-of date cannot be in the future.");
        List<List<String>> table;
        try { table = Csv.parse(csv); } catch (IllegalArgumentException ex) { throw new Errors.Invalid("The file could not be read: " + ex.getMessage()); }
        if (table.isEmpty()) throw new Errors.Invalid("The file is empty.");
        if (table.size() - 1 > MAX_ROWS) throw new Errors.Invalid("At most " + MAX_ROWS + " rows can be loaded at once; split the file.");
        List<String> h = table.get(0).stream().map(x -> x.trim().toLowerCase(Locale.ROOT)).toList();
        List<RowError> errors = new ArrayList<>(); List<String> notes = new ArrayList<>();
        if (!h.contains("phone")) errors.add(new RowError(1, "phone", "The file needs a \"phone\" column."));
        if (!h.contains("points") && !h.contains("storecredit")) errors.add(new RowError(1, "points", "The file needs a \"points\" and/or a \"storecredit\" column."));
        for (String x : h) if (!Set.of("phone", "points", "storecredit").contains(x)) notes.add("Column \"" + x + "\" is not used and was ignored.");
        if (!errors.isEmpty()) return new Report(dryRun, table.size() - 1, 0, 0, 0, BigDecimal.ZERO, errors, notes);
        UUID e = entity.currentEntityId();
        List<Row> rows = new ArrayList<>(); Set<String> seen = new HashSet<>(); int bad = 0;
        for (int i = 1; i < table.size(); i++) {
            int line = i + 1, before = errors.size(); List<String> c = table.get(i);
            String phone = cell(h, c, "phone"); UUID cust = null;
            if (phone.isEmpty()) errors.add(new RowError(line, "phone", "Phone is missing."));
            else if (!seen.add(phone)) errors.add(new RowError(line, "phone", phone + " appears more than once in the file."));
            else {
                cust = jdbc.sql("SELECT id FROM customer WHERE entity_id = :e AND phone = :p AND is_active").param("e", e).param("p", phone).query(UUID.class).optional().orElse(null);
                if (cust == null) errors.add(new RowError(line, "phone", "No active customer with phone " + phone + ". Import or add them first."));
            }
            int pts = 0; BigDecimal credit = BigDecimal.ZERO;
            String p = cell(h, c, "points");
            if (!p.isEmpty()) try { pts = Integer.parseInt(p); if (pts < 0) throw new NumberFormatException(); } catch (NumberFormatException ex) { errors.add(new RowError(line, "points", "Points must be a whole number, zero or more.")); }
            String s = cell(h, c, "storecredit");
            if (!s.isEmpty()) try { credit = new BigDecimal(s); if (credit.signum() < 0 || credit.stripTrailingZeros().scale() > 2) throw new NumberFormatException(); } catch (NumberFormatException ex) { errors.add(new RowError(line, "storecredit", "Store credit must be a number, zero or more, with at most 2 decimals.")); }
            if (errors.size() == before && pts == 0 && credit.signum() == 0) errors.add(new RowError(line, "points", "Nothing to load: points and store credit are both empty or zero."));
            if (cust != null && errors.size() == before) {
                if (pts > 0 && jdbc.sql("SELECT EXISTS (SELECT 1 FROM loyalty_ledger WHERE customer_id = :c AND kind = 'ADJUST' AND note = :n)").param("c", cust).param("n", POINTS_NOTE).query(Boolean.class).single())
                    errors.add(new RowError(line, "points", phone + " already has opening points loaded."));
                if (credit.signum() > 0 && jdbc.sql("SELECT EXISTS (SELECT 1 FROM journal_entry WHERE entity_id = :e AND source_type = 'OPENING_STORE_CREDIT' AND source_id = :s)").param("e", e).param("s", cust.toString()).query(Boolean.class).single())
                    errors.add(new RowError(line, "storecredit", phone + " already has opening store credit loaded."));
            }
            if (errors.size() > before) bad++; else rows.add(new Row(cust, pts, credit));
        }
        long totalPts = rows.stream().mapToLong(Row::points).sum();
        BigDecimal totalCredit = rows.stream().map(Row::credit).reduce(BigDecimal.ZERO, BigDecimal::add);
        int valid = table.size() - 1 - bad;
        if (!errors.isEmpty() || dryRun) return new Report(dryRun, table.size() - 1, valid, 0, errors.isEmpty() ? totalPts : 0, errors.isEmpty() ? totalCredit : BigDecimal.ZERO, errors, notes);
        for (Row r : rows) {
            if (r.points() > 0)
                jdbc.sql("INSERT INTO loyalty_ledger(entity_id, customer_id, kind, points, note, created_by) VALUES (:e,:c,'ADJUST',:p,:n,:u)")
                        .param("e", e).param("c", r.customer()).param("p", r.points()).param("n", POINTS_NOTE).param("u", access.currentUserId()).update();
            if (r.credit().signum() > 0)
                accounting.post(new Entry(asOf, null, "OPENING_STORE_CREDIT", r.customer().toString(), "Opening store credit held by customer", List.of(
                        Line.dr(AccountingService.EQUITY, r.credit()), Line.cr(AccountingService.STORE_CREDIT, r.credit()).party("CUSTOMER", r.customer()))));
        }
        audit.record("LOYALTY_BALANCES_IMPORTED", "customer", null, null, Map.of("customers", rows.size(), "points", totalPts, "storeCredit", totalCredit.toPlainString(), "asOf", asOf.toString()));
        return new Report(false, rows.size(), rows.size(), rows.size(), totalPts, totalCredit, List.of(), notes);
    }
}
