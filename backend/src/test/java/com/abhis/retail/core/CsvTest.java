package com.abhis.retail.core;

import com.abhis.retail.core.util.Csv;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class CsvTest {
    @Test void readsPlainRowsWithAnyLineEnding() {
        assertEquals(List.of(List.of("a", "b"), List.of("1", "2"), List.of("3", "4")), Csv.parse("a,b\r\n1,2\n3,4"));
    }
    @Test void handlesQuotesCommasAndNewlinesInsideValues() {
        var rows = Csv.parse("name,note\n\"Tea, 250g\",\"say \"\"hi\"\"\nsecond line\"\n");
        assertEquals(List.of("Tea, 250g", "say \"hi\"\nsecond line"), rows.get(1));
    }
    @Test void keepsEmptyFieldsAndSkipsBlankLinesAndBom() {
        var rows = Csv.parse("\uFEFFa,b,c\n\n1,,3\n\n");
        assertEquals(2, rows.size()); assertEquals(List.of("a", "b", "c"), rows.get(0)); assertEquals(List.of("1", "", "3"), rows.get(1));
    }
    @Test void aTrailingEmptyFieldIsKept() { assertEquals(List.of("1", ""), Csv.parse("a,b\n1,").get(1)); }
    @Test void anUnclosedQuoteIsAnError() { assertThrows(IllegalArgumentException.class, () -> Csv.parse("a,b\n\"oops,2")); }
    @Test void aQuoteInsideAnUnquotedValueIsKeptAsText() { assertEquals(List.of("5\" nail", "x"), Csv.parse("5\" nail,x").get(0)); }
}
