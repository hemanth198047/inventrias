package com.abhis.retail.reports;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ReportCsvTest {
    @Test void quotesCommasQuotesAndNewlines() {
        assertEquals("a,\"b,c\",\"say \"\"hi\"\"\"\r\n", ReportService.toCsv(List.of(List.of("a", "b,c", "say \"hi\""))));
    }
    @Test void neutralisesSpreadsheetFormulasButKeepsNegativeNumbers() {
        assertEquals("'=1+1,'@SUM(A1),-12.50,'-cmd\r\n", ReportService.toCsv(List.of(List.of("=1+1", "@SUM(A1)", "-12.50", "-cmd"))));
    }
}
