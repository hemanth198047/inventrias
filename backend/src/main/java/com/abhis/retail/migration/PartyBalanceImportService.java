package com.abhis.retail.migration;

import com.abhis.retail.accounting.AccountingService;
import com.abhis.retail.accounting.AccountingService.Entry;
import com.abhis.retail.accounting.AccountingService.Line;
import com.abhis.retail.audit.AuditService;
import com.abhis.retail.common.DocumentNumbers;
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
 * Loads what customers owe the shop and what the shop owes suppliers at the day the books start here. Each balance is booked against opening-balance
 * equity (nothing is invented as income or expense):
 *  - a customer balance becomes a receivable on that customer, so credit-limit checks and "take payment" work from day one;
 *  - a supplier balance becomes an open bill numbered OPENING-&lt;code&gt;, so payments can be allocated to it like any bill. It carries no GST: input tax on
 *    those old purchases belongs to the past period.
 * Same contract as the other imports: checked first, every problem reported with its line, all-or-nothing, dry run by default. A party can have its
 * opening balance loaded once; a wrong one is corrected by cancelling the bill (suppliers) or a manual journal (customers).
 */
@Service
public class PartyBalanceImportService {
    public record Report(boolean dryRun, int rows, int valid, int imported, BigDecimal total, List<RowError> errors, List<String> notes) {}
    static final int MAX_ROWS = 5000;
    private final JdbcClient jdbc; private final EntityContext entity; private final AccessService access; private final AccountingService accounting;
    private final AuditService audit; private final DocumentNumbers numbers;

    public PartyBalanceImportService(JdbcClient jdbc, EntityContext entity, AccessService access, AccountingService accounting, AuditService audit, DocumentNumbers numbers) {
        this.jdbc = jdbc; this.entity = entity; this.access = access; this.accounting = accounting; this.audit = audit; this.numbers = numbers;
    }

    private static String cell(List<String> h, List<String> c, String col) { int i = h.indexOf(col); return i < 0 || i >= c.size() ? "" : c.get(i).trim(); }
    private record Row(int line, UUID partyId, String code, BigDecimal amount, LocalDate due, int terms) {}

