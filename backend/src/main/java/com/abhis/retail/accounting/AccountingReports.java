package com.abhis.retail.accounting;

import com.abhis.retail.audit.AuditService;
import com.abhis.retail.common.DocumentNumbers;
import com.abhis.retail.common.EntityContext;
import com.abhis.retail.common.Errors;
import com.abhis.retail.identity.AccessService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.*;

@RestController
@RequestMapping("/api/accounting")
public class AccountingReports {
    public record AccountRow(String code, String name, String type, BigDecimal debit, BigDecimal credit, BigDecimal balance) {}
    public record Pnl(LocalDate from, LocalDate to, List<AccountRow> income, List<AccountRow> expenses, BigDecimal totalIncome, BigDecimal totalExpenses, BigDecimal netProfit) {}
    public record LedgerRow(long entryId, String entryNo, LocalDate date, String memo, String sourceType, String sourceId, BigDecimal debit, BigDecimal credit) {}
    public record PartyRow(UUID partyId, String name, BigDecimal balance) {}
    public record ExpenseIn(@NotNull UUID locationId, @NotNull LocalDate date, @NotBlank @Pattern(regexp = "[0-9]{4}") String accountCode, @NotNull BigDecimal amount,
                            @NotBlank String paidFrom, String payee, @NotBlank @Size(min = 3, max = 300) String description) {}
    public record ManualLine(@NotBlank String accountCode, @NotNull BigDecimal debit, @NotNull BigDecimal credit) {}
    public record ManualIn(@NotNull LocalDate date, UUID locationId, @NotBlank @Size(min = 3, max = 300) String memo, @NotEmpty @Valid List<ManualLine> lines) {}
    public record LockIn(@NotNull LocalDate lockedUntil) {}

    private final JdbcClient jdbc; private final AccessService access; private final EntityContext entity; private final AccountingService accounting; private final AuditService audit;
    public AccountingReports(JdbcClient jdbc, AccessService access, EntityContext entity, AccountingService accounting, AuditService audit) { this.jdbc = jdbc; this.access = access; this.entity = entity; this.accounting = accounting; this.audit = audit; }

    @GetMapping("/trial-balance")
    public List<AccountRow> trialBalance(@RequestParam(required = false) LocalDate asOf, @RequestParam(required = false) UUID locationId) {
        access.requireGlobal("accounting.read");
        return balances(null, asOf == null ? LocalDate.now() : asOf, locationId);
    }

    @GetMapping("/profit-loss")
    public Pnl pnl(@RequestParam LocalDate from, @RequestParam LocalDate to, @RequestParam(required = false) UUID locationId) {
        access.requireGlobal("accounting.read");
        if (to.isBefore(from)) throw new Errors.Invalid("The end date is before the start date.");
        List<AccountRow> rows = balances(from, to, locationId);
        List<AccountRow> inc = rows.stream().filter(r -> r.type().equals("INCOME")).toList(), exp = rows.stream().filter(r -> r.type().equals("EXPENSE")).toList();
        BigDecimal ti = inc.stream().map(AccountRow::balance).reduce(BigDecimal.ZERO, BigDecimal::add), te = exp.stream().map(AccountRow::balance).reduce(BigDecimal.ZERO, BigDecimal::add);
        return new Pnl(from, to, inc, exp, ti, te, ti.subtract(te));
    }

    /** balance is shown on the account's natural side: debit-normal for assets/expenses, credit-normal otherwise. */
    private List<AccountRow> balances(LocalDate from, LocalDate to, UUID loc) {
        return jdbc.sql("""
                SELECT a.code, a.name, a.type, coalesce(sum(l.debit),0) AS d, coalesce(sum(l.credit),0) AS c
                FROM account a LEFT JOIN (SELECT jl.account_id, jl.debit, jl.credit FROM journal_line jl JOIN journal_entry je ON je.id = jl.entry_id
                     WHERE je.entry_date <= :to AND (CAST(:from AS date) IS NULL OR je.entry_date >= :from) AND (CAST(:loc AS uuid) IS NULL OR je.location_id = :loc)) l ON l.account_id = a.id
                WHERE a.entity_id = :e GROUP BY a.code, a.name, a.type ORDER BY a.code""")
                .param("e", entity.currentEntityId()).param("from", from).param("to", to).param("loc", loc)
                .query((rs, n) -> { BigDecimal d = rs.getBigDecimal(4), c = rs.getBigDecimal(5); String t = rs.getString(3);
                    BigDecimal bal = (t.equals("ASSET") || t.equals("EXPENSE")) ? d.subtract(c) : c.subtract(d);
                    return new AccountRow(rs.getString(1), rs.getString(2), t, d, c, bal); }).list().stream().filter(r -> r.debit().signum() != 0 || r.credit().signum() != 0).toList();
    }

