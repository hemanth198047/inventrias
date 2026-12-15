package com.abhis.retail.core;

import com.abhis.retail.core.barcode.*;
import com.abhis.retail.core.catalogue.LifecycleState;
import com.abhis.retail.core.device.Imei;
import com.abhis.retail.core.util.Json;
import org.junit.jupiter.api.Test;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.*;

class IdentifiersTest {
    @Test void knownRealWorldGtinsValidate() {
        assertTrue(Gtin.hasValidLengthAndCheckDigit("4006381333931"));
        assertTrue(Gtin.hasValidLengthAndCheckDigit("036000291452"));
        assertTrue(Gtin.hasValidLengthAndCheckDigit("96385074"));
    }
    @Test void corruptedCheckDigitsAndShapesRejected() {
        assertFalse(Gtin.hasValidLengthAndCheckDigit("4006381333932"));
        assertFalse(Gtin.hasValidLengthAndCheckDigit("400638133393"));
        assertFalse(Gtin.hasValidLengthAndCheckDigit("12345"));
        assertFalse(Gtin.hasValidLengthAndCheckDigit("40063813339X1"));
        assertFalse(Gtin.hasValidLengthAndCheckDigit(null));
    }
    @Test void internalBarcodesAreValidEan13WithRestrictedPrefix() {
        assertEquals("2000000000015", InternalBarcodes.ean13FromSequence(1));
        for (long s : new long[]{0, 1, 42, 99_999, 123_456_789, InternalBarcodes.MAX_SEQUENCE}) {
            String code = InternalBarcodes.ean13FromSequence(s);
            assertEquals(13, code.length()); assertEquals('2', code.charAt(0));
            assertTrue(Gtin.hasValidLengthAndCheckDigit(code)); assertTrue(InternalBarcodes.isInternal(code));
        }
        assertFalse(InternalBarcodes.isInternal("4006381333931"));
        assertThrows(IllegalArgumentException.class, () -> InternalBarcodes.ean13FromSequence(-1));
        assertThrows(IllegalArgumentException.class, () -> InternalBarcodes.ean13FromSequence(InternalBarcodes.MAX_SEQUENCE + 1));
    }
    @Test void internalBarcodesAreUniquePerSequence() {
        java.util.Set<String> seen = new java.util.HashSet<>();
        for (long s = 0; s < 50_000; s++) assertTrue(seen.add(InternalBarcodes.ean13FromSequence(s)));
    }
    @Test void imeiFormatChecks() {
        assertEquals(Imei.Result.VALID_FORMAT, Imei.check("490154203237518"));
        assertEquals(Imei.Result.VALID_FORMAT, Imei.check("49-015420-323751-8"));
        assertEquals(Imei.Result.LUHN_FAILED, Imei.check("490154203237519"));
        assertEquals(Imei.Result.WRONG_LENGTH, Imei.check("4901542032375"));
        assertEquals(Imei.Result.NON_DIGIT, Imei.check("49015420323751A"));
    }
    @Test void lifecycleTransitions() {
        assertTrue(LifecycleState.DRAFT.canTransitionTo(LifecycleState.ACTIVE));
        assertTrue(LifecycleState.ACTIVE.canTransitionTo(LifecycleState.DISCONTINUED));
        assertTrue(LifecycleState.DISCONTINUED.canTransitionTo(LifecycleState.ACTIVE));
        assertFalse(LifecycleState.ACTIVE.canTransitionTo(LifecycleState.ARCHIVED));
        for (LifecycleState s : LifecycleState.values()) assertFalse(LifecycleState.ARCHIVED.canTransitionTo(s));
        assertTrue(LifecycleState.ACTIVE.isTransactable()); assertFalse(LifecycleState.DISCONTINUED.isTransactable());
    }
    @Test void jsonEscapesAndNests() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("name", "He said \"hi\"\n\\ \u0001"); m.put("n", 12); m.put("ok", true); m.put("none", null); m.put("list", List.of(1, "a"));
        assertEquals("{\"name\":\"He said \\\"hi\\\"\\n\\\\ \\u0001\",\"n\":12,\"ok\":true,\"none\":null,\"list\":[1,\"a\"]}", Json.write(m));
        assertThrows(IllegalArgumentException.class, () -> Json.write(Double.NaN));
    }
}