    @Transactional
    public Report run(String kind, String csv, LocalDate asOf, boolean dryRun) {
        boolean cust = switch (kind) { case "customers" -> true; case "suppliers" -> false; default -> throw new Errors.Invalid("Choose customers or suppliers."); };
        access.requireGlobal("accounting.post");
        if (asOf == null) throw new Errors.Invalid("Give the date these balances are as of.");
        if (asOf.isAfter(LocalDate.now())) throw new Errors.Invalid("The as-of date cannot be in the future.");
        List<List<String>> table;
        try { table = Csv.parse(csv); } catch (IllegalArgumentException e) { throw new Errors.Invalid("The file could not be read: " + e.getMessage()); }
        if (table.isEmpty()) throw new Errors.Invalid("The file is empty.");
        if (table.size() - 1 > MAX_ROWS) throw new Errors.Invalid("At most " + MAX_ROWS + " rows can be loaded at once; split the file.");
        List<String> header = table.get(0).stream().map(h -> h.trim().toLowerCase(Locale.ROOT)).toList();
        String idCol = cust ? "phone" : "code";
        List<RowError> errors = new ArrayList<>(); List<String> notes = new ArrayList<>();
        for (String need : List.of(idCol, "balance")) if (!header.contains(need)) errors.add(new RowError(1, need, "The file needs a \"" + need + "\" column."));
        if (!errors.isEmpty()) return new Report(dryRun, table.size() - 1, 0, 0, BigDecimal.ZERO, errors, notes);
        UUID e = entity.currentEntityId();
        List<Row> rows = new ArrayList<>(); Set<String> seen = new HashSet<>(); Set<Integer> bad = new HashSet<>();
        for (int i = 1; i < table.size(); i++) {
            int line = i + 1, before = errors.size(); List<String> c = table.get(i);
            String id = cell(header, c, idCol);
            UUID party = null; int terms = 0;
            if (id.isEmpty()) errors.add(new RowError(line, idCol, (cust ? "Phone" : "Code") + " is missing."));
            else if (!seen.add(id.toUpperCase(Locale.ROOT))) errors.add(new RowError(line, idCol, id + " appears more than once in the file."));
            else if (cust) party = jdbc.sql("SELECT id FROM customer WHERE entity_id = :e AND phone = :p AND is_active").param("e", e).param("p", id).query(UUID.class).optional().orElse(null);
            else {
                var s = jdbc.sql("SELECT id, payment_terms_days FROM supplier WHERE entity_id = :e AND upper(code::text) = upper(:c) AND is_active").param("e", e).param("c", id)
                        .query((rs, n) -> new Object[]{rs.getObject(1, UUID.class), rs.getInt(2)}).optional().orElse(null);
                if (s != null) { party = (UUID) s[0]; terms = (Integer) s[1]; }
            }
            if (!id.isEmpty() && party == null && errors.size() == before) errors.add(new RowError(line, idCol, "No active " + (cust ? "customer with phone " : "supplier with code ") + id + ". Import or add them first."));
            BigDecimal amt = null;
            try { amt = new BigDecimal(cell(header, c, "balance")); if (amt.signum() <= 0 || amt.stripTrailingZeros().scale() > 2) { errors.add(new RowError(line, "balance", "Balance must be more than zero with at most 2 decimals. Leave out parties that owe nothing.")); amt = null; } }
            catch (NumberFormatException ex) { errors.add(new RowError(line, "balance", "Balance must be a number.")); }
            LocalDate due = null; String d = cell(header, c, "duedate");
            if (!cust && !d.isEmpty()) try { due = LocalDate.parse(d); if (due.isBefore(asOf)) { errors.add(new RowError(line, "duedate", "The due date cannot be before the as-of date.")); due = null; } } catch (DateTimeParseException ex) { errors.add(new RowError(line, "duedate", "Use the date format YYYY-MM-DD.")); }
            if (party != null) {
                boolean done = cust
                    ? jdbc.sql("SELECT EXISTS (SELECT 1 FROM journal_entry WHERE entity_id = :e AND source_type = 'OPENING_BALANCE' AND source_id = :s)").param("e", e).param("s", party.toString()).query(Boolean.class).single()
                    : jdbc.sql("SELECT EXISTS (SELECT 1 FROM supplier_bill WHERE supplier_id = :s AND supplier_bill_no = :n)").param("s", party).param("n", "OPENING-" + id.toUpperCase(Locale.ROOT)).query(Boolean.class).single();
                if (done) errors.add(new RowError(line, idCol, id + " already has an opening balance loaded."));
            }
            if (errors.size() > before) bad.add(line); else rows.add(new Row(line, party, id.toUpperCase(Locale.ROOT), amt, due, terms));
        }
        BigDecimal total = rows.stream().map(Row::amount).reduce(BigDecimal.ZERO, BigDecimal::add);
        int valid = Math.max(table.size() - 1 - bad.size(), 0);
        if (!errors.isEmpty() || dryRun) return new Report(dryRun, table.size() - 1, valid, 0, errors.isEmpty() ? total : BigDecimal.ZERO, errors, notes);
        for (Row r : rows) {
            if (cust) {
                accounting.post(new Entry(asOf, null, "OPENING_BALANCE", r.partyId().toString(), "Opening balance owed by customer", List.of(
                        Line.dr(AccountingService.RECEIVABLE, r.amount()).party("CUSTOMER", r.partyId()), Line.cr(AccountingService.EQUITY, r.amount()))));
            } else {
                UUID bill = jdbc.sql("""
                        INSERT INTO supplier_bill(entity_id, supplier_id, bill_number, supplier_bill_no, bill_date, due_date, match_status, taxable, tax_total, total, notes, created_by)
                        VALUES (:e,:s,:no,:sn,:bd,:dd,'UNMATCHED',:a,0,:a,'Opening balance carried over from the previous system',:u) RETURNING id""")
                        .param("e", e).param("s", r.partyId()).param("no", numbers.next(e, "BILL", asOf)).param("sn", "OPENING-" + r.code()).param("bd", asOf)
                        .param("dd", r.due() != null ? r.due() : asOf.plusDays(r.terms())).param("a", r.amount()).param("u", access.currentUserId()).query(UUID.class).single();
                accounting.post(new Entry(asOf, null, "BILL", bill.toString(), "Opening balance owed to supplier " + r.code(), List.of(
                        Line.dr(AccountingService.EQUITY, r.amount()), Line.cr(AccountingService.PAYABLE, r.amount()).party("SUPPLIER", r.partyId()))));
            }
        }
        audit.record("PARTY_BALANCES_IMPORTED", cust ? "customer" : "supplier", null, null, Map.of("parties", rows.size(), "total", total.toPlainString(), "asOf", asOf.toString()));
        return new Report(false, rows.size(), rows.size(), rows.size(), total, List.of(), notes);
    }
}
