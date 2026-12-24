package com.abhis.retail.common;

import org.junit.jupiter.api.Test;
import java.time.LocalDate;
import static org.junit.jupiter.api.Assertions.*;

class DocumentNumbersTest {
    @Test void fiscalYearRunsAprilToMarch() {
        assertEquals("2026-27", DocumentNumbers.fiscalYear(LocalDate.of(2026, 4, 1)));
        assertEquals("2025-26", DocumentNumbers.fiscalYear(LocalDate.of(2026, 3, 31)));
    }
    @Test void gstNumberLimitIsSixteen() { assertEquals(16, DocumentNumbers.MAX_GST_NUMBER); }
}