    @GetMapping("/ledger/{code}")
    public List<LedgerRow> ledger(@PathVariable String code, @RequestParam LocalDate from, @RequestParam LocalDate to, @RequestParam(defaultValue = "200") int limit) {
        access.requireGlobal("accounting.read");
        return jdbc.sql("""
                SELECT je.id, je.entry_no, je.entry_date, je.memo, je.source_type, je.source_id, jl.debit, jl.credit FROM journal_line jl JOIN journal_entry je ON je.id = jl.entry_id
                JOIN account a ON a.id = jl.account_id WHERE a.entity_id = :e AND a.code = :c AND je.entry_date BETWEEN :f AND :t ORDER BY je.entry_date, je.id LIMIT :lim""")
                .param("e", entity.currentEntityId()).param("c", code).param("f", from).param("t", to).param("lim", Math.max(1, Math.min(limit, 1000)))
                .query((rs, n) -> new LedgerRow(rs.getLong(1), rs.getString(2), rs.getObject(3, LocalDate.class), rs.getString(4), rs.getString(5), rs.getString(6), rs.getBigDecimal(7), rs.getBigDecimal(8))).list();
    }

    @GetMapping("/receivables") public List<PartyRow> receivables() { return party("CUSTOMER", "1100", "customer"); }
    @GetMapping("/payables-ledger") public List<PartyRow> payablesLedger() { return party("SUPPLIER", "2000", "supplier"); }
    private List<PartyRow> party(String type, String acct, String table) {
        access.requireGlobal("accounting.read");
        boolean debitNormal = acct.startsWith("1");
        return jdbc.sql("SELECT p.id, p.name, sum(" + (debitNormal ? "jl.debit - jl.credit" : "jl.credit - jl.debit") + ") AS bal FROM journal_line jl JOIN account a ON a.id = jl.account_id JOIN " + table + " p ON p.id = jl.party_id WHERE jl.party_type = :t AND a.code = :a AND a.entity_id = :e GROUP BY p.id, p.name HAVING sum(jl.debit - jl.credit) <> 0 ORDER BY p.name")
                .param("t", type).param("a", acct).param("e", entity.currentEntityId()).query((rs, n) -> new PartyRow(rs.getObject(1, UUID.class), rs.getString(2), rs.getBigDecimal(3))).list();
    }

    @PostMapping("/expenses") @ResponseStatus(HttpStatus.CREATED) @Transactional
    public Map<String, Object> expense(@Valid @RequestBody ExpenseIn in) {
        access.requireAt("accounting.post", in.locationId());
        if (in.amount().signum() <= 0 || in.amount().stripTrailingZeros().scale() > 2) throw new Errors.Invalid("Amount must be positive with at most 2 decimals.");
        if (!(in.paidFrom().equals("CASH") || in.paidFrom().equals("BANK"))) throw new Errors.Invalid("Paid from must be CASH or BANK.");
        if (in.date().isAfter(LocalDate.now())) throw new Errors.Invalid("Expense date cannot be in the future.");
        var acc = jdbc.sql("SELECT id, type FROM account WHERE entity_id = :e AND code = :c AND is_active").param("e", entity.currentEntityId()).param("c", in.accountCode())
                .query((rs, n) -> new Object[]{rs.getObject(1, UUID.class), rs.getString(2)}).optional().orElseThrow(() -> new Errors.Invalid("Unknown account."));
        if (!acc[1].equals("EXPENSE")) throw new Errors.Invalid("Choose an expense account.");
        long j = accounting.post(new AccountingService.Entry(in.date(), in.locationId(), "EXPENSE", null, in.description().trim(), List.of(
                AccountingService.Line.dr(in.accountCode(), in.amount()), AccountingService.Line.cr(in.paidFrom().equals("CASH") ? AccountingService.CASH : AccountingService.BANK, in.amount()))));
        UUID id = jdbc.sql("INSERT INTO expense(entity_id, location_id, expense_date, account_id, amount, paid_from, payee, description, journal_id, created_by) VALUES (:e,:l,:d,:a,:m,:p,:y,:ds,:j,:u) RETURNING id")
                .param("e", entity.currentEntityId()).param("l", in.locationId()).param("d", in.date()).param("a", acc[0]).param("m", in.amount()).param("p", in.paidFrom()).param("y", in.payee()).param("ds", in.description().trim()).param("j", j).param("u", access.currentUserId()).query(UUID.class).single();
        audit.record("EXPENSE_RECORDED", "expense", id.toString(), in.locationId(), Map.of("amount", in.amount().toPlainString(), "account", in.accountCode()));
        return Map.of("id", id, "journalId", j);
    }

