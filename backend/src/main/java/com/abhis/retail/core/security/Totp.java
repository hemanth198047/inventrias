package com.abhis.retail.core.security;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Locale;

/**
 * Time-based one-time passwords (RFC 6238 over RFC 4226, HMAC-SHA1, 30-second steps), the scheme authenticator apps speak.
 * Pure functions: the caller supplies the clock and remembers the last accepted step, which is how a code is stopped from being used twice.
 */
public final class Totp {
    public static final int PERIOD_SECONDS = 30;
    private static final String ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567";
    private Totp() {}

    public static byte[] newSecret(SecureRandom rnd) { byte[] s = new byte[20]; rnd.nextBytes(s); return s; }

    public static String code(byte[] secret, long step, int digits) {
        try {
            Mac mac = Mac.getInstance("HmacSHA1"); mac.init(new SecretKeySpec(secret, "HmacSHA1"));
            byte[] h = mac.doFinal(ByteBuffer.allocate(8).putLong(step).array());
            int off = h[h.length - 1] & 0x0f;
            int bin = ((h[off] & 0x7f) << 24) | ((h[off + 1] & 0xff) << 16) | ((h[off + 2] & 0xff) << 8) | (h[off + 3] & 0xff);
            int mod = 1; for (int i = 0; i < digits; i++) mod *= 10;
            return String.format("%0" + digits + "d", bin % mod);
        } catch (GeneralSecurityException e) { throw new IllegalStateException(e); }
    }

    public static long stepAt(long epochSeconds) { return Math.floorDiv(epochSeconds, PERIOD_SECONDS); }

    /**
     * @return the step the code belongs to, or -1 if it matches none within ±window steps, or only matches a step not newer than {@code lastUsedStep}.
     */
    public static long verify(byte[] secret, String submitted, long epochSeconds, int window, long lastUsedStep) {
        if (submitted == null) return -1;
        String s = submitted.replace(" ", "");
        if (!s.matches("[0-9]{6}")) return -1;
        long now = stepAt(epochSeconds), found = -1;
        for (long step = now - window; step <= now + window; step++) {
            boolean eq = MessageDigest.isEqual(code(secret, step, 6).getBytes(StandardCharsets.US_ASCII), s.getBytes(StandardCharsets.US_ASCII));
            if (eq && step > lastUsedStep) found = step;   // no early exit: timing does not reveal which step matched
        }
        return found;
    }

    public static String base32(byte[] data) {
        StringBuilder out = new StringBuilder(); int buffer = 0, bits = 0;
        for (byte b : data) { buffer = (buffer << 8) | (b & 0xff); bits += 8; while (bits >= 5) { out.append(ALPHABET.charAt((buffer >> (bits - 5)) & 31)); bits -= 5; } }
        if (bits > 0) out.append(ALPHABET.charAt((buffer << (5 - bits)) & 31));
        return out.toString();
    }

    public static byte[] fromBase32(String text) {
        String s = text.replace(" ", "").replace("=", "").toUpperCase(Locale.ROOT);
        byte[] out = new byte[s.length() * 5 / 8]; int buffer = 0, bits = 0, n = 0;
        for (char c : s.toCharArray()) {
            int v = ALPHABET.indexOf(c); if (v < 0) throw new IllegalArgumentException("Not a valid base32 secret.");
            buffer = (buffer << 5) | v; bits += 5;
            if (bits >= 8) { out[n++] = (byte) ((buffer >> (bits - 8)) & 0xff); bits -= 8; }
        }
        return out;
    }

    public static String otpauthUri(String issuer, String account, String secretBase32) {
        return "otpauth://totp/" + enc(issuer) + ":" + enc(account) + "?secret=" + secretBase32 + "&issuer=" + enc(issuer) + "&algorithm=SHA1&digits=6&period=" + PERIOD_SECONDS;
    }
    private static String enc(String s) { return java.net.URLEncoder.encode(s, StandardCharsets.UTF_8).replace("+", "%20"); }
}
