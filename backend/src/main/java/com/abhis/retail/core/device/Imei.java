package com.abhis.retail.core.device;

/** IMEI FORMAT validation only (15 digits + Luhn). Does not verify authenticity, blacklist or cloning status. */
public final class Imei {
    public enum Result { VALID_FORMAT, WRONG_LENGTH, NON_DIGIT, LUHN_FAILED }
    private Imei() {}
    public static String normalise(String raw) { return raw == null ? "" : raw.replaceAll("[\\s-]", ""); }
    public static Result check(String raw) {
        String s = normalise(raw);
        if (!s.matches("\\d*")) return Result.NON_DIGIT;
        if (s.length() != 15) return Result.WRONG_LENGTH;
        int sum = 0; boolean dbl = false;
        for (int i = s.length() - 1; i >= 0; i--) { int d = s.charAt(i) - '0'; if (dbl) { d *= 2; if (d > 9) d -= 9; } sum += d; dbl = !dbl; }
        return sum % 10 == 0 ? Result.VALID_FORMAT : Result.LUHN_FAILED;
    }
}
