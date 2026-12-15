package com.abhis.retail.core.barcode;

/**
 * Shop-generated EAN-13 barcodes in the "2" restricted-circulation range, separate from licensed GS1 identifiers.
 * Prefix allocation should be re-confirmed against current GS1 General Specifications (docs/DECISIONS.md D-007).
 */
public final class InternalBarcodes {
    public static final long MAX_SEQUENCE = 99_999_999_999L;
    private InternalBarcodes() {}
    public static String ean13FromSequence(long sequence) {
        if (sequence < 0 || sequence > MAX_SEQUENCE) throw new IllegalArgumentException("sequence out of range 0.." + MAX_SEQUENCE);
        String body = "2" + String.format("%011d", sequence);
        return body + Gtin.checkDigitFor(body);
    }
    public static boolean isInternal(String ean13) {
        return ean13 != null && ean13.length() == 13 && ean13.charAt(0) == '2' && Gtin.hasValidLengthAndCheckDigit(ean13);
    }
}
