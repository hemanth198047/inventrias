package com.abhis.retail.accounting;

import com.abhis.retail.audit.AuditService;
import com.abhis.retail.common.DocumentNumbers;
import com.abhis.retail.common.EntityContext;
import com.abhis.retail.common.Errors;
import com.abhis.retail.identity.AccessService;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.*;

/**
 * Posts balanced double-entry journals. Business documents call {@link #post}; each call joins the document's transaction so the
 * document and its journal commit together. Account codes are fixed system codes (see V5 seed).
 */
@Service
public class AccountingService {
    public static final String CASH = "1000", BANK = "1010", UPI = "1020", CARD = "1030", RECEIVABLE = "1100", INVENTORY = "1200", INPUT_GST = "1300",
            PAYABLE = "2000", OUTPUT_GST = "2100", STORE_CREDIT = "2200", EQUITY = "3000", SALES = "4000", SALES_RETURNS = "4100",
            COGS = "5000", STOCK_LOSS = "5100", CASH_SHORT = "5200", ROUND_OFF = "5300";

    public record Line(String account, BigDecimal debit, BigDecimal credit, String partyType, UUID partyId, String narration) {
        public static Line dr(String acc, BigDecimal amt) { return new Line(acc, amt, BigDecimal.ZERO, null, null, null); }
        public static Line cr(String acc, BigDecimal amt) { return new Line(acc, BigDecimal.ZERO, amt, null, null, null); }
        public Line party(String type, UUID id) { return new Line(account, debit, credit, type, id, narration); }
    }
    public record Entry(LocalDate date, UUID locationId, String sourceType, String sourceId, String memo, List<Line> lines) {}

    private final JdbcClient jdbc; private final EntityContext entity; private final DocumentNumbers numbers; private final AccessService access; private final AuditService audit;
    public AccountingService(JdbcClient jdbc, EntityContext entity, DocumentNumbers numbers, AccessService access, AuditService audit) {
        this.jdbc = jdbc; this.entity = entity; this.numbers = numbers; this.access = access; this.audit = audit;
    }

    /** Drops zero-value lines, merges nothing, and refuses an unbalanced entry before it reaches the database. Returns entry id, or -1 if everything was zero. */
    @Transactional(propagation = Propagation.MANDATORY)
    public long post(Entry e) {
        List<Line> lines = new ArrayList<>();
        BigDecimal d = BigDecimal.ZERO, c = BigDecimal.ZERO;
        for (Line l : e.lines()) {
            BigDecimal dr = l.debit().setScale(2, java.math.RoundingMode.UNNECESSARY), cr = l.credit().setScale(2, java.math.RoundingMode.UNNECESSARY);
            if (dr.signum() == 0 && cr.signum() == 0) continue;
            if (dr.signum() < 0 || cr.signum() < 0) throw new IllegalStateException("negative journal amount");
            lines.add(new Line(l.account(), dr, cr, l.partyType(), l.partyId(), l.narration()));
            d = d.add(dr); c = c.add(cr);
        }
        if (lines.isEmpty()) return -1;
        if (d.compareTo(c) != 0) throw new IllegalStateException("Unbalanced journal for " + e.sourceType() + " " + e.sourceId() + ": debit " + d + " credit " + c);
        UUID ent = entity.currentEntityId();
        String no = numbers.next(ent, "JV", e.date());
        long id = jdbc.sql("INSERT INTO journal_entry(entity_id, location_id, entry_no, entry_date, source_type, source_id, memo, posted_by) VALUES (:e,:l,:n,:d,:st,:si,:m,:u) RETURNING id")
                .param("e", ent).param("l", e.locationId()).param("n", no).param("d", e.date()).param("st", e.sourceType()).param("si", e.sourceId()).param("m", e.memo() == null ? "" : e.memo())
                .param("u", currentUserOrNull()).query(Long.class).single();
        int n = 1;
        for (Line l : lines) {
            jdbc.sql("INSERT INTO journal_line(entry_id, line_no, account_id, debit, credit, party_type, party_id, narration) VALUES (:e,:n,(SELECT id FROM account WHERE entity_id=:ent AND code=:c),:d,:cr,:pt,:pi,:na)")
                    .param("e", id).param("n", n++).param("ent", ent).param("c", l.account()).param("d", l.debit()).param("cr", l.credit()).param("pt", l.partyType()).param("pi", l.partyId()).param("na", l.narration()).update();
        }
        return id;
    }

    private UUID currentUserOrNull() { try { return access.currentUserId(); } catch (RuntimeException ex) { return null; } }

    /** Reverses every entry posted for a source (swapping debits and credits), dated today. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void reverseSource(String sourceType, String sourceId, String memo) {
        var ids = jdbc.sql("SELECT id FROM journal_entry WHERE source_type = :t AND source_id = :s AND reverses_id IS NULL AND NOT EXISTS (SELECT 1 FROM journal_entry r WHERE r.reverses_id = journal_entry.id) ORDER BY id")
                .param("t", sourceType).param("s", sourceId).query(Long.class).list();
        for (Long orig : ids) {
            var hdr = jdbc.sql("SELECT location_id FROM journal_entry WHERE id = :i").param("i", orig).query(UUID.class).optional().orElse(null);
            UUID ent = entity.currentEntityId();
            long rid = jdbc.sql("INSERT INTO journal_entry(entity_id, location_id, entry_no, entry_date, source_type, source_id, memo, reverses_id, posted_by) VALUES (:e,:l,:n,CURRENT_DATE,:st,:si,:m,:r,:u) RETURNING id")
                    .param("e", ent).param("l", hdr).param("n", numbers.next(ent, "JV", LocalDate.now())).param("st", sourceType).param("si", sourceId).param("m", memo).param("r", orig).param("u", currentUserOrNull()).query(Long.class).single();
            jdbc.sql("INSERT INTO journal_line(entry_id, line_no, account_id, debit, credit, party_type, party_id, narration) SELECT :r, line_no, account_id, credit, debit, party_type, party_id, narration FROM journal_line WHERE entry_id = :o")
                    .param("r", rid).param("o", orig).update();
        }
    }
}
