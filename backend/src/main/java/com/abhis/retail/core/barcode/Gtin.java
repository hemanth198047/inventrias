package com.abhis.retail.core.barcode;

/** GS1 check-digit arithmetic (EAN-8, UPC-A, EAN-13, GTIN-14). Validates the check digit only, not licensing. */
public final class Gtin {
    private Gtin() {}
    public static boolean hasValidLengthAndCheckDigit(String code) {
        if (code == null || !code.matches("\\d+")) return false;
        int n = code.length();
        if (n != 8 && n != 12 && n != 13 && n != 14) return false;
        return checkDigitFor(code.substring(0, n - 1)) == code.charAt(n - 1) - '0';
    }
    public static int checkDigitFor(String body) {
        if (body == null || !body.matches("\\d+")) throw new IllegalArgumentException("digits only");
        int sum = 0; boolean three = true;
        for (int i = body.length() - 1; i >= 0; i--) { int d = body.charAt(i) - '0'; sum += three ? d * 3 : d; three = !three; }
        return (10 - (sum % 10)) % 10;
    }
}
