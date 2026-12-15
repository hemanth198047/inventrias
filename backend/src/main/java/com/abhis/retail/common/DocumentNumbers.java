package com.abhis.retail.common;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.util.UUID;

/** Sequential document numbers per kind and Indian fiscal year (April-March), e.g. PO/2026-27/000012. Issued inside the caller's transaction. */
@Component
public class DocumentNumbers {
    private final JdbcClient jdbc;
    public DocumentNumbers(JdbcClient jdbc) { this.jdbc = jdbc; }

    public static String fiscalYear(LocalDate d) {
        int start = d.getMonthValue() >= 4 ? d.getYear() : d.getYear() - 1;
        return start + "-" + String.format("%02d", (start + 1) % 100);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public String next(UUID entityId, String kind, LocalDate date) {
        String fy = fiscalYear(date);
        long n = jdbc.sql("""
                INSERT INTO document_sequence(entity_id, kind, fiscal_year, last_value) VALUES (:e,:k,:fy,1)
                ON CONFLICT (entity_id, kind, fiscal_year) DO UPDATE SET last_value = document_sequence.last_value + 1
                RETURNING last_value""").param("e", entityId).param("k", kind).param("fy", fy).query(Long.class).single();
        return kind + "/" + fy + "/" + String.format("%06d", n);
    }
}