    @PostMapping("/journals") @ResponseStatus(HttpStatus.CREATED) @Transactional
    public Map<String, Object> manual(@Valid @RequestBody ManualIn in) {
        access.requireGlobal("accounting.post");
        for (ManualLine l : in.lines()) if (l.debit().signum() < 0 || l.credit().signum() < 0 || l.debit().stripTrailingZeros().scale() > 2 || l.credit().stripTrailingZeros().scale() > 2) throw new Errors.Invalid("Amounts must be zero or more with at most 2 decimals.");
        BigDecimal d = in.lines().stream().map(ManualLine::debit).reduce(BigDecimal.ZERO, BigDecimal::add), c = in.lines().stream().map(ManualLine::credit).reduce(BigDecimal.ZERO, BigDecimal::add);
        if (d.compareTo(c) != 0) throw new Errors.Invalid("Debits (" + d.toPlainString() + ") and credits (" + c.toPlainString() + ") must be equal.");
        for (ManualLine l : in.lines()) if (l.debit().signum() > 0 && l.credit().signum() > 0) throw new Errors.Invalid("A line is either a debit or a credit.");
        for (ManualLine l : in.lines()) if (jdbc.sql("SELECT count(*) FROM account WHERE entity_id=:e AND code=:c AND is_active").param("e", entity.currentEntityId()).param("c", l.accountCode()).query(Long.class).single() == 0) throw new Errors.Invalid("Unknown account " + l.accountCode() + ".");
        long j = accounting.post(new AccountingService.Entry(in.date(), in.locationId(), "MANUAL", null, in.memo().trim(),
                in.lines().stream().map(l -> new AccountingService.Line(l.accountCode(), l.debit().setScale(2), l.credit().setScale(2), null, null, null)).toList()));
        audit.record("MANUAL_JOURNAL", "journal_entry", Long.toString(j), in.locationId(), Map.of("memo", in.memo().trim()));
        return Map.of("journalId", j);
    }

    @PostMapping("/lock") @Transactional
    public Map<String, Object> lock(@Valid @RequestBody LockIn in) {
        access.requireGlobal("accounting.lock");
        LocalDate cur = jdbc.sql("SELECT books_locked_until FROM org_entity WHERE id = :e").param("e", entity.currentEntityId()).query((rs, n) -> rs.getObject(1, LocalDate.class)).optional().orElse(null);
        if (cur != null && in.lockedUntil().isBefore(cur)) throw new Errors.Conflict("Books are already locked to " + cur + "; locks only move forward.");
        if (in.lockedUntil().isAfter(LocalDate.now())) throw new Errors.Invalid("Cannot lock future dates.");
        jdbc.sql("UPDATE org_entity SET books_locked_until = :d WHERE id = :e").param("d", in.lockedUntil()).param("e", entity.currentEntityId()).update();
        audit.record("BOOKS_LOCKED", "org_entity", entity.currentEntityId().toString(), null, Map.of("until", in.lockedUntil().toString()));
        return Map.of("lockedUntil", in.lockedUntil());
    }
}
