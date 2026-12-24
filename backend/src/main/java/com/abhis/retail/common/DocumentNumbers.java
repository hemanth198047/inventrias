package com.abhis.retail.common;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.util.UUID;

/** Sequential document numbers per kind and Indian fiscal year (April-March), e.g. PO/2026-27/000012; invoices and credit notes use a short year so they stay within 16 characters. Issued inside the caller's transaction. */
@Component
public class DocumentNumbers {
    public static final int MAX_GST_NUMBER = 16;
    private final JdbcClient jdbc;
    public DocumentNumbers(JdbcClient jdbc) { this.jdbc = jdbc; }

    public static String fiscalYear(LocalDate d) {
        int start = d.getMonthValue() >= 4 ? d.getYear() : d.getYear() - 1;
        return start + "-" + String.format("%02d", (start + 1) % 100);
    }

    /**
     * Invoice (INV) or credit-note (CN) number for the registration that issues it: the business's own GSTIN uses INV/CN; any other GSTIN
     * that a location carries gets its own series (IA.., XA..), so each GSTIN's serial stays consecutive.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public String nextForLocation(UUID entityId, UUID locationId, String base, LocalDate date) {
        if (!base.equals("INV") && !base.equals("CN")) throw new IllegalArgumentException("only INV and CN have per-GSTIN series");
        String locG = jdbc.sql("SELECT nullif(gstin, '') FROM location WHERE id = :l AND entity_id = :e").param("l", locationId).param("e", entityId).query(String.class).optional().orElse(null);
        String entG = jdbc.sql("SELECT nullif(gstin, '') FROM org_entity WHERE id = :e").param("e", entityId).query(String.class).optional().orElse(null);
        if (locG == null || locG.equals(entG)) return next(entityId, base, date);
        jdbc.sql("SELECT id FROM org_entity WHERE id = :e FOR UPDATE").param("e", entityId).query(UUID.class).single();   // serialises letter assignment
        String letter = jdbc.sql("SELECT letter FROM gst_series WHERE entity_id = :e AND gstin = :g").param("e", entityId).param("g", locG).query(String.class).optional().orElse(null);
        if (letter == null) {
            letter = jdbc.sql("SELECT chr(ascii('A') + n) FROM generate_series(0, 25) n WHERE chr(ascii('A') + n) NOT IN (SELECT letter FROM gst_series WHERE entity_id = :e) ORDER BY n LIMIT 1")
                    .param("e", entityId).query(String.class).optional().orElseThrow(() -> new IllegalStateException("More than 26 GSTINs are not supported."));
            jdbc.sql("INSERT INTO gst_series(entity_id, gstin, letter) VALUES (:e,:g,:l)").param("e", entityId).param("g", locG).param("l", letter).update();
        }
        return next(entityId, (base.equals("INV") ? "I" : "X") + letter, date);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public String next(UUID entityId, String kind, LocalDate date) {
        String fy = fiscalYear(date);
        long n = jdbc.sql("""
                INSERT INTO document_sequence(entity_id, kind, fiscal_year, last_value) VALUES (:e,:k,:fy,1)
                ON CONFLICT (entity_id, kind, fiscal_year) DO UPDATE SET last_value = document_sequence.last_value + 1
                RETURNING last_value""").param("e", entityId).param("k", kind).param("fy", fy).query(Long.class).single();
        // GST invoices and credit notes carry a consecutive serial of at most 16 characters (CGST Rules 46 and 53), so they use the short year: INV/26-27/000123.
        // The counter is still kept per fiscal year, so numbering continues unbroken.
        boolean gstDocument = kind.equals("INV") || kind.equals("CN") || kind.matches("[IX][A-Z]");
        String no = kind + "/" + (gstDocument ? fy.substring(2) : fy) + "/" + String.format("%06d", n);
        if (gstDocument && no.length() > MAX_GST_NUMBER)
            throw new IllegalStateException("The invoice number series for " + fy + " is full (" + MAX_GST_NUMBER + " characters is the GST limit). Ask your accountant how to start a new series.");
        return no;
    }
}
